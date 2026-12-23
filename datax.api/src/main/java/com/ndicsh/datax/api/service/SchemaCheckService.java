package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 基线只保留列定义，不保存样本、连接口令和 SQL。每次检查均从当前任务重新解析两端。 */
@Service
public class SchemaCheckService {
    private final CatalogService catalog;
    private final MetadataService metadata;
    private final ObjectMapper json;

    public SchemaCheckService(CatalogService catalog, MetadataService metadata, ObjectMapper json) {
        this.catalog = catalog;
        this.metadata = metadata;
        this.json = json;
    }

    public record Check(boolean hasBaseline, String capturedAt, List<String> changes) {
    }

    // MySQL JSON 对象可能重排键，字段顺序必须用数组保存。
    private record Snapshot(String at, Map<String, List<Field>> tables) {
    }

    private record Field(String name, Shape shape) {
    }

    private record Shape(String type, boolean nullable, boolean primaryKey, boolean hasDefault) {
        static Shape from(Column column) {
            return new Shape(column.type(), column.nullable(), column.primaryKey(), column.hasDefault());
        }
    }

    private static List<String> sourceTables(SyncTask task) {
        if (task.getSourceTables() != null && !task.getSourceTables().isEmpty()) {
            return task.getSourceTables().stream().distinct().toList();
        }
        require(!"SQL".equals(task.getMappingMode()), "SQL 任务缺少来源表清单");
        return List.of(task.getSourceTable());
    }

    private List<Field> columns(Source source, String table) {
        return fields(metadata.columns(source, table));
    }

    private static List<Field> fields(List<Column> columns) {
        return columns.stream().map(c -> new Field(c.name(), Shape.from(c))).toList();
    }

    private static Map<String, Shape> indexed(List<Field> fields) {
        Map<String, Shape> shapes = new LinkedHashMap<>();
        fields.forEach(field -> shapes.put(field.name(), field.shape()));
        return shapes;
    }

    public String capture(SyncTask task) {
        Source source = catalog.source(task.getProjectId(), task.getSourceId());
        Source target = catalog.source(task.getProjectId(), task.getTargetId());
        Map<String, List<Field>> tables = new LinkedHashMap<>();
        for (String table : sourceTables(task)) {
            tables.put("来源 " + table, columns(source, table));
        }
        tables.put("目标 " + task.getTargetTable(), columns(target, task.getTargetTable()));
        try {
            String at = LocalDateTime.now(SchedulingSql.ZONE).truncatedTo(ChronoUnit.SECONDS).toString();
            return json.writeValueAsString(new Snapshot(at, tables));
        } catch (JacksonException ex) {
            throw new BusinessException("表结构基线保存失败", ex);
        }
    }

    public List<String> changes(SyncTask task) {
        return check(task).changes();
    }

    private Snapshot baseline(SyncTask task) {
        if (task.getSchemaJson() == null || task.getSchemaJson().isBlank()) {
            return null;
        }
        try {
            Snapshot baseline = json.readValue(task.getSchemaJson(), Snapshot.class);
            require(baseline != null && baseline.tables() != null, "结构基线无效，请重新保存同步任务");
            return baseline;
        } catch (JacksonException ex) {
            throw new BusinessException("结构基线无法读取，请重新保存同步任务", ex);
        }
    }

    public Check check(SyncTask task) {
        Snapshot baseline = baseline(task);
        if (baseline == null) {
            return new Check(false, "", List.of("尚未建立结构基线，请先记录当前来源表与目标表结构。"));
        }
        Map<String, List<Field>> previous = new LinkedHashMap<>(baseline.tables());
        List<String> changes = new ArrayList<>();
        for (String table : sourceTables(task)) {
            compare(task.getProjectId(), task.getSourceId(), table, "来源 " + table, previous, changes);
        }
        compare(task.getProjectId(), task.getTargetId(), task.getTargetTable(), "目标 " + task.getTargetTable(),
                previous, changes);
        previous.keySet().forEach(key -> changes.add(key + " 已不在当前任务中"));
        return new Check(true, baseline.at(), changes);
    }

    private void compare(long projectId, long sourceId, String table, String key,
                         Map<String, List<Field>> previous, List<String> changes) {
        List<Field> fields = previous.remove(key);
        if (fields == null) {
            changes.add(key + " 未记录在基线中");
            return;
        }
        Map<String, Shape> before = indexed(fields);
        Map<String, Shape> now;
        try {
            now = indexed(columns(catalog.source(projectId, sourceId), table));
        } catch (BusinessException ex) {
            changes.add(key + " 无法检查，" + ex.getMessage());
            return;
        }
        compareFields(key, before, now, changes);
    }

    private static void compareFields(String key, Map<String, Shape> before, Map<String, Shape> now,
                                      List<String> changes) {
        before.forEach((name, old) -> {
            Shape current = now.get(name);
            if (current == null) {
                changes.add(key + " 缺少字段 " + name + "（原类型 " + old.type() + "）");
            } else if (!current.equals(old)) {
                changes.add(key + "." + name + " " + describe(old, current));
            }
        });
        now.forEach((name, column) -> {
            if (!before.containsKey(name)) {
                changes.add(key + " 新增字段 " + name + "（" + column.type() + "）");
            }
        });
        if (!before.keySet().stream().filter(now::containsKey).toList()
                .equals(now.keySet().stream().filter(before::containsKey).toList())) {
            changes.add(key + " 原有字段顺序发生变化");
        }
    }

    /** 每次构建执行计划只持有一份基线，复用本次映射校验的元数据，不另查业务库。 */
    Watch watch(SyncTask task) {
        return new Watch(baseline(task), "update".equals(task.getWriteMode()));
    }

    record Table(Source database, List<Column> columns) {
    }

    static final class Watch {
        private final Snapshot baseline;
        private final boolean update;
        private final List<String> changes = new ArrayList<>();
        private final Map<String, Table> sources = new LinkedHashMap<>();
        private Table target;

        private Watch(Snapshot baseline, boolean update) {
            this.baseline = baseline;
            this.update = update;
        }

        List<String> changes() {
            return List.copyOf(changes);
        }

        Table source(String table) {
            return sources.get(table);
        }

        Table target() {
            return target;
        }

        void inspect(boolean source, Source db, String table, List<Column> columns) {
            // 即使尚无历史基线，预检也能使用本次读取的实际列定义校验质量规则。
            if (source) {
                sources.put(table, new Table(db, columns));
            } else {
                target = new Table(db, columns);
            }
            if (baseline == null) {
                return;
            }
            String key = (source ? "来源 " : "目标 ") + table;
            List<Field> previous = baseline.tables().get(key);
            if (previous == null) {
                changes.add(key + " 未记录在基线中");
                return;
            }
            Map<String, Shape> before = indexed(previous);
            Map<String, Shape> now = indexed(fields(columns));
            compareFields(key, before, now, changes);
            // 字段存在性、可写性仍由原有映射校验判断。另防止静默丢失有效行过滤或改变更新键。
            if (source && before.keySet().stream().anyMatch("valid"::equalsIgnoreCase)) {
                require(MetadataService.validColumn(columns).isPresent(), key + " 缺少 valid，无法过滤无效记录");
            }
            if (!source && update) {
                Set<String> oldKeys = primaryKeys(before);
                require(oldKeys.isEmpty() || oldKeys.equals(primaryKeys(now)), key + " 主键已变更，请核对更新条件");
            }
        }

        private static Set<String> primaryKeys(Map<String, Shape> columns) {
            return columns.entrySet().stream().filter(e -> e.getValue().primaryKey())
                    .map(Map.Entry::getKey).collect(Collectors.toSet());
        }
    }

    private static String describe(Shape old, Shape current) {
        List<String> details = new ArrayList<>();
        if (!old.type().equals(current.type())) {
            details.add("类型 " + old.type() + " → " + current.type());
        }
        if (old.nullable() != current.nullable()) {
            details.add(current.nullable() ? "改为可空" : "改为非空");
        }
        if (old.primaryKey() != current.primaryKey()) {
            details.add(current.primaryKey() ? "加入主键" : "移出主键");
        }
        if (old.hasDefault() != current.hasDefault()) {
            details.add(current.hasDefault() ? "新增默认值或自动生成" : "取消默认值或自动生成");
        }
        return String.join("，", details);
    }
}
