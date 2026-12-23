package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.SourceInput;
import com.ndicsh.datax.api.dto.Inputs.WatermarkChoice;
import com.ndicsh.datax.api.entity.Asset;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.AssetMapper;
import com.ndicsh.datax.api.mapper.BackfillMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaUpdate;
import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.text;

/** 只查询当前项目的有效引用。地址切换时在项目锁内重新核对，不涉及账号、密码或描述。 */
@Service
public class SourceImpactService {
    private final AssetMapper assets;
    private final SyncTaskMapper tasks;
    private final WorkflowMapper workflows;
    private final WorkflowStore store;
    private final TaskRunMapper runs;
    private final WorkflowRunMapper workflowRuns;
    private final BackfillMapper backfills;

    public SourceImpactService(AssetMapper assets, SyncTaskMapper tasks, WorkflowMapper workflows,
                               WorkflowStore store, TaskRunMapper runs, WorkflowRunMapper workflowRuns,
                               BackfillMapper backfills) {
        this.assets = assets;
        this.tasks = tasks;
        this.workflows = workflows;
        this.store = store;
        this.runs = runs;
        this.workflowRuns = workflowRuns;
        this.backfills = backfills;
    }

    public record Reference(Long id, String name) {
    }

    public record IncrementalTask(Long id, String name, Long sourceId, String sourceTable, Long targetId,
                                  String targetTable, String direction, String syncMode, String watermarkColumn,
                                  String watermark) {
        static IncrementalTask from(SyncTask task, long sourceId) {
            boolean reads = task.getSourceId() == sourceId;
            boolean writes = task.getTargetId() == sourceId;
            String role = reads && writes ? "BOTH" : reads ? "SOURCE" : "TARGET";
            return new IncrementalTask(task.getId(), task.getName(), task.getSourceId(), task.getSourceTable(),
                    task.getTargetId(), task.getTargetTable(), role, task.getSyncMode(), task.getWatermarkColumn(),
                    task.getWatermark());
        }
    }

    public record Impact(String endpoint, List<Reference> assets, List<Reference> tasks, List<Reference> workflows,
                         List<IncrementalTask> incrementalTasks, boolean busy, String token) {
    }

    /** 调用方持有项目锁，全部选择通过后再在切库事务内更新指定的位点。 */
    void verify(Source current, SourceInput input, String schema, String token) {
        if (current.getHost().equalsIgnoreCase(input.host()) && current.getPort().equals(input.port())
                && current.getDatabaseName().equals(input.databaseName())
                && (!current.postgres() || schema.equals(current.getSchemaName()))) {
            require(input.watermarkChoices().isEmpty(), "数据源地址未变化，请刷新后重新核对增量位点");
            return;
        }
        Impact impact = inspect(current, true);
        require(!impact.busy(), "关联任务或工作流正在运行、等待重试、补数据或结果待核对，暂时不能切换数据源地址");
        if (!impact.tasks().isEmpty() || !impact.assets().isEmpty() || token != null) {
            require(impact.token().equals(token), "请刷新并确认数据源变更影响后再保存");
        }
        var resets = validateChoices(impact.incrementalTasks(), input.watermarkChoices());
        resets.forEach((task, start) -> require(tasks.update(lambdaUpdate(SyncTask.class)
                .eq(SyncTask::getProjectId, current.getProjectId()).eq(SyncTask::getId, task.id())
                .eq(SyncTask::getWatermark, task.watermark()).set(SyncTask::getWatermark, start)) == 1,
                "增量位点已变化，请刷新后重新核对"));
    }

    private static Map<IncrementalTask, String> validateChoices(List<IncrementalTask> affected,
                                                                List<WatermarkChoice> choices) {
        require(choices.size() == affected.size(), "请逐个确认受影响增量任务的位点处理方式");
        Map<Long, WatermarkChoice> byId = new HashMap<>();
        for (WatermarkChoice row : choices) {
            require(byId.put(row.taskId(), row) == null, "同一任务不能重复指定位点处理方式");
        }
        Map<IncrementalTask, String> resets = new LinkedHashMap<>();
        for (IncrementalTask task : affected) {
            var row = byId.get(task.id());
            require(row != null && task.watermark().equals(row.expectedWatermark()),
                    "任务「" + task.name() + "」的增量位点未确认或已变化，请刷新后重新核对");
            if ("KEEP".equals(row.watermarkAction())) {
                require(row.watermark() == null || task.watermark().equals(row.watermark()), "保留位点时不能修改起点");
                continue;
            }
            require("RESET".equals(row.watermarkAction()), "请选择保留原位点或重新指定起点");
            String value = text(row.watermark());
            if ("TIME".equals(task.syncMode())) {
                value = TimeWindow.normalize(value);
                require(!LocalDateTime.parse(value.replace(' ', 'T')).isAfter(LocalDateTime.now(SchedulingSql.ZONE)),
                        "时间增量起点不能晚于当前时间");
            } else {
                value = JobFactory.position(value).toString();
            }
            if (!task.watermark().equals(value)) {
                resets.put(task, value);
            }
        }
        return resets;
    }

    Impact inspect(Source source, boolean locking) {
        long project = source.getProjectId();
        long id = source.getId();
        List<Reference> tables = assets.selectList(lambdaQuery(Asset.class).select(Asset::getId, Asset::getName)
                        .eq(Asset::getProjectId, project).eq(Asset::getSourceId, id).orderByAsc(Asset::getId))
                .stream().map(a -> new Reference(a.getId(), a.getName())).toList();
        // 单任务派发也持有任务行锁，确保检查活动实例后、地址提交前不会穿插新的派发。
        List<SyncTask> linked = tasks.selectList(lambdaQuery(SyncTask.class)
                .select(SyncTask::getId, SyncTask::getName, SyncTask::getSourceId, SyncTask::getSourceTable,
                        SyncTask::getTargetId, SyncTask::getTargetTable, SyncTask::getSyncMode,
                        SyncTask::getWatermarkColumn, SyncTask::getWatermark)
                .eq(SyncTask::getProjectId, project).and(q -> q.eq(SyncTask::getSourceId, id)
                        .or().eq(SyncTask::getTargetId, id)).orderByAsc(SyncTask::getId).last(locking, "FOR UPDATE"));
        List<Reference> jobs = linked.stream().map(t -> new Reference(t.getId(), t.getName())).toList();
        List<IncrementalTask> cursors = linked.stream()
                .filter(t -> "INCREMENTAL".equals(t.getSyncMode()) || "TIME".equals(t.getSyncMode()))
                .map(t -> IncrementalTask.from(t, id)).toList();
        Set<Long> taskIds = jobs.stream().map(Reference::id).collect(Collectors.toSet());
        List<Reference> flows = taskIds.isEmpty() ? List.of() : workflows.selectList(lambdaQuery(Workflow.class)
                        .select(Workflow::getId, Workflow::getName, Workflow::getGraphJson)
                        .eq(Workflow::getProjectId, project).orderByAsc(Workflow::getId))
                .stream().filter(w -> store.decode(w.getGraphJson()).nodes().stream().anyMatch(node ->
                        taskIds.contains(node.taskId()) || node.external() != null && taskIds.contains(node.external().taskId())))
                .map(w -> new Reference(w.getId(), w.getName())).toList();
        boolean busy = !taskIds.isEmpty() && active(project, taskIds, flows.stream().map(Reference::id).toList());
        String endpoint = source.getHost() + ":" + source.getPort() + "/" + source.getDatabaseName()
                + (source.postgres() ? "." + source.getSchemaName() : "");
        // 无状态校验原地址和引用清单，预览后若发生变更须重新确认。
        String signature = id + "|" + endpoint + "|" + tables + "|" + jobs + "|" + flows + "|" + cursors;
        String token = UUID.nameUUIDFromBytes(signature.getBytes(StandardCharsets.UTF_8)).toString();
        return new Impact(endpoint, tables, jobs, flows, cursors, busy, token);
    }

    private boolean active(long project, Set<Long> taskIds, List<Long> workflowIds) {
        boolean hasFlows = !workflowIds.isEmpty();
        return runs.exists(lambdaQuery(TaskRun.class).eq(TaskRun::getProjectId, project)
                        .in(TaskRun::getTaskId, taskIds)
                        .and(q -> q.in(TaskRun::getStatus, TargetWriteGuard.OCCUPIED).or().isNotNull(TaskRun::getQualityDeadline)))
                || (hasFlows && workflowRuns.exists(lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getProjectId, project)
                        .in(WorkflowRun::getWorkflowId, workflowIds).in(WorkflowRun::getStatus, WorkflowStore.ACTIVE)))
                || backfills.exists(lambdaQuery(Backfill.class).eq(Backfill::getProjectId, project)
                        .in(Backfill::getStatus, BackfillGuard.ACTIVE).and(q -> q.in(Backfill::getTaskId, taskIds)
                                .or(hasFlows).in(hasFlows, Backfill::getWorkflowId, workflowIds)));
    }
}
