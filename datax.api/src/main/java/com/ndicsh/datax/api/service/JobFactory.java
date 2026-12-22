package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.MetadataService.quote;

/** DataX 参数只来自已检查的字段和受控选项。支持表同步、SQL 查询和按位点或时间窗口增量。 */
@Component
@RequiredArgsConstructor
public class JobFactory {
    private static final Pattern POSITION = Pattern.compile("-?[0-9]{1,20}");
    private static final Pattern INTEGER_TYPE = Pattern.compile("(?i)(tinyint|smallint|mediumint|int|bigint).*");
    private static final Pattern SPLIT_INTEGER = Pattern.compile(
            "(?i)(?:tinyint|smallint|mediumint|int|integer|bigint)(?:\\(\\d+\\))?(?: unsigned)?(?: zerofill)?");

    private final CatalogService catalog;
    private final MetadataService metadata;
    private final SecretStore secrets;
    private final SqlMappingService sql;
    private final SchemaCheckService schemas;

    public record Plan(Map<String, Object> job, String lowerBound, String upperBound, List<String> schemaChanges,
                       List<String> mappingRisks) {
        public Plan(Map<String, Object> job, String lowerBound, String upperBound, List<String> schemaChanges) {
            this(job, lowerBound, upperBound, schemaChanges, List.of());
        }

        public Plan(Map<String, Object> job, String upperBound) {
            this(job, null, upperBound, List.of());
        }

        @Override
        public String toString() {
            return "Plan[upperBound=" + upperBound + "]";
        }
    }

    public Plan build(SyncTask task, boolean masked) {
        return build(task, masked, schemas.watch(task));
    }

    Plan build(SyncTask task, boolean masked, SchemaCheckService.Watch watch) {
        Source source = catalog.source(task.getProjectId(), task.getSourceId());
        Source target = catalog.source(task.getProjectId(), task.getTargetId());
        try {
            return "SQL".equals(task.getMappingMode()) ? sqlPlan(task, source, target, masked, watch)
                    : tablePlan(task, source, target, masked, watch);
        } catch (BusinessException ex) {
            List<String> changes = watch.changes();
            if (changes.isEmpty()) {
                throw ex;
            }
            // 不兼容时沿用本次失败告警，附带结构变化，避免同一实例重复通知。
            String reason = ex.getMessage() + "。表结构变更，" + String.join("，", changes);
            throw new BusinessException(reason.substring(0, Math.min(1000, reason.length())), ex);
        }
    }

    private Plan tablePlan(SyncTask task, Source source, Source target, boolean masked,
                           SchemaCheckService.Watch watch) {
        require(!sameEndpoint(source, target) || !sameTable(source, task.getSourceTable(), task.getTargetTable()),
                "源表和目标表不能相同");
        List<Column> from = metadata.columns(source, task.getSourceTable());
        watch.inspect(true, source, task.getSourceTable(), from);
        List<Column> to = metadata.columns(target, task.getTargetTable());
        watch.inspect(false, target, task.getTargetTable(), to);
        List<String> reads = task.getMappings().stream().map(Mapping::source).toList();
        List<String> writes = task.getMappings().stream().map(Mapping::target).toList();
        checkColumns(reads, from);
        checkColumns(writes, to);
        checkRequiredColumns(writes, to);
        checkReplay(task, to, writes);
        Map<String, Object> reader = parameters(source, task.getSourceTable(), reads, true, masked);
        if (!task.getSplitPk().isEmpty()) {
            String key = splitKey(task, from);
            metadata.checkSplitKey(source, task.getSourceTable(), key);
            reader.put("splitPk", key);
        }
        Map<String, Object> writer = parameters(target, task.getTargetTable(), writes, false, masked);
        configureWrite(writer, target, task.getWriteMode(), to, writes);
        String filter = MetadataService.validFilter(source, from);
        String upper = "";
        if ("INCREMENTAL".equals(task.getSyncMode())) {
            String field = task.getWatermarkColumn();
            require(from.stream().anyMatch(c -> c.name().equals(field)
                            && INTEGER_TYPE.matcher(c.type()).matches()),
                    "增量字段必须是源表的递增整数列");
            BigInteger lower = position(task.getWatermark());
            // 重试沿用首轮确定的上界，避免源端新增数据混入同一批次。
            String frozen = task.getWindowUpper();
            BigInteger end = frozen == null || frozen.isEmpty()
                    ? metadata.maximum(source, task.getSourceTable(), field, from, lower) : position(frozen);
            require(end.compareTo(lower) >= 0, "增量上界不能小于起始位点");
            upper = end.toString();
            filter = bounds(filter, quote(source, field), lower.toString(), upper);
        } else if ("TIME".equals(task.getSyncMode())) {
            filter = TimeWindow.filter(task, source, from, filter);
            upper = TimeWindow.upper(task);
        }
        if (!filter.isEmpty()) {
            reader.put("where", filter);
        }
        List<String> risks = masked ? MappingCompatibility.inspect(task.getMappings(), from, to) : List.of();
        return plan(task, source, target, reader, writer, upper, watch.changes(), risks);
    }

    static String splitKey(SyncTask task, List<Column> columns) {
        require(task.getChannel() != null && task.getChannel() >= 2 && task.getChannel() <= 8,
                "主键分片需要 2 至 8 个并发通道");
        List<Column> keys = columns.stream().filter(Column::primaryKey).toList();
        require(keys.size() == 1 && SPLIT_INTEGER.matcher(keys.get(0).type()).matches(),
                "主键分片要求来源表具有单列整数主键");
        String name = keys.get(0).name();
        require(name.equals(task.getSplitPk()), "分片键与来源表主键不一致，请核对后重新配置");
        return name;
    }

    private Plan sqlPlan(SyncTask task, Source source, Source target, boolean masked, SchemaCheckService.Watch watch) {
        require(task.getSplitPk().isEmpty(), "SQL 映射不支持主键分片");
        SqlMappingService.Analysis analysis = sql.analyze(source, target, task, watch);
        analysis.requireRunnable();
        List<String> writes = analysis.inspection().mappings().stream().map(Mapping::target).toList();
        checkReplay(task, analysis.targets(), writes);
        Map<String, Object> reader = credentials(source, masked);
        reader.put("connection", List.of(Map.of("jdbcUrl", List.of(MetadataService.url(source)),
                "querySql", List.of(analysis.preparedSql()))));
        Map<String, Object> writer = parameters(target, task.getTargetTable(), writes, false, masked);
        configureWrite(writer, target, task.getWriteMode(), analysis.targets(), writes);
        List<String> risks = analysis.inspection().issues().stream()
                .filter(issue -> issue.level() == SqlIssue.Level.RISK).map(SqlIssue::message).toList();
        return plan(task, source, target, reader, writer, "", watch.changes(), risks);
    }

    private Plan plan(SyncTask task, Source source, Source target, Map<String, Object> reader,
                      Map<String, Object> writer, String upper, List<String> changes, List<String> risks) {
        var pair = Map.of("reader", Map.of("name", source.postgres() ? "postgresqlreader" : "mysqlreader",
                        "parameter", reader),
                "writer", Map.of("name", target.postgres() ? "postgresqlwriter" : "mysqlwriter", "parameter", writer));
        var setting = Map.of("speed", Map.of("channel", task.getChannel()), "errorLimit", Map.of("record", 0));
        String lower = upper.isEmpty() ? null
                : "TIME".equals(task.getSyncMode()) ? TimeWindow.lower(task) : position(task.getWatermark()).toString();
        return new Plan(Map.of("job", Map.of("content", List.of(pair), "setting", setting)), lower, upper,
                changes, risks);
    }

    static BigInteger position(String value) {
        require(value != null && POSITION.matcher(value).matches(), "增量位点和上界必须是 1 至 20 位整数");
        return new BigInteger(value);
    }

    static void checkReplay(SyncTask task, List<Column> columns, List<String> writes) {
        boolean retry = task.getRetryCount() != null && task.getRetryCount() > 0;
        if (!retry && !Boolean.TRUE.equals(task.getBackfill()) && !"TIME".equals(task.getSyncMode())) {
            return;
        }
        List<String> keys = columns.stream().filter(Column::primaryKey).map(Column::name).toList();
        require("update".equals(task.getWriteMode()) && !keys.isEmpty() && writes.containsAll(keys),
                "时间增量、自动重试和补数据需要主键更新模式，并映射目标表全部主键");
    }

    static void configureWrite(Map<String, Object> writer, Source target, String mode,
                               List<Column> columns, List<String> writes) {
        if (!target.postgres() || !"update".equals(mode)) {
            writer.put("writeMode", mode);
            return;
        }
        List<String> keys = columns.stream().filter(Column::primaryKey).map(Column::name).toList();
        require(!keys.isEmpty() && writes.containsAll(keys), "PostgreSQL 更新模式必须映射所有主键字段");
        require(writes.size() > keys.size(), "更新模式需要映射至少一个非主键字段");
        writer.put("writeMode", "upsert");
        writer.put("uniqueIndexColumn", keys.stream().map(key -> MetadataService.quote(target, key)).toList());
    }

    static void checkRequiredColumns(List<String> writes, List<Column> columns) {
        Set<String> written = new HashSet<>(writes);
        require(written.size() == writes.size(), "一个目标字段只能映射一次");
        for (Column column : columns) {
            require(column.nullable() || column.hasDefault() || written.contains(column.name()),
                    "目标必填字段 " + column.name() + " 未映射");
        }
    }

    private static void checkColumns(List<String> selected, List<Column> actual) {
        Set<String> names = actual.stream().map(Column::name).collect(Collectors.toSet());
        for (String name : selected) {
            require(names.contains(name), "表中不存在字段 " + name);
        }
    }

    static boolean sameEndpoint(Source source, Source target) {
        if (source.postgres() != target.postgres()) {
            return false;
        }
        if (source.postgres() && (!source.getSchemaName().equals(target.getSchemaName())
                || !source.getDatabaseName().equals(target.getDatabaseName()))) {
            return false;
        }
        String from = source.getHost().equalsIgnoreCase("localhost") ? "127.0.0.1" : source.getHost();
        String to = target.getHost().equalsIgnoreCase("localhost") ? "127.0.0.1" : target.getHost();
        return from.equalsIgnoreCase(to) && source.getPort().equals(target.getPort())
                && source.getDatabaseName().equalsIgnoreCase(target.getDatabaseName());
    }

    static boolean sameTable(Source source, String left, String right) {
        return source.postgres() ? left.equals(right) : left.equalsIgnoreCase(right);
    }

    static String window(String filter, String name, String lower, String upper) {
        return bounds(filter, quote(name), lower, upper);
    }

    private static String bounds(String filter, String quoted, String lower, String upper) {
        return (filter.isEmpty() ? "" : filter + " AND ") + quoted + " > " + lower
                + " AND " + quoted + " <= " + upper;
    }

    private Map<String, Object> credentials(Source source, boolean masked) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("username", source.getUsername());
        String password = secrets.open(source.getSecret());
        require(!password.isBlank(), "DataX 要求同步账号密码非空，请编辑数据源 " + source.getName());
        parameters.put("password", masked ? "******" : password);
        parameters.put("driverVersion", source.postgres() ? "42.7.15" : "8.0.33");
        return parameters;
    }

    private Map<String, Object> parameters(Source source, String table, List<String> names,
                                           boolean reader, boolean masked) {
        String url = MetadataService.url(source);
        Map<String, Object> parameters = credentials(source, masked);
        parameters.put("column", names.stream().map(name -> MetadataService.quote(source, name)).toList());
        parameters.put("connection", List.of(Map.of("jdbcUrl", reader ? List.of(url) : url,
                "table", List.of(MetadataService.quote(source, table)))));
        return parameters;
    }
}
