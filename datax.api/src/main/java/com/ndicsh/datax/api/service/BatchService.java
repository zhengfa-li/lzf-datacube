package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.PhysicalTable;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.service.MetadataService.Column;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaUpdate;
import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.MetadataService.quote;

/** 两步批量建表及建任务。每张表独立提交，绝不回删已经创建的外部表。 */
@Service
public class BatchService {
    private static final int PREVIEW_LIMIT = 128;
    private static final Duration VALIDITY = Duration.ofMinutes(10);
    private final CatalogService catalog;
    private final MetadataService metadata;
    private final TaskService tasks;
    private final BatchTableCreator creator;
    private final ObjectMapper json;
    private final SchemaCheckService schemas;
    private final SyncTaskMapper mapper;
    private final Map<String, Ticket> tickets = new LinkedHashMap<>();

    public BatchService(CatalogService catalog, MetadataService metadata, TaskService tasks,
                        BatchTableCreator creator, ObjectMapper json, SchemaCheckService schemas,
                        SyncTaskMapper mapper) {
        this.catalog = catalog;
        this.metadata = metadata;
        this.tasks = tasks;
        this.creator = creator;
        this.json = json;
        this.schemas = schemas;
        this.mapper = mapper;
    }

    public record Item(@Size(max = 128) String sourceTable, @Size(max = 128) String targetTable,
                       @Size(max = 160) String taskName) {
        @JsonAnySetter
        public void reject(String key, Object value) {
            throw new IllegalArgumentException("批量配置不接受额外字段或 SQL");
        }
    }

    public record Input(@NotNull @Positive Long projectId, @NotNull @Positive Long sourceId,
                        @NotNull @Positive Long targetId, @NotNull @Pattern(regexp = "insert|update") String writeMode,
                        @NotNull @Size(min = 1, max = 50) List<@NotNull @Valid Item> items,
                        @Size(max = 36) String token) {
        @JsonAnySetter
        public void reject(String key, Object value) {
            throw new IllegalArgumentException("只接受批量配置和预览凭据");
        }
    }

    public record Row(String sourceTable, String targetTable, String taskName, String action, String ddl,
                      List<Mapping> mappings, List<String> warnings, boolean success, String message, Long taskId) {
        Row finish(String detail, Long id) {
            return new Row(sourceTable, targetTable, taskName, action, ddl, mappings, warnings, id != null, detail, id);
        }
    }

    public record Result(String token, List<Row> items) {
    }

    private record Ticket(Instant expires, String request, List<String> signatures) {
    }

    private record Plan(Row row, Source target, BatchDdl.Layout layout, String signature) {
    }

    private record Context(Source source, Source target, Set<String> from, Set<String> to) {
    }

    public Result preview(Input input) {
        List<Plan> plans = prepare(input);
        String token = "";
        if (plans.stream().anyMatch(p -> p.row().success())) {
            token = remember(new Ticket(Instant.now().plus(VALIDITY), fingerprint(input),
                    plans.stream().map(Plan::signature).toList()));
        }
        return new Result(token, plans.stream().map(Plan::row).toList());
    }

    private synchronized String remember(Ticket ticket) {
        Instant now = Instant.now();
        tickets.values().removeIf(t -> !t.expires().isAfter(now));
        if (tickets.size() >= PREVIEW_LIMIT) {
            tickets.remove(tickets.keySet().iterator().next());
        }
        String token = UUID.randomUUID().toString();
        tickets.put(token, ticket);
        return token;
    }

    private synchronized Ticket consume(Input input) {
        Ticket ticket = tickets.remove(input.token());
        require(ticket != null && ticket.expires().isAfter(Instant.now()), "请先预览，凭据仅可在十分钟内使用一次");
        require(ticket.request().equals(fingerprint(input)), "配置与预览不一致，请重新预览");
        return ticket;
    }

    private String fingerprint(Input input) {
        return digest(List.of(input.projectId(), input.sourceId(), input.targetId(), input.writeMode(), input.items()));
    }

    private String digest(Object value) {
        try {
            byte[] data = json.writeValueAsBytes(value);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException | JacksonException ex) {
            throw new IllegalStateException("生成预览校验值失败", ex);
        }
    }

    public Result confirm(Input input) {
        Ticket ticket = consume(input);
        List<Plan> plans = prepare(input);
        List<Row> results = new ArrayList<>();
        for (int i = 0; i < plans.size(); i++) {
            Plan plan = plans.get(i);
            if (!plan.row().success()) {
                results.add(plan.row());
            } else if (!plan.signature().equals(ticket.signatures().get(i))) {
                results.add(plan.row().finish("预览后配置或表结构发生变化，请重新预览", null));
            } else {
                results.add(apply(input, plan));
            }
        }
        return new Result("", results);
    }

    private List<Plan> prepare(Input input) {
        Source source = catalog.source(input.projectId(), input.sourceId());
        Source target = catalog.source(input.projectId(), input.targetId());
        creator.checkAccount(source);
        creator.checkAccount(target);
        Set<String> names = tasks.list(input.projectId()).stream()
                .map(t -> t.getName().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        Context context = new Context(source, target, Set.copyOf(metadata.tables(source)),
                Set.copyOf(metadata.tables(target)));
        Set<String> sources = new HashSet<>();
        Set<PhysicalTable> targets = new HashSet<>();
        List<Plan> plans = new ArrayList<>();
        for (Item item : input.items()) {
            try {
                quote(source, item.sourceTable());
                quote(target, item.targetTable());
                String name = CatalogService.text(item.taskName());
                require(!name.isEmpty() && name.length() <= 80, "任务名称需为 1 至 80 个字符");
                require(sources.add(item.sourceTable()), "来源表重复");
                require(targets.add(PhysicalTable.of(target, item.targetTable())), "本批次目标表重复");
                require(names.add(name.toLowerCase(Locale.ROOT)), "任务名称重复或已存在");
                plans.add(plan(context, item, input.writeMode()));
            } catch (BusinessException ex) {
                plans.add(new Plan(new Row(item.sourceTable(), item.targetTable(), item.taskName(), "BLOCKED", "",
                        List.of(), List.of(), false, ex.getMessage(), null), target, null, ""));
            }
        }
        return plans;
    }

    private Plan plan(Context context, Item item, String mode) {
        Source source = context.source();
        Source target = context.target();
        require(context.from().contains(item.sourceTable()), "来源表不存在或没有读取权限");
        require(MetadataService.visible(target, item.targetTable()), "管理表不能作为目标");
        require(!PhysicalTable.of(source, item.sourceTable()).equals(PhysicalTable.of(target, item.targetTable())),
                "来源和目标是同一张表，请修改目标表名");
        List<Column> from = metadata.columns(source, item.sourceTable());
        require(from.size() <= 1024, "来源字段不能超过 1024 个");
        boolean exists = context.to().contains(item.targetTable());
        BatchDdl.Layout layout = exists ? null : BatchDdl.create(target, item.targetTable(), from);
        List<Column> to = exists ? metadata.columns(target, item.targetTable()) : layout.columns();
        List<String> warnings = new ArrayList<>();
        if (!exists) {
            warnings.addAll(layout.warnings());
        }
        List<Mapping> mappings = match(source, target, from, to, warnings);
        List<String> writes = mappings.stream().map(Mapping::target).toList();
        JobFactory.checkRequiredColumns(writes, to);
        if ("update".equals(mode)) {
            List<String> keys = to.stream().filter(Column::primaryKey).map(Column::name).toList();
            require(writes.containsAll(keys), "更新模式需要匹配所有目标主键，请改为追加或预建带业务主键的表");
            if (keys.isEmpty() && !target.postgres()) {
                warnings.add("目标表没有主键，若也没有唯一键，重复执行会追加数据。");
            }
        }
        JobFactory.configureWrite(new HashMap<>(), target, mode, to, writes);
        Row row = new Row(item.sourceTable(), item.targetTable(), item.taskName().strip(),
                exists ? "EXISTING" : "CREATE", exists ? "" : layout.ddl(), mappings, warnings, true,
                exists ? "复用目标表，不修改结构" : "创建目标表后生成任务", null);
        String signature = digest(List.of(JdbcConnections.url(source), source.getUsername(),
                JdbcConnections.url(target), target.getUsername(), from, to, row));
        return new Plan(row, target, layout, signature);
    }

    private static List<Mapping> match(Source source, Source target, List<Column> from,
                                       List<Column> to, List<String> warnings) {
        Map<String, Column> fields = new HashMap<>();
        for (Column column : to) {
            String key = column.name().toLowerCase(Locale.ROOT);
            require(fields.put(key, column) == null, "目标字段名仅大小写不同，请使用单表映射");
        }
        List<Mapping> mappings = new ArrayList<>();
        for (Column column : from) {
            Column destination = fields.get(column.name().toLowerCase(Locale.ROOT));
            if (destination == null) {
                warnings.add("未映射来源字段 " + column.name());
                continue;
            }
            quote(source, column.name());
            quote(target, destination.name());
            mappings.add(new Mapping(column.name(), destination.name()));
            String risk = MappingCompatibility.risk(column, destination);
            if (!risk.isEmpty()) {
                warnings.add(risk);
            } else if (!column.type().equalsIgnoreCase(destination.type())) {
                warnings.add(column.name() + " 类型转换 " + column.type() + " → " + destination.type());
            }
        }
        require(!mappings.isEmpty(), "没有可映射的同名字段，请使用单表映射");
        return mappings;
    }

    private Row apply(Input input, Plan plan) {
        Row row = plan.row();
        boolean created = false;
        try {
            if (plan.layout() != null) {
                creator.create(plan.target(), plan.layout());
                created = true;
            }
            TaskInput task = new TaskInput(input.projectId(), row.taskName(), input.sourceId(), row.sourceTable(),
                    input.targetId(), row.targetTable(), "FIELD", "", row.mappings(), "FULL", "", "0", null,
                    input.writeMode(), 1, 3600, "", false, "批量生成", 0, 60, 0, 0, null, "", null);
            SyncTask saved = tasks.store(null, task);
            return row.finish(created ? "已建表并生成任务" : "已复用原表并生成任务", saved.getId());
        } catch (RuntimeException ex) {
            String detail = ex instanceof BusinessException ? ex.getMessage() : "操作失败，请检查数据库权限与表结构";
            return row.finish((created ? "目标表已建，任务未生成。请修正后复用该表。" : "") + detail, null);
        }
    }

    public SchemaCheckService.Check check(long id) {
        return schemas.check(tasks.find(id));
    }

    @Transactional(rollbackFor = Exception.class)
    public SchemaCheckService.Check baseline(long id) {
        catalog.lockProject(tasks.find(id).getProjectId());
        SyncTask task = tasks.lock(id);
        require(!tasks.busy(id), "任务运行中，暂不能建立基线");
        require(task.getSchemaJson() == null || task.getSchemaJson().isBlank(), "已有基线，如需更新请重新保存同步任务");
        String snapshot = schemas.capture(task);
        require(mapper.update(null, lambdaUpdate(SyncTask.class).eq(SyncTask::getId, id)
                .set(SyncTask::getSchemaJson, snapshot)) == 1, "任务已失效，请刷新");
        task.setSchemaJson(snapshot);
        return schemas.check(task);
    }
}
