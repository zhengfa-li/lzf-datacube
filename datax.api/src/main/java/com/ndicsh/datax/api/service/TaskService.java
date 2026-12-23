package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaUpdate;
import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.checkProject;
import static com.ndicsh.datax.api.service.CatalogService.get;
import static com.ndicsh.datax.api.service.CatalogService.save;
import static com.ndicsh.datax.api.service.CatalogService.text;

/** 同步任务配置、映射序列化和调度参数校验。 */
@Service
public class TaskService {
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
    private final QualityRuleMapper qualityRules;

    public TaskService(SyncTaskMapper tasks, TaskRunMapper runs, CatalogService catalog, ObjectMapper json,
                       JobFactory factory, WorkflowStore workflows, SqlMappingService sql,
                       SchemaCheckService schemaCheck, BackfillGuard backfills, VersionStore versions,
                       ResourceRecords records, QualityRuleMapper qualityRules) {
        this.tasks = tasks;
        this.runs = runs;
        this.catalog = catalog;
        this.json = json;
        this.factory = factory;
        this.workflows = workflows;
        this.sql = sql;
        this.schemaCheck = schemaCheck;
        this.backfills = backfills;
        this.versions = versions;
        this.records = records;
        this.qualityRules = qualityRules;
    }

    /** 同一库的不同账号可共用上游，表名保留原始大小写。 */
    boolean matchesUpstream(SyncTask consumer, SyncTask producer) {
        if (!consumer.getProjectId().equals(producer.getProjectId())
                || !consumer.getSourceTables().contains(producer.getTargetTable())) {
            return false;
        }
        if (consumer.getSourceId().equals(producer.getTargetId())) {
            return true;
        }
        long projectId = producer.getProjectId();
        String source = catalog.source(projectId, consumer.getSourceId()).getEndpointKey();
        return source != null && source.equals(catalog.source(projectId, producer.getTargetId()).getEndpointKey());
    }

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
                .and(q -> q.in(TaskRun::getStatus, TargetWriteGuard.OCCUPIED).or().isNotNull(TaskRun::getQualityDeadline)));
    }

    @Transactional(rollbackFor = Exception.class)
    public SyncTask store(Long id, TaskInput input) {
        catalog.lockProject(input.projectId());
        SyncTask current = null;
        String watermark = text(input.watermark());
        int version = 0;
        if (id != null) {
            current = lock(id);
            checkProject(input.projectId(), current.getProjectId());
            version = versions.checkEdit(new VersionStore.Key(input.projectId(), "TASK", id), input.configVersion());
            require(!busy(id), "任务运行、等待重试、质量检测、补数据或结果待核对时不可修改");
            watermark = checkWatermark(current, input);
            workflows.checkTask(input.projectId(), id, false);
        }
        require(!tasks.exists(lambdaQuery(SyncTask.class).eq(SyncTask::getProjectId, input.projectId())
                .eq(SyncTask::getName, text(input.name())).ne(id != null, SyncTask::getId, id)), "任务名称已存在");
        SyncTask task = toTask(id, input, watermark);
        List<Node> references = id == null ? List.of() : workflows.scheduledReferences(input.projectId(), id);
        setMapping(task, input, task.getEnabled() || !references.isEmpty());
        for (Node node : references) {
            if (node.external() != null) {
                SyncTask consumer = id.equals(node.taskId()) ? task : find(node.taskId());
                SyncTask producer = id.equals(node.external().taskId()) ? task : find(node.external().taskId());
                require(matchesUpstream(consumer, producer), "修改会破坏已启用工作流中「" + node.taskName() + "」的外部上游依赖");
            }
        }
        task.setSchemaJson(schemaCheck.capture(task));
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

    /** 在任务行锁内确定本次实际位点。旧客户端的普通编辑不得写回表单打开时的位点。 */
    static String checkWatermark(SyncTask current, TaskInput input) {
        require(input.expectedWatermark() == null || input.expectedWatermark().equals(current.getWatermark()),
                "增量位点已变化，请关闭并刷新任务后重新编辑");
        if ("FULL".equals(current.getSyncMode()) || "FULL".equals(input.syncMode())) {
            return text(input.watermark());
        }
        boolean sameMode = Objects.equals(current.getSyncMode(), input.syncMode());
        if (input.watermarkAction() == null && sameMode
                && sameRange(current, input.sourceId(), input.sourceTable(), input.targetId(),
                input.targetTable(), text(input.watermarkColumn()))) {
            return current.getWatermark();
        }
        require(input.expectedWatermark() != null, "请刷新并核对原增量位点");
        if ("KEEP".equals(input.watermarkAction())) {
            require(sameMode, "数字与时间位点不能互用，请重新指定增量起点");
            require(Objects.equals(current.getWatermark(), text(input.watermark())),
                    "保留位点时不能修改起点，请选择重新指定");
            return current.getWatermark();
        }
        require("RESET".equals(input.watermarkAction()), "增量范围已变化，请明确保留原增量位点或重新指定起点");
        require(!text(input.watermark()).isEmpty(), "重置位点时请重新指定起点");
        return text(input.watermark());
    }

    private static SyncTask toTask(Long id, TaskInput input, String watermark) {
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
        if ("TIME".equals(task.getSyncMode())) {
            task.setWatermark(TimeWindow.normalize(watermark));
        } else {
            require(task.getDelayMinutes() == 0 && task.getLookbackMinutes() == 0, "只有时间增量支持延迟和回看");
            task.setWatermark(watermark.isEmpty() ? "0" : JobFactory.position(watermark).toString());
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
            LocalDateTime next = nextTime(task.getCron(), LocalDateTime.now(SchedulingSql.ZONE));
            task.setNextRunTime(task.getEnabled() ? next : null);
        }
        return task;
    }

    private void setMapping(SyncTask task, TaskInput input, boolean scheduled) {
        try {
            var watch = schemaCheck.watch(task);
            if ("SQL".equals(task.getMappingMode())) {
                require(task.getSplitPk().isEmpty(), "SQL 映射不支持主键分片");
                require("FULL".equals(task.getSyncMode()), "SQL 模式使用全量读取，筛选条件请写入 SQL");
                task.setQuerySql(text(input.querySql()));
                task.setMappings(input.mappings());
                var source = catalog.source(task.getProjectId(), task.getSourceId());
                var target = catalog.source(task.getProjectId(), task.getTargetId());
                var analysis = sql.analyze(source, target, task, watch);
                if (scheduled) {
                    analysis.requireRunnable();
                    factory.sqlPlan(task, source, target, true, watch, analysis);
                }
                var inspection = analysis.inspection();
                task.setSourceTable(inspection.sourceTables().get(0));
                task.setSourceTables(inspection.sourceTables());
                task.setMappings(inspection.forStorage(input.mappings()));
                task.setMappingJson(json.writeValueAsString(new MappingDefinition("SQL", task.getQuerySql(),
                        inspection.sourceTables(), task.getMappings(),
                        inspection.issues(), null, null)));
            } else {
                require(input.mappings() != null && !input.mappings().isEmpty(), "请设置字段映射");
                MetadataService.quote(task.getSourceTable());
                task.setMappings(input.mappings());
                task.setSourceTables(List.of(task.getSourceTable()));
                JobFactory.Plan plan = factory.build(task, true, watch);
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
            if (scheduled) {
                checkStrongRules(task, watch);
            }
        } catch (JacksonException e) {
            throw new BusinessException("字段映射格式错误", e);
        }
    }

    /** 使用实时结构检查映射和强规则，弱规则与提示性风险不阻断调度。 */
    void requireRunnable(SyncTask task) {
        var watch = schemaCheck.watch(task);
        factory.build(task, true, watch);
        checkStrongRules(task, watch);
    }

    public void checkManualRun(long id) {
        require(!busy(id), "任务正在运行、等待重试、质量检测、补数据或结果待核对");
        requireRunnable(find(id));
    }

    private void checkStrongRules(SyncTask task, SchemaCheckService.Watch watch) {
        if (task.getId() == null) {
            return;
        }
        var rules = qualityRules.selectList(lambdaQuery(QualityRule.class).eq(QualityRule::getTaskId, task.getId())
                .eq(QualityRule::getEnabled, true).eq(QualityRule::getStrongRule, true));
        for (QualityRule rule : rules) {
            try {
                QualityCheck.validateScope(task, rule, watch.target(), watch::source);
            } catch (BusinessException ex) {
                throw new BusinessException("质量强规则 #" + rule.getId() + "，" + ex.getMessage(), ex);
            }
        }
    }

    /** 每个任务单独提交，仅更新调度字段，保留原增量位点和表结构基线。 */
    @Transactional(rollbackFor = Exception.class)
    void changeSchedule(long projectId, long id, int configVersion, boolean enabled) {
        catalog.lockProject(projectId);
        SyncTask current = lock(id);
        checkProject(projectId, current.getProjectId());
        int version = versions.checkEdit(new VersionStore.Key(projectId, "TASK", id), configVersion);
        if (Boolean.valueOf(enabled).equals(current.getEnabled())) {
            return;
        }
        require(!busy(id), "任务正在运行、等待重试、质量检测、补数据或结果待核对");
        workflows.checkTask(projectId, id, false);
        LocalDateTime next = enabled ? nextTime(current.getCron(), LocalDateTime.now(SchedulingSql.ZONE)) : null;
        require(tasks.update(lambdaUpdate(SyncTask.class).eq(SyncTask::getId, id)
                .set(SyncTask::getEnabled, enabled).set(SyncTask::getNextRunTime, next)) == 1, "更新任务调度失败");
        versions.recordTask(current, find(id), version);
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(long id) {
        long projectId = find(id).getProjectId();
        catalog.lockProject(projectId);
        lock(id);
        workflows.checkTask(projectId, id, true);
        require(!busy(id), "请等待运行、重试、质量检测或补数据结束，并核对待确认的执行结果");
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
        } catch (JacksonException e) {
            throw new BusinessException("任务字段映射损坏", e);
        }
    }
}
