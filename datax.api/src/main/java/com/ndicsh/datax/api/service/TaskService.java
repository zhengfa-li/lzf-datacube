package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.Inputs.SqlInput;
import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.checkProject;
import static com.ndicsh.datax.api.service.CatalogService.get;
import static com.ndicsh.datax.api.service.CatalogService.save;
import static com.ndicsh.datax.api.service.CatalogService.text;

/** 同步任务配置、映射序列化和调度参数校验。 */
@Service
@RequiredArgsConstructor
public class TaskService {
    private static final Pattern WATERMARK = Pattern.compile("-?[0-9]{1,20}");
    private static final Pattern CRON_SEPARATOR = Pattern.compile("\\s+");
    private static final int CRON_FIELDS = 6;
    private final SyncTaskMapper tasks;
    private final TaskRunMapper runs;
    private final CatalogService catalog;
    private final ObjectMapper json;
    private final JobFactory factory;
    private final WorkflowStore workflows;
    private final SqlMappingService sql;
    private final SchemaCheckService schemaCheck;
    private final BackfillGuard backfills;
    private final VersionStore versions;
    private final ResourceRecords records;

    /** 普通字段映射仍用数组，带提示或分片键时按模式保存。旧对象缺少模式，仍按 SQL 读取。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record MappingDefinition(String mappingMode, String querySql, List<String> sourceTables,
                                     List<Mapping> mappings, List<SqlIssue> issues, List<String> warnings,
                                     String splitPk) {
        List<SqlIssue> messages() {
            if (issues != null) {
                return issues;
            }
            return warnings == null ? List.of() : warnings.stream().map(SqlIssue::legacy).toList();
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<SyncTask> list(long projectId) {
        var rows = tasks.selectList(lambdaQuery(SyncTask.class).eq(SyncTask::getProjectId, projectId)
                .orderByDesc(SyncTask::getId)).stream().map(this::decode).toList();
        var current = versions.currentVersions(projectId, "TASK");
        rows.forEach(row -> row.setConfigVersion(current.getOrDefault(row.getId(), 1)));
        return rows;
    }

    public SyncTask find(long id) {
        return decode(get(tasks, id));
    }

    SyncTask lock(long id) {
        SyncTask current = tasks.selectOne(lambdaQuery(SyncTask.class).eq(SyncTask::getId, id).last("FOR UPDATE"));
        require(current != null, "任务不存在或已删除");
        return decode(current);
    }

    boolean busy(long id) {
        return busy(id, null);
    }

    boolean busy(long id, Long batchId) {
        return backfills.usesTask(id, batchId) || runs.exists(lambdaQuery(TaskRun.class).eq(TaskRun::getTaskId, id)
                .in(TaskRun::getStatus, "QUEUED", "RUNNING", "RETRY_WAIT"));
    }

    @Transactional(rollbackFor = Exception.class)
    public SyncTask store(Long id, TaskInput input) {
        catalog.lockProject(input.projectId());
        SyncTask current = null;
        int version = 0;
        if (id != null) {
            current = lock(id);
            checkProject(input.projectId(), current.getProjectId());
            version = versions.checkEdit(new VersionStore.Key(input.projectId(), "TASK", id), input.configVersion());
            require(!busy(id), "运行、重试或补数据中的任务不可修改");
            checkWatermark(current, input);
            workflows.checkTask(input.projectId(), id, false);
        }
        require(!tasks.exists(lambdaQuery(SyncTask.class).eq(SyncTask::getProjectId, input.projectId())
                .eq(SyncTask::getName, text(input.name())).ne(id != null, SyncTask::getId, id)), "任务名称已存在");
        SyncTask task = toTask(id, input);
        setMapping(task, input);
        task.setSchemaJson(schemaCheck.capture(decode(task)));
        SyncTask saved = decode(save(tasks, task));
        versions.recordTask(current, saved, version);
        return saved;
    }

    static boolean sameRange(SyncTask current, Long sourceId, String sourceTable, Long targetId, String targetTable,
                             String watermarkColumn) {
        return Objects.equals(current.getSourceId(), sourceId) && Objects.equals(current.getSourceTable(), sourceTable)
                && Objects.equals(current.getTargetId(), targetId)
                && Objects.equals(current.getTargetTable(), targetTable)
                && Objects.equals(current.getWatermarkColumn(), watermarkColumn);
    }

    /** 编辑和回滚共用任务行锁。只有增量范围变化时才强制确认，历史配置不保存选择或位点。 */
    static void checkWatermark(SyncTask current, TaskInput input) {
        require(input.expectedWatermark() == null || input.expectedWatermark().equals(current.getWatermark()),
                "增量位点已变化，请关闭并刷新任务后重新编辑");
        if ("FULL".equals(current.getSyncMode()) || "FULL".equals(input.syncMode())) {
            return;
        }
        boolean sameMode = Objects.equals(current.getSyncMode(), input.syncMode());
        if (sameMode && sameRange(current, input.sourceId(), input.sourceTable(), input.targetId(),
                input.targetTable(), text(input.watermarkColumn()))) {
            return;
        }
        require(input.expectedWatermark() != null, "增量范围已变化，请刷新并核对原增量位点");
        if ("KEEP".equals(input.watermarkAction())) {
            require(sameMode, "数字与时间位点不能互用，请重新指定增量起点");
            require(Objects.equals(current.getWatermark(), text(input.watermark())),
                    "保留位点时不能修改起点，请选择重新指定");
        } else {
            require("RESET".equals(input.watermarkAction()) && !text(input.watermark()).isEmpty(),
                    "增量范围已变化，请明确保留原增量位点或重新指定起点");
        }
    }

    private static SyncTask toTask(Long id, TaskInput input) {
        SyncTask task = new SyncTask();
        task.setId(id);
        task.setProjectId(input.projectId());
        task.setName(text(input.name()));
        task.setDescription(text(input.description()));
        task.setSourceId(input.sourceId());
        task.setSourceTable(input.sourceTable());
        task.setTargetId(input.targetId());
        task.setTargetTable(input.targetTable());
        task.setMappingMode("SQL".equals(input.mappingMode()) ? "SQL" : "FIELD");
        task.setSyncMode(input.syncMode());
        task.setWatermarkColumn(text(input.watermarkColumn()));
        task.setDelayMinutes(input.delayMinutes() == null ? 0 : input.delayMinutes());
        task.setLookbackMinutes(input.lookbackMinutes() == null ? 0 : input.lookbackMinutes());
        require(task.getDelayMinutes() >= 0 && task.getLookbackMinutes() >= 0, "延迟和回看分钟数不能为负数");
        String lower = text(input.watermark());
        if ("TIME".equals(task.getSyncMode())) {
            task.setWatermark(TimeWindow.normalize(lower));
        } else {
            require(task.getDelayMinutes() == 0 && task.getLookbackMinutes() == 0, "只有时间增量支持延迟和回看");
            lower = lower.isEmpty() ? "0" : lower;
            require(WATERMARK.matcher(lower).matches(), "增量位点必须是 1 至 20 位整数");
            task.setWatermark(new BigInteger(lower).toString());
        }
        task.setRetryCount(input.retryCount() == null ? 0 : input.retryCount());
        task.setRetryIntervalSeconds(input.retryIntervalSeconds() == null ? 60 : input.retryIntervalSeconds());
        require("update".equals(input.writeMode()) || (task.getRetryCount() == 0 && !"TIME".equals(task.getSyncMode())),
                "时间增量或自动重试需要按主键更新写入");
        task.setWriteMode(input.writeMode());
        task.setChannel(input.channel());
        task.setSplitPk(text(input.splitPk()));
        task.setTimeoutSeconds(input.timeoutSeconds());
        task.setCron(text(input.cron()));
        task.setEnabled(!task.getCron().isEmpty() && Boolean.TRUE.equals(input.enabled()));
        if (!task.getCron().isBlank()) {
            LocalDateTime next = nextTime(task.getCron(), LocalDateTime.now());
            task.setNextRunTime(task.getEnabled() ? next : null);
        }
        return task;
    }

    private void setMapping(SyncTask task, TaskInput input) {
        try {
            if ("SQL".equals(task.getMappingMode())) {
                require(task.getSplitPk().isEmpty(), "SQL 映射不支持主键分片");
                require("FULL".equals(task.getSyncMode()), "SQL 模式使用全量读取，筛选条件请写入 SQL");
                var inspection = sql.inspect(new SqlInput(task.getProjectId(), task.getSourceId(), input.querySql(),
                        task.getTargetId(), task.getTargetTable(), task.getWriteMode(), input.mappings()));
                task.setSourceTable(inspection.sourceTables().get(0));
                task.setMappingJson(json.writeValueAsString(new MappingDefinition("SQL", text(input.querySql()),
                        inspection.sourceTables(), inspection.forStorage(input.mappings()),
                        inspection.issues(), null, null)));
            } else {
                require(input.mappings() != null && !input.mappings().isEmpty(), "请设置字段映射");
                MetadataService.quote(task.getSourceTable());
                task.setMappings(input.mappings());
                JobFactory.Plan plan = factory.build(task, true);
                List<String> risks = plan == null ? List.of() : plan.mappingRisks();
                if (!risks.isEmpty() || !task.getSplitPk().isEmpty()) {
                    List<SqlIssue> issues = risks.stream()
                            .map(message -> new SqlIssue(SqlIssue.Level.RISK, message)).toList();
                    task.setMappingJson(json.writeValueAsString(new MappingDefinition("FIELD", "",
                            List.of(task.getSourceTable()), input.mappings(), issues, null, task.getSplitPk())));
                } else {
                    task.setMappingJson(json.writeValueAsString(input.mappings()));
                }
            }
        } catch (JsonProcessingException e) {
            throw new BusinessException("字段映射格式错误", e);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(long id) {
        long projectId = find(id).getProjectId();
        catalog.lockProject(projectId);
        lock(id);
        workflows.checkTask(projectId, id, true);
        require(!busy(id), "请先停止运行中的任务");
        records.remove(projectId, "TASK", id);
        require(tasks.deleteById(id) == 1, "任务已失效，请刷新");
    }

    static LocalDateTime nextTime(String cron, LocalDateTime after) {
        require(cron != null && CRON_SEPARATOR.split(cron).length == CRON_FIELDS, "请填写六段式 Cron 表达式");
        LocalDateTime next;
        try {
            next = CronExpression.parse(cron).next(after);
        } catch (IllegalArgumentException e) {
            throw new BusinessException("请填写六段式 Cron 表达式", e);
        }
        require(next != null, "未找到可用的调度时间");
        return next;
    }

    SyncTask decode(SyncTask task) {
        try {
            if (task.getMappingJson().stripLeading().startsWith("[")) {
                task.setMappingMode("FIELD");
                task.setSplitPk("");
                task.setMappings(json.readValue(task.getMappingJson(), new TypeReference<List<Mapping>>() { }));
                task.setSourceTables(List.of(task.getSourceTable()));
                task.setQuerySql("");
                task.setWarnings(List.of());
                task.setIssues(List.of());
            } else {
                MappingDefinition definition = json.readValue(task.getMappingJson(), MappingDefinition.class);
                task.setMappingMode("FIELD".equals(definition.mappingMode()) ? "FIELD" : "SQL");
                task.setSplitPk(text(definition.splitPk()));
                task.setQuerySql(definition.querySql());
                task.setSourceTables(definition.sourceTables());
                task.setMappings(definition.mappings());
                task.setIssues(definition.messages());
                task.setWarnings(task.getIssues().stream().map(SqlIssue::message).toList());
            }
            return task;
        } catch (JsonProcessingException e) {
            throw new BusinessException("任务字段映射损坏", e);
        }
    }
}
