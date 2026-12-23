package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 手动、定时实例只复检原强规则，不触发同步、续跑或位点更新。 */
@Service
public class TaskRunRecheck {
    private final TaskRunMapper runs;
    private final QualityResultMapper results;
    private final TaskService tasks;
    private final CatalogService catalog;
    private final WorkflowRecheck rechecks;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public TaskRunRecheck(TaskRunMapper runs, QualityResultMapper results, TaskService tasks,
                          CatalogService catalog, WorkflowRecheck rechecks, ObjectMapper json,
                          TransactionTemplate transactions) {
        this.runs = runs;
        this.results = results;
        this.tasks = tasks;
        this.catalog = catalog;
        this.rechecks = rechecks;
        this.json = json;
        this.transactions = transactions;
    }

    public record Review(boolean passed, List<QualityResult> results) {
    }

    static boolean ordinary(TaskRun run) {
        return run.getBackfillId() == null
                && ("MANUAL".equals(run.getTriggerType()) || "CRON".equals(run.getTriggerType()));
    }

    public TaskRun detail(long id) {
        TaskRun run = CatalogService.get(runs, id);
        describe(List.of(run));
        return run;
    }

    /** 一页只查一次原检和复检摘要。按结果编号降序，同一实例最近一组必须完整通过。 */
    Long describe(List<TaskRun> page) {
        Map<Long, Set<Long>> expected = new HashMap<>();
        for (TaskRun run : page) {
            run.setQualityStatus(null);
            if (!ordinary(run) || !"SUCCEEDED".equals(run.getStatus()) || run.getQualitySnapshot() == null
                    || run.getBusinessDate() == null || run.getEndTime() == null) {
                continue;
            }
            try {
                var snapshot = QualitySnapshot.decode(json, run.getQualitySnapshot(), run.getTaskId());
                Set<Long> keys = snapshot.strongRules().stream().map(QualityRule::getId).collect(Collectors.toSet());
                if (!keys.isEmpty()) {
                    expected.put(run.getId(), keys);
                }
            } catch (BusinessException ex) {
                run.setQualityStatus("UNAVAILABLE");
            }
        }
        if (expected.isEmpty()) {
            return null;
        }
        var rows = results.selectList(lambdaQuery(QualityResult.class)
                .select(QualityResult::getId, QualityResult::getRunId, QualityResult::getRecheckOfRunId,
                        QualityResult::getRuleId, QualityResult::getStrongRule, QualityResult::getStatus)
                .eq(QualityResult::getProjectId, page.get(0).getProjectId()).eq(QualityResult::getStrongRule, true)
                .and(q -> q.in(QualityResult::getRunId, expected.keySet()).or()
                        .in(QualityResult::getRecheckOfRunId, expected.keySet()))
                .orderByDesc(QualityResult::getId));
        var originals = rows.stream().filter(r -> r.getRunId() != null)
                .collect(Collectors.groupingBy(QualityResult::getRunId));
        var reviews = rows.stream().filter(r -> r.getRecheckOfRunId() != null)
                .collect(Collectors.groupingBy(QualityResult::getRecheckOfRunId));
        for (TaskRun run : page) {
            Set<Long> keys = expected.get(run.getId());
            if (keys != null) {
                run.setQualityStatus(status(run, keys, originals.getOrDefault(run.getId(), List.of()),
                        reviews.getOrDefault(run.getId(), List.of())));
            }
        }
        return rows.isEmpty() ? null : rows.get(0).getId();
    }

    private static String status(TaskRun run, Set<Long> keys, List<QualityResult> original, List<QualityResult> reviews) {
        QualityService.Gate gate = QualityService.originalGate(original, keys);
        if (gate == QualityService.Gate.PASSED || gate.waiting(run)) {
            return gate.name();
        }
        if (!reviews.isEmpty()) {
            return QualityService.passedRecheck(reviews, keys) ? "RECHECKED" : "RECHECK_FAILED";
        }
        return gate == QualityService.Gate.BLOCKED ? "BLOCKED" : "MISSING";
    }

    private Long eligible(TaskRun run) {
        require(ordinary(run) && "SUCCEEDED".equals(run.getStatus()), "仅支持已同步成功的手动或定时任务实例");
        require(run.getBusinessDate() != null && run.getEndTime() != null && run.getQualitySnapshot() != null,
                "原实例缺少业务日期、完成时间或规则快照，无法复检");
        Long latest = describe(List.of(run));
        String status = run.getQualityStatus();
        require(!"PENDING".equals(status), "正在等待自动检测结果，请稍后再试");
        require("BLOCKED".equals(status) || "MISSING".equals(status) || "RECHECK_FAILED".equals(status),
                "仅原强规则未通过或检测结果缺失的实例可复检");
        return latest;
    }

    public Review recheck(long id) {
        TaskRun run = CatalogService.get(runs, id);
        Long latest = eligible(run);
        var task = tasks.find(run.getTaskId());
        require(task.getProjectId().equals(run.getProjectId()), "原任务与同步实例不属于同一项目");
        var checked = rechecks.evaluate(task, run, run.getBusinessDate());
        // 远端只读聚合结束后才持锁。若自动检测或其他复检已归档，此次结果不再重复提交。
        return transactions.execute(tx -> {
            catalog.lockProject(run.getProjectId());
            var current = tasks.lock(run.getTaskId());
            TaskRun original = CatalogService.get(runs, id);
            require(Objects.equals(latest, eligible(original)), "检测结果已变化，请刷新后重试");
            boolean passed = rechecks.archive(current, original, original.getBusinessDate(), checked);
            return new Review(passed, checked);
        });
    }
}
