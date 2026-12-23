package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.Inputs.SqlInput;
import com.ndicsh.datax.api.dto.PhysicalTable;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 预检、保存和派发共用同一套映射规则。DataX 按结果列位置写入，不按目标表的物理顺序写入。 */
@Service
public class SqlMappingService {
    private static final int MAX_REASON_LENGTH = 400;
    private final CatalogService catalog;
    private final MetadataService metadata;

    public SqlMappingService(CatalogService catalog, MetadataService metadata) {
        this.catalog = catalog;
        this.metadata = metadata;
    }

    public record Inspection(List<String> sourceTables, List<Column> columns, List<Mapping> mappings,
                             List<SqlIssue> issues) {
        /** 保留旧客户端依赖的提示文本列表。 */
        @JsonProperty("warnings")
        public List<String> warnings() {
            return issues.stream().map(SqlIssue::message).toList();
        }

        /** 预检会重排结果列。保留重复或过期的手工配置，避免保存时丢掉阻止派发的证据。 */
        List<Mapping> forStorage(List<Mapping> submitted) {
            if (submitted == null || submitted.isEmpty()) {
                return mappings;
            }
            Set<String> available = mappings.stream().map(Mapping::source)
                    .collect(Collectors.toCollection(HashSet::new));
            for (Mapping pair : submitted) {
                if (!available.remove(pair.source())) {
                    return List.copyOf(submitted);
                }
            }
            return mappings;
        }
    }

    record Analysis(String preparedSql, Inspection inspection, List<Column> targets, List<String> blockers) {
        void requireRunnable() {
            if (!blockers.isEmpty()) {
                String reason = blockers.get(0);
                throw new BusinessException("SQL 映射尚未完成，请编辑任务："
                        + reason.substring(0, Math.min(reason.length(), MAX_REASON_LENGTH)));
            }
        }
    }

    private record Prepared(List<String> tables, String sql) {
    }

    public MetadataService.SqlPreview preview(long projectId, long sourceId, String querySql, LocalDate businessDate) {
        Source source = catalog.source(projectId, sourceId);
        Prepared prepared = prepare(source, querySql, businessDate, null);
        return metadata.sqlPreview(source, prepared.sql());
    }

    public Inspection inspect(SqlInput input) {
        Source source = catalog.source(input.projectId(), input.sourceId());
        Source target = catalog.source(input.projectId(), input.targetId());
        return analyze(source, target, prepare(source, input.querySql(), null, null),
                input.targetTable(), input.writeMode(), input.mappings(), null).inspection();
    }

    Analysis analyze(Source source, Source target, SyncTask task, SchemaCheckService.Watch watch) {
        return analyze(source, target, prepare(source, task.getQuerySql(), task.getBusinessDate(), watch),
                task.getTargetTable(), task.getWriteMode(), task.getMappings(), watch);
    }

    /** 试运行、映射预检和派发共享日期参数替换、表权限检查和逻辑删除过滤。 */
    private Prepared prepare(Source source, String original, LocalDate businessDate, SchemaCheckService.Watch watch) {
        String sql = SchedulingSql.expand(original, businessDate);
        List<String> tables = SqlSelect.tables(sql, source.postgres());
        Map<String, Column> flags = new LinkedHashMap<>();
        Set<String> available = source.postgres() ? new HashSet<>() : new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        available.addAll(metadata.tables(source));
        for (String name : tables) {
            require(available.contains(name), "来源表不可用或没有查询权限：" + name);
            List<Column> fields = metadata.columns(source, name);
            if (watch != null) {
                watch.inspect(true, source, name, fields);
            }
            MetadataService.validColumn(fields).ifPresent(column -> flags.put(name, column));
        }
        return new Prepared(tables, SqlSelect.prepare(sql, source.postgres(), flags));
    }

    private Analysis analyze(Source source, Source target, Prepared prepared, String targetTable,
                             String mode, List<Mapping> mappings, SchemaCheckService.Watch watch) {
        var destination = PhysicalTable.of(target, targetTable);
        require(prepared.tables().stream().noneMatch(table -> destination.equals(PhysicalTable.of(source, table))),
                "结果表不能同时作为来源表");
        List<Column> targets = metadata.columns(target, targetTable);
        if (watch != null) {
            watch.inspect(false, target, targetTable, targets);
        }
        List<Column> columns = metadata.resultColumns(source, prepared.sql());
        return match(prepared.sql(), prepared.tables(), columns, targets, mode, mappings);
    }

    static Analysis match(String prepared, List<String> tables, List<Column> columns, List<Column> targets,
                          String mode, List<Mapping> mappings) {
        Map<String, Column> byName = targets.stream().collect(Collectors.toMap(Column::name, Function.identity()));
        Map<String, String> choice = new LinkedHashMap<>();
        Set<String> problems = new LinkedHashSet<>();
        Set<String> risks = new LinkedHashSet<>();
        if (mappings != null) {
            for (Mapping pair : mappings) {
                if (choice.putIfAbsent(pair.source(), pair.target()) != null) {
                    problems.add("查询字段重复：" + pair.source() + "，请用 AS 区分");
                }
            }
        }
        boolean auto = choice.isEmpty();
        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> written = new HashSet<>();
        List<Mapping> ordered = new ArrayList<>(columns.size());
        for (Column field : columns) {
            String name = field.name();
            if (!seen.add(name)) {
                problems.add("查询字段重复：" + name + "，请用 AS 区分");
            }
            String dest = choice.remove(name);
            if (dest == null) {
                dest = auto ? findTarget(name, targets) : "";
            }
            Column target = byName.get(dest);
            if (dest.isBlank()) {
                problems.add("查询字段 " + name + " 未匹配目标字段");
            } else if (target == null || !MetadataService.isIdentifier(dest)) {
                problems.add("查询字段 " + name + " 对应的目标字段 " + dest + " 不存在或不可写");
            } else if (!written.add(dest)) {
                problems.add("目标字段 " + dest + " 被重复映射");
            } else {
                String risk = MappingCompatibility.risk(field, target);
                if (!risk.isEmpty()) {
                    risks.add(risk);
                }
            }
            ordered.add(new Mapping(name, dest));
        }
        if (!choice.isEmpty()) {
            problems.add("映射中的查询字段不存在：" + String.join("、", choice.keySet()));
        }
        boolean update = "update".equals(mode);
        List<String> optional = new ArrayList<>();
        for (Column target : targets) {
            if (!written.contains(target.name())) {
                if ((target.primaryKey() && update) || (!target.nullable() && !target.hasDefault())) {
                    problems.add("目标必填字段 " + target.name() + " 未映射");
                } else {
                    optional.add(target.name());
                }
            }
        }
        if (update && targets.stream().noneMatch(Column::primaryKey)) {
            problems.add("主键更新模式需要目标表有主键");
        }
        if (update && targets.stream().noneMatch(c -> !c.primaryKey() && written.contains(c.name()))) {
            problems.add("主键更新模式需要至少一个非主键字段");
        }
        List<SqlIssue> issues = new ArrayList<>();
        problems.forEach(message -> issues.add(new SqlIssue(SqlIssue.Level.BLOCKING, message)));
        risks.forEach(message -> issues.add(new SqlIssue(SqlIssue.Level.RISK, message)));
        if (!optional.isEmpty()) {
            issues.add(new SqlIssue(SqlIssue.Level.INFO,
                    "未映射的可选目标字段将使用默认值或空值：" + String.join("、", optional)));
        }
        Inspection inspection = new Inspection(tables, columns, ordered, List.copyOf(issues));
        return new Analysis(prepared, inspection, targets, List.copyOf(problems));
    }

    private static String findTarget(String name, List<Column> targets) {
        List<String> matches = targets.stream().map(Column::name).filter(name::equalsIgnoreCase).toList();
        if (matches.contains(name)) {
            return name;
        }
        return matches.size() == 1 ? matches.get(0) : "";
    }

}
