package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.service.MetadataService.Column;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.get;
import static com.ndicsh.datax.api.service.CatalogService.text;

/** 每个任务独立维护规则。质量结果按检测时的范围、强弱及业务日期留档。 */
@Service
@RequiredArgsConstructor
public class QualityService {
    private static final int MAX_RULES = 100;

    private final QualityRuleMapper rules;
    private final QualityResultMapper results;
    private final SyncTaskMapper tasks;
    private final TaskRunMapper runs;
    private final CatalogService catalog;
    private final MetadataService metadata;
    private final TransactionTemplate transactions;
    private final AlertService alerts;
    private final TaskService taskService;
    private final ObjectMapper json;

    public record RuleInput(@NotBlank @Size(max = 24) String metric, @Size(max = 64) String columnName,
                            @NotBlank @Size(max = 2) String comparison, @NotBlank @Size(max = 64) String threshold,
                            @NotNull Boolean enabled, @Size(max = 64) String dateColumn, Boolean strongRule,
                            @Size(max = 64) String sourceTable, @Size(max = 64) String sourceColumn,
                            @Size(max = 64) String sourceDateColumn, Boolean windowed) {
    }

    public record Overview(List<QualityRule> rules, List<QualityResult> results) {
    }

    public enum Gate {
        PENDING, BLOCKED, PASSED;

        private static final int WAIT_SECONDS = 60;

        boolean waiting(TaskRun run) {
            return this == PENDING && run.getEndTime() != null
                    && run.getEndTime().plusSeconds(WAIT_SECONDS).isAfter(LocalDateTime.now());
        }
    }

    List<QualityRule> enabled(long taskId) {
        return rules.selectList(lambdaQuery(QualityRule.class)
                .eq(QualityRule::getTaskId, taskId).eq(QualityRule::getEnabled, true)
                .orderByAsc(QualityRule::getId));
    }

    /** 派发事务内冻结，即使没有启用规则也保存空集。仅升级前的实例没有快照。 */
    String snapshot(SyncTask task) {
        var endpoints = QualitySnapshot.Endpoints.of(catalog.source(task.getProjectId(), task.getSourceId()),
                catalog.source(task.getProjectId(), task.getTargetId()));
        return QualitySnapshot.encode(json, task, enabled(task.getId()), endpoints);
    }

    void verifyEndpoints(SyncTask task, TaskRun run) {
        var snapshot = run.getQualitySnapshot() == null ? null
                : QualitySnapshot.decode(json, run.getQualitySnapshot(), task.getId());
        verifyEndpoints(task, run, snapshot);
    }

    private void verifyEndpoints(SyncTask task, TaskRun run, QualitySnapshot snapshot) {
        if (snapshot != null) {
            require(Objects.equals(snapshot.projectId(), task.getProjectId())
                    && Objects.equals(snapshot.sourceId(), task.getSourceId())
                    && Objects.equals(snapshot.targetId(), task.getTargetId())
                    && Objects.equals(snapshot.targetTable(), task.getTargetTable()),
                    task.getName() + " 的来源或目标已变化，请重新运行任务");
        }
        Source from = catalog.source(task.getProjectId(), task.getSourceId());
        Source to = catalog.source(task.getProjectId(), task.getTargetId());
        if (snapshot != null && snapshot.endpoints() != null) {
            require(snapshot.endpoints().equals(QualitySnapshot.Endpoints.of(from, to)),
                    task.getName() + " 的数据源地址已变化，不能沿用原实例，请重新运行任务");
            return;
        }
        // 旧实例没有地址摘要。修改时间只有秒精度，同秒修改也无法排除地址切换。
        require(run.getStartTime() != null && from.getLastModifiedTime() != null && to.getLastModifiedTime() != null
                        && from.getLastModifiedTime().isBefore(run.getStartTime().withNano(0))
                        && to.getLastModifiedTime().isBefore(run.getStartTime().withNano(0)),
                task.getName() + " 的旧实例缺少地址摘要，无法核实数据源是否变更，请重新运行任务");
    }

    List<QualityRule> frozen(SyncTask task, TaskRun run, boolean strongOnly) {
        QualitySnapshot snapshot = QualitySnapshot.decode(json, run.getQualitySnapshot(), task.getId());
        List<QualityRule> selected = strongOnly ? snapshot.strongRules() : snapshot.rules();
        if (!selected.isEmpty()) {
            if (QualitySnapshot.windowed(selected) && task.getMappings() == null) {
                taskService.decode(task);
            }
            snapshot.verify(task, selected);
            verifyEndpoints(task, run, snapshot);
        }
        return selected;
    }

    public Gate gate(TaskRun run, long taskId) {
        return gate(run, taskId, false);
    }

    boolean upstreamReady(TaskRun run, long taskId) {
        return gate(run, taskId, true) == Gate.PASSED;
    }

    /** 新实例需要全部原强规则通过。旧实例保留原有的结果优先、缺失时查配置的保护。 */
    private Gate gate(TaskRun run, long taskId, boolean upstream) {
        Set<Long> expected = Set.of();
        QualitySnapshot snapshot = null;
        if (run.getQualitySnapshot() != null) {
            try {
                snapshot = QualitySnapshot.decode(json, run.getQualitySnapshot(), taskId);
            } catch (BusinessException ex) {
                return Gate.BLOCKED;
            }
        }
        if (upstream) {
            verifyEndpoints(get(tasks, taskId), run, snapshot);
        }
        if (snapshot != null) {
            expected = snapshot.strongRules().stream().map(QualityRule::getId).collect(Collectors.toSet());
            if (expected.isEmpty()) {
                return Gate.PASSED;
            }
        }
        List<QualityResult> rows = results.selectList(lambdaQuery(QualityResult.class)
                .select(QualityResult::getRuleId, QualityResult::getStrongRule, QualityResult::getStatus)
                .eq(QualityResult::getRunId, run.getId()));
        if (expected.isEmpty() && rows.isEmpty()) {
            boolean required = rules.exists(lambdaQuery(QualityRule.class).eq(QualityRule::getTaskId, taskId)
                    .eq(QualityRule::getEnabled, true).eq(QualityRule::getStrongRule, true));
            return required ? Gate.PENDING : Gate.PASSED;
        }
        Gate original = originalGate(rows, expected);
        if (original == Gate.PASSED || !upstream) {
            return original;
        }
        if ("WORKFLOW".equals(run.getTriggerType()) || "BACKFILL".equals(run.getTriggerType())
                || snapshot != null && TaskRunRecheck.ordinary(run)) {
            Set<Long> required = expected.isEmpty() ? checkedRules(rows) : expected;
            if (!required.isEmpty() && passedRecheck(run.getId(), required)) {
                return Gate.PASSED;
            }
        }
        return original;
    }

    private static Set<Long> checkedRules(List<QualityResult> rows) {
        return rows.stream().filter(row -> Boolean.TRUE.equals(row.getStrongRule()))
                .map(QualityResult::getRuleId).collect(Collectors.toSet());
    }

    static Gate originalGate(List<QualityResult> rows, Set<Long> expected) {
        if (rows.stream().anyMatch(QualityService::blocksWorkflow)) {
            return Gate.BLOCKED;
        }
        if (checkedRules(rows).containsAll(expected)) {
            return Gate.PASSED;
        }
        return Gate.PENDING;
    }

    /** 同一实例的复检整组提交，按最近一组判断，不能拼接多次复检中分别通过的规则。 */
    private boolean passedRecheck(Long runId, Set<Long> expected) {
        List<QualityResult> rows = results.selectList(lambdaQuery(QualityResult.class)
                .select(QualityResult::getRuleId, QualityResult::getStatus)
                .eq(QualityResult::getRecheckOfRunId, runId).eq(QualityResult::getStrongRule, true)
                .orderByDesc(QualityResult::getId).last("LIMIT " + expected.size()));
        return passedRecheck(rows, expected);
    }

    static boolean passedRecheck(List<QualityResult> newestFirst, Set<Long> expected) {
        if (expected.isEmpty() || newestFirst.size() < expected.size()) {
            return false;
        }
        var latest = newestFirst.subList(0, expected.size());
        return latest.stream().allMatch(row -> "PASSED".equals(row.getStatus()))
                && latest.stream().map(QualityResult::getRuleId).collect(Collectors.toSet()).equals(expected);
    }

    private static boolean blocksWorkflow(QualityResult row) {
        return Boolean.TRUE.equals(row.getStrongRule()) && !"PASSED".equals(row.getStatus());
    }

    public Overview overview(long taskId) {
        get(tasks, taskId);
        List<QualityRule> config = rules.selectList(lambdaQuery(QualityRule.class)
                .eq(QualityRule::getTaskId, taskId).orderByAsc(QualityRule::getId));
        List<QualityResult> history = results.selectList(lambdaQuery(QualityResult.class)
                .eq(QualityResult::getTaskId, taskId).orderByDesc(QualityResult::getId).last("LIMIT 100"));
        return new Overview(config, history);
    }

    public QualityRule save(long taskId, Long ruleId, RuleInput input) {
        SyncTask task = get(tasks, taskId);
        QualityRule rule = new QualityRule();
        rule.setId(ruleId);
        rule.setProjectId(task.getProjectId());
        rule.setTaskId(taskId);
        rule.setMetric(input.metric());
        rule.setColumnName(text(input.columnName()));
        rule.setDateColumn(text(input.dateColumn()));
        rule.setSourceTable(text(input.sourceTable()));
        rule.setSourceColumn(text(input.sourceColumn()));
        rule.setSourceDateColumn(text(input.sourceDateColumn()));
        rule.setWindowed(Boolean.TRUE.equals(input.windowed()));
        rule.setStrongRule(Boolean.TRUE.equals(input.strongRule()));
        rule.setComparison(input.comparison());
        rule.setThreshold(text(input.threshold()));
        rule.setEnabled(input.enabled());
        QualityCheck.validate(rule);
        // 允许直接停用失效规则，避免目标字段被移除后无法停止告警。
        if (ruleId == null || Boolean.TRUE.equals(input.enabled()) || !sameDefinition(owned(taskId, ruleId), rule)) {
            Source target = catalog.source(task.getProjectId(), task.getTargetId());
            var table = new SchemaCheckService.Table(target, metadata.columns(target, task.getTargetTable()));
            QualityCheck.validateScope(task, rule, table, name -> {
                Source source = sourceFor(task, name);
                return new SchemaCheckService.Table(source, metadata.columns(source, name));
            });
        }
        return transactions.execute(status -> {
            lockTarget(task);
            if (ruleId == null) {
                require(rules.selectCount(lambdaQuery(QualityRule.class).eq(QualityRule::getTaskId, taskId))
                        < MAX_RULES, "每个任务最多支持 " + MAX_RULES + " 条质量规则");
            } else {
                owned(taskId, ruleId);
            }
            return CatalogService.save(rules, rule);
        });
    }

    private static boolean sameDefinition(QualityRule first, QualityRule second) {
        return Objects.equals(first.getMetric(), second.getMetric())
                && text(first.getSourceTable()).equals(text(second.getSourceTable()))
                && text(first.getSourceColumn()).equals(text(second.getSourceColumn()))
                && text(first.getSourceDateColumn()).equals(text(second.getSourceDateColumn()))
                && Boolean.TRUE.equals(first.getWindowed()) == Boolean.TRUE.equals(second.getWindowed())
                && Objects.equals(first.getColumnName(), second.getColumnName())
                && Objects.equals(first.getDateColumn(), second.getDateColumn())
                && Objects.equals(first.getStrongRule(), second.getStrongRule())
                && Objects.equals(first.getComparison(), second.getComparison())
                && Objects.equals(first.getThreshold(), second.getThreshold());
    }

    private Source sourceFor(SyncTask task, String table) {
        if (task.getSourceTables() == null) {
            taskService.decode(task);
        }
        require(task.getSourceTables() != null && task.getSourceTables().contains(table),
                "对账来源表不在该任务的来源表中，请检查任务映射");
        return catalog.source(task.getProjectId(), task.getSourceId());
    }

    private QualityRule owned(long taskId, long ruleId) {
        QualityRule rule = get(rules, ruleId);
        require(rule.getTaskId().equals(taskId), "质量规则不属于该任务");
        return rule;
    }

    private void lockTarget(SyncTask task) {
        catalog.lockProject(task.getProjectId());
        SyncTask current = get(tasks, task.getId());
        require(current.getTargetId().equals(task.getTargetId()) && current.getTargetTable().equals(task.getTargetTable()),
                "任务目标已更改，请刷新后重新检测");
        require(Objects.equals(current.getSourceId(), task.getSourceId())
                && Objects.equals(current.getSourceTable(), task.getSourceTable())
                && Objects.equals(current.getSyncMode(), task.getSyncMode())
                && Objects.equals(current.getWatermarkColumn(), task.getWatermarkColumn())
                && Objects.equals(current.getMappingJson(), task.getMappingJson()), "任务来源或映射已更改，请刷新后重新检测");
    }

    public void delete(long taskId, long ruleId) {
        SyncTask task = get(tasks, taskId);
        transactions.executeWithoutResult(status -> {
            lockTarget(task);
            owned(taskId, ruleId);
            require(rules.deleteById(ruleId) == 1, "规则已失效，请刷新");
        });
    }

    public List<QualityResult> check(long taskId, LocalDate businessDate) {
        LocalDate date = businessDate == null ? SchedulingSql.yesterday() : businessDate;
        require(date.getYear() >= 1000 && date.getYear() < 9999, "业务日期超出范围");
        return execute(get(tasks, taskId), null, date);
    }

    /** 由运行服务在成功提交后调用。挂起原事务资源，确保检测结果独立提交。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void afterSuccess(long runId) {
        TaskRun run = runs.selectById(runId);
        if (run == null || !"SUCCEEDED".equals(run.getStatus())) {
            return;
        }
        SyncTask task = tasks.selectById(run.getTaskId());
        if (task == null || !run.getProjectId().equals(task.getProjectId())) {
            return;
        }
        execute(task, run, run.getBusinessDate());
    }

    private void notifyProblems(SyncTask task, long runId, List<QualityResult> checked) {
        List<QualityResult> problems = checked.stream().filter(item -> !"PASSED".equals(item.getStatus())).toList();
        if (!problems.isEmpty()) {
            QualityResult first = problems.stream().filter(QualityService::blocksWorkflow).findFirst()
                    .orElse(problems.get(0));
            String level = blocksWorkflow(first) ? "强规则" : "弱规则";
            String date = first.getBusinessDate() == null ? "" : "，业务日期 " + first.getBusinessDate();
            String message = "目标表 " + task.getTargetTable() + " 有 " + problems.size() + " 条质量规则异常，"
                    + level + " #" + first.getRuleId() + date + " " + first.getMessage();
            alerts.raise(task.getProjectId(), "QUALITY", "TASK", task.getId(), runId, task.getName(), message);
        }
    }

    private boolean recorded(long runId) {
        return results.exists(lambdaQuery(QualityResult.class).eq(QualityResult::getRunId, runId));
    }

    private List<QualityResult> execute(SyncTask task, TaskRun run, LocalDate businessDate) {
        Long runId = run == null ? null : run.getId();
        List<QualityRule> enabled = run != null && run.getQualitySnapshot() != null
                ? frozen(task, run, false) : enabled(task.getId());
        if (run == null) {
            require(!enabled.isEmpty(), "请先添加并启用质量规则");
            enabled = enabled.stream().filter(rule -> !Boolean.TRUE.equals(rule.getWindowed())).toList();
            require(!enabled.isEmpty(), "增量窗口对账需在同步成功后自动执行或复检");
        } else if (enabled.isEmpty() || recorded(runId)) {
            return List.of();
        }
        List<QualityResult> checked = evaluate(task, enabled, runId, businessDate, run);
        // 远端聚合不占用项目锁。归档时重新检查目标及实例，避免并发删除或重复通知。
        Boolean saved = transactions.execute(status -> {
            lockTarget(task);
            if (runId != null && recorded(runId)) {
                return false;
            }
            for (QualityResult item : checked) {
                require(results.insert(item) == 1, "记录检测结果失败");
            }
            if (runId != null) {
                notifyProblems(task, runId, checked);
            }
            return true;
        });
        return Boolean.TRUE.equals(saved) ? checked : List.of();
    }

    private record Measure(QualityRule rule, QualityResult result) {
    }

    /** 同表多项指标共用一次只读查询，单个来源失败不影响其他表或普通规则。 */
    List<QualityResult> evaluate(SyncTask task, List<QualityRule> enabled, Long runId, LocalDate businessDate, TaskRun run) {
        if (task.getMappingMode() == null && enabled.stream().anyMatch(r -> Boolean.TRUE.equals(r.getWindowed()))) {
            taskService.decode(task);
        }
        List<Measure> measures = enabled.stream().map(rule -> {
            QualityResult row = QualityCheck.snapshot(task, rule, runId, businessDate);
            if (row.getWindowed() && run != null) {
                row.setLowerBound(run.getLowerBound());
                row.setUpperBound(run.getUpperBound());
            }
            return new Measure(rule, row);
        }).toList();
        List<Column> targetColumns = aggregate(task, task.getTargetTable(), false, measures, businessDate, List.of());
        measures.stream().filter(m -> m.result().getStatus() == null && QualityCheck.reconciles(m.rule().getComparison()))
                .collect(Collectors.groupingBy(m -> m.rule().getSourceTable()))
                .forEach((table, group) -> aggregate(task, table, true, group, businessDate, targetColumns));
        List<QualityResult> checked = measures.stream().map(Measure::result).toList();
        checked.stream().filter(item -> item.getStatus() == null)
                .forEach(item -> QualityCheck.apply(item, item.getActualValue()));
        return checked;
    }

    private List<Column> aggregate(SyncTask task, String table, boolean fromSource, List<Measure> measures,
                                   LocalDate businessDate, List<Column> targetColumns) {
        String side = fromSource ? "来源表 " + table + "，" : "目标表 " + table + "，";
        try {
            Source db = fromSource ? sourceFor(task, table) : catalog.source(task.getProjectId(), task.getTargetId());
            List<Column> columns = metadata.columns(db, table);
            List<QualityCheck.Projection> runnable = new ArrayList<>();
            List<QualityResult> pending = new ArrayList<>();
            for (Measure measure : measures) {
                QualityRule rule = fromSource ? QualityCheck.sourceMetric(measure.rule()) : measure.rule();
                try {
                    String filter = "";
                    if (measure.result().getWindowed()) {
                        QualityWindow window = QualityWindow.mapping(task, measure.rule());
                        if (fromSource) {
                            window.validateColumns(targetColumns, columns);
                        } else {
                            window.validateColumn(columns, false);
                        }
                        filter = window.filter(db, fromSource, measure.result());
                    }
                    runnable.add(QualityCheck.projection(db, columns, rule, businessDate, filter));
                    pending.add(measure.result());
                } catch (BusinessException ex) {
                    QualityCheck.error(measure.result(), side + ex.getMessage());
                }
            }
            if (!runnable.isEmpty()) {
                String sql = QualityCheck.select(db, table, columns, runnable);
                // 复用只读事务、10 秒查询超时和回滚。聚合查询只接收单行数值。
                List<List<String>> rows = metadata.sqlPreview(db, sql).rows();
                require(rows.size() == 1 && rows.get(0).size() == pending.size(), "聚合查询返回了意外的结果");
                for (int i = 0; i < pending.size(); i++) {
                    if (fromSource) {
                        pending.get(i).setSourceValue(rows.get(0).get(i));
                    } else {
                        pending.get(i).setActualValue(rows.get(0).get(i));
                    }
                }
            }
            return columns;
        } catch (RuntimeException ex) {
            String message = ex instanceof BusinessException ? ex.getMessage() : "质量检测执行异常，请检查表与数据源";
            measures.stream().map(Measure::result).filter(item -> item.getStatus() == null)
                    .forEach(item -> QualityCheck.error(item, side + message));
            return List.of();
        }
    }
}
