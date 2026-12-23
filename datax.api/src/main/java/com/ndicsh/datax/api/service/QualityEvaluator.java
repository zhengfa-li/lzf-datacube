package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 仅负责检测范围校验与只读聚合，归档和门禁由调用方处理。 */
@Component
final class QualityEvaluator {
    private final CatalogService catalog;
    private final MetadataService metadata;
    private final TaskService taskService;

    QualityEvaluator(CatalogService catalog, MetadataService metadata, TaskService taskService) {
        this.catalog = catalog;
        this.metadata = metadata;
        this.taskService = taskService;
    }

    void validateScope(SyncTask task, QualityRule rule) {
        Source target = catalog.source(task.getProjectId(), task.getTargetId());
        var table = new SchemaCheckService.Table(target, metadata.columns(target, task.getTargetTable()));
        QualityCheck.validateScope(task, rule, table, name -> {
            Source source = sourceFor(task, name);
            return new SchemaCheckService.Table(source, metadata.columns(source, name));
        });
    }

    private Source sourceFor(SyncTask task, String table) {
        if (task.getSourceTables() == null) {
            taskService.decode(task);
        }
        require(task.getSourceTables() != null && task.getSourceTables().contains(table),
                "对账来源表不在该任务的来源表中，请检查任务映射");
        return catalog.source(task.getProjectId(), task.getSourceId());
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
