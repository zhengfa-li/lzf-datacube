package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.text;

/** 仅复检已完成写入的节点。原自动检测记录保持不变，复检结果单独关联原同步实例。 */
@Component
class WorkflowRecheck {
    private final TaskService tasks;
    private final TaskRunMapper runs;
    private final QualityRuleMapper rules;
    private final QualityResultMapper results;
    private final QualityService quality;

    public WorkflowRecheck(TaskService tasks, TaskRunMapper runs, QualityRuleMapper rules,
                           QualityResultMapper results, QualityService quality) {
        this.tasks = tasks;
        this.runs = runs;
        this.rules = rules;
        this.results = results;
        this.quality = quality;
    }

    Map<Long, List<QualityResult>> evaluate(WorkflowRun failed) {
        Map<Long, List<QualityResult>> checked = new LinkedHashMap<>();
        for (Node node : failed.getNodes()) {
            if (!node.qualityBlocked()) {
                continue;
            }
            require("FAILED".equals(node.status()) && node.runId() != null && failed.getBusinessDate() != null,
                    "无法确认原同步实例已成功写入或业务日期不一致");
            TaskRun run = original(failed, node.runId(), node.taskId());
            checked.put(node.runId(), evaluate(tasks.find(node.taskId()), run, failed.getBusinessDate()));
        }
        require(!checked.isEmpty(), "该实例没有因强规则阻断的节点，请使用普通续跑");
        return checked;
    }

    List<QualityResult> evaluate(SyncTask task, TaskRun run, LocalDate date) {
        var enabled = verify(task, run, date, null);
        var rows = quality.evaluate(task, enabled, null, date, run);
        require(rows.size() == enabled.size(), "强规则复检结果不完整");
        return rows;
    }

    /** 已持有项目锁，再次核对远端查询期间规则和检测范围未变，任一强规则失败均不放行。 */
    boolean archive(WorkflowRun failed, Map<Long, List<QualityResult>> checked) {
        boolean passed = true;
        for (var entry : checked.entrySet()) {
            var rows = entry.getValue();
            Long taskId = rows.get(0).getTaskId();
            passed &= archive(tasks.lock(taskId), original(failed, entry.getKey(), taskId),
                    failed.getBusinessDate(), rows);
        }
        return passed;
    }

    boolean archive(SyncTask task, TaskRun run, LocalDate date, List<QualityResult> rows) {
        verify(task, run, date, rows);
        boolean passed = true;
        for (QualityResult row : rows) {
            row.setRecheckOfRunId(run.getId());
            require(results.insert(row) == 1, "保存复检结果失败");
            passed &= "PASSED".equals(row.getStatus());
        }
        return passed;
    }

    private TaskRun original(WorkflowRun failed, long runId, long taskId) {
        TaskRun run = runs.selectOne(lambdaQuery(TaskRun.class)
                .select(TaskRun::getId, TaskRun::getQualitySnapshot, TaskRun::getStartTime,
                        TaskRun::getLowerBound, TaskRun::getUpperBound)
                .eq(TaskRun::getId, runId).eq(TaskRun::getProjectId, failed.getProjectId())
                .eq(TaskRun::getTaskId, taskId)
                .eq(failed.getBusinessDate() != null, TaskRun::getBusinessDate, failed.getBusinessDate())
                .isNull(failed.getBusinessDate() == null, TaskRun::getBusinessDate)
                .eq(TaskRun::getTriggerType, "WORKFLOW").eq(TaskRun::getStatus, "SUCCEEDED"));
        require(run != null, "无法确认原同步实例已成功写入或业务日期不一致");
        return run;
    }

    private List<QualityRule> verify(SyncTask task, TaskRun run, LocalDate date, List<QualityResult> snapshots) {
        require(!tasks.busy(task.getId()), task.getName() + " 正在运行或补数据，请稍后复检");
        if (run.getQualitySnapshot() != null) {
            // 自动检测中断时也有派发快照。复检只读原强规则，无需重新派发同步任务。
            var frozen = quality.frozen(task, run, true);
            require(!frozen.isEmpty(), "原实例缺少强规则，无法确认复检范围");
            return frozen;
        }
        if (snapshots == null) {
            snapshots = results.selectList(lambdaQuery(QualityResult.class)
                    .eq(QualityResult::getRunId, run.getId()).eq(QualityResult::getStrongRule, true)
                    .orderByAsc(QualityResult::getRuleId));
            require(!snapshots.isEmpty(), "缺少原强规则检测结果，无法确认复检范围");
        }
        List<QualityRule> current = rules.selectList(lambdaQuery(QualityRule.class)
                .eq(QualityRule::getTaskId, task.getId()).eq(QualityRule::getEnabled, true)
                .eq(QualityRule::getStrongRule, true).orderByAsc(QualityRule::getId));
        String changed = task.getName() + " 的强规则或检测范围已改变，无法按原实例复检";
        require(current.size() == snapshots.size(), changed);
        for (int i = 0; i < current.size(); i++) {
            QualityResult latest = QualityCheck.snapshot(task, current.get(i), null, date);
            require(sameScope(snapshots.get(i), latest), changed);
        }
        quality.verifyEndpoints(task, run);
        return current;
    }

    /** 续跑会跳过成功节点，必须先验证产出仍在本次使用的地址上。 */
    void verifyReuse(WorkflowRun failed, Node node) {
        TaskRun run = original(failed, node.runId(), node.taskId());
        quality.verifyEndpoints(tasks.find(node.taskId()), run);
    }

    private static boolean sameScope(QualityResult old, QualityResult current) {
        return Objects.equals(old.getProjectId(), current.getProjectId())
                && Objects.equals(old.getTaskId(), current.getTaskId())
                && Objects.equals(old.getTargetId(), current.getTargetId())
                && Objects.equals(old.getTargetTable(), current.getTargetTable())
                && Objects.equals(old.getRuleId(), current.getRuleId())
                && Objects.equals(old.getStrongRule(), current.getStrongRule())
                && Boolean.TRUE.equals(old.getWindowed()) == Boolean.TRUE.equals(current.getWindowed())
                && text(old.getSourceWindowColumn()).equals(text(current.getSourceWindowColumn()))
                && text(old.getWindowColumn()).equals(text(current.getWindowColumn()))
                && Objects.equals(old.getMetric(), current.getMetric())
                && Objects.equals(old.getColumnName(), current.getColumnName())
                && Objects.equals(old.getDateColumn(), current.getDateColumn())
                && Objects.equals(old.getBusinessDate(), current.getBusinessDate())
                && Objects.equals(old.getComparison(), current.getComparison())
                && Objects.equals(old.getThreshold(), current.getThreshold())
                && Objects.equals(old.getSourceId(), current.getSourceId())
                && text(old.getSourceTable()).equals(current.getSourceTable())
                && text(old.getSourceColumn()).equals(current.getSourceColumn())
                && text(old.getSourceDateColumn()).equals(current.getSourceDateColumn());
    }
}
