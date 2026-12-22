package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.regex.Pattern;

import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.text;
import static com.ndicsh.datax.api.service.MetadataService.quote;

/** 质量规则只接受固定指标、元数据字段与数值。阈值比较在 Java 侧完成，绝不拼入 SQL。 */
final class QualityCheck {
    private static final Set<String> COMPARISONS = Set.of("EQ", "GE", "LE", "GT", "LT");
    private static final Set<String> METRICS = Set.of("ROW_COUNT", "NULL_COUNT", "DUPLICATE_COUNT", "SUM");
    private static final Pattern COUNT = Pattern.compile("[0-9]{1,38}");
    private static final Pattern AMOUNT = Pattern.compile("-?[0-9]{1,38}(?:\\.[0-9]{1,18})?");
    private static final Pattern NUMERIC = Pattern.compile(
            "(tinyint|smallint|mediumint|integer|int[248]?|bigint|decimal|numeric|float[48]?|double(?: precision)?|real)"
                    + "(?:\\(\\d+(?:,\\s*-?\\d+)?\\))?(?: unsigned)?(?: zerofill)?", Pattern.CASE_INSENSITIVE);

    private QualityCheck() {
    }

    static boolean reconciles(String comparison) {
        return "DA".equals(comparison) || "DP".equals(comparison);
    }

    static void validate(QualityRule rule) {
        require(rule.getMetric() != null && METRICS.contains(rule.getMetric()), "不支持该质量指标");
        require(rule.getEnabled() != null, "请选择是否启用");
        if (Boolean.TRUE.equals(rule.getWindowed())) {
            require(reconciles(rule.getComparison()), "增量窗口仅支持源端与目标端对账");
            require(!daily(rule) && text(rule.getSourceDateColumn()).isEmpty(), "增量窗口不能同时指定业务日期字段");
        }
        require(!daily(rule) || MetadataService.isIdentifier(rule.getDateColumn()), "请选择有效的日期字段");
        boolean rows = "ROW_COUNT".equals(rule.getMetric());
        require(rows ? "".equals(rule.getColumnName()) : MetadataService.isIdentifier(rule.getColumnName()),
                rows ? "行数规则不需要指定字段" : "请选择有效的目标字段");
        boolean sum = "SUM".equals(rule.getMetric());
        if (reconciles(rule.getComparison())) {
            require(rows || sum, "仅支持行数与数值合计对账");
            require(MetadataService.isIdentifier(rule.getSourceTable()), "请选择有效的对账来源表");
            require(text(rule.getSourceColumn()).isEmpty() || MetadataService.isIdentifier(rule.getSourceColumn()),
                    "请选择有效的对账来源字段");
            require(daily(rule) ? MetadataService.isIdentifier(rule.getSourceDateColumn())
                    : text(rule.getSourceDateColumn()).isEmpty(), "来源和目标须同时按业务日检测或同时检测全表");
            boolean integer = rows && text(rule.getSourceColumn()).isEmpty() && "DA".equals(rule.getComparison());
            String threshold = rule.getThreshold();
            require(threshold != null && !threshold.startsWith("-")
                    && (integer ? COUNT : AMOUNT).matcher(threshold).matches(),
                    integer ? "行数差值必须是非负整数" : "差异阈值必须为非负数，最多 38 位整数、18 位小数");
            return;
        }
        require(rule.getComparison() != null && COMPARISONS.contains(rule.getComparison()), "不支持该比较方式");
        require(text(rule.getSourceTable()).isEmpty() && text(rule.getSourceColumn()).isEmpty()
                && text(rule.getSourceDateColumn()).isEmpty(), "普通质量规则不需要指定来源");
        require(rule.getThreshold() != null && (sum ? AMOUNT : COUNT).matcher(rule.getThreshold()).matches(),
                sum ? "金额阈值最多 38 位整数、18 位小数" : "计数阈值必须是 1 至 38 位非负整数");
    }

    /** 来源仅生成聚合列，比较时统一使用对账规则中的阈值。 */
    static QualityRule sourceMetric(QualityRule rule) {
        QualityRule source = new QualityRule();
        source.setColumnName(text(rule.getSourceColumn()));
        source.setMetric(source.getColumnName().isEmpty() ? "ROW_COUNT" : "SUM");
        source.setDateColumn(text(rule.getSourceDateColumn()));
        source.setComparison("EQ");
        source.setThreshold("0");
        source.setEnabled(true);
        return source;
    }

    private static boolean daily(QualityRule rule) {
        return rule.getDateColumn() != null && !rule.getDateColumn().isEmpty();
    }

    /** 保存和预检共用。只读元数据，按规则涉及的实际来源表核对日期、字段和位点映射。 */
    static void validateScope(SyncTask task, QualityRule rule, SchemaCheckService.Table target,
                              Function<String, SchemaCheckService.Table> sourceTable) {
        validateColumns(rule, target.database(), target.columns());
        if (!reconciles(rule.getComparison())) {
            return;
        }
        var source = sourceTable.apply(rule.getSourceTable());
        require(source != null, "对账来源表不在该任务的来源表中，请检查任务映射");
        try {
            validateColumns(sourceMetric(rule), source.database(), source.columns());
        } catch (BusinessException ex) {
            throw new BusinessException("来源表 " + rule.getSourceTable() + "，" + ex.getMessage(), ex);
        }
        if (Boolean.TRUE.equals(rule.getWindowed())) {
            QualityWindow.mapping(task, rule).validateColumns(target.columns(), source.columns());
        }
    }

    static void validateColumns(QualityRule rule, Source source, List<Column> columns) {
        validate(rule);
        if (daily(rule)) {
            Column date = columns.stream().filter(c -> c.name().equals(rule.getDateColumn())).findFirst()
                    .orElseThrow(() -> new BusinessException("日期字段不存在，请检查规则与表结构"));
            require(TimeWindow.SUPPORTED.matcher(date.type()).matches(),
                    "业务日期字段仅支持 DATE、DATETIME 或无时区 TIMESTAMP");
        }
        if ("ROW_COUNT".equals(rule.getMetric())) {
            return;
        }
        Column column = columns.stream().filter(c -> c.name().equals(rule.getColumnName())).findFirst()
                .orElseThrow(() -> new BusinessException("检测字段不存在，请检查规则与表结构"));
        if ("DUPLICATE_COUNT".equals(rule.getMetric())) {
            require(!source.postgres() || !"json".equalsIgnoreCase(column.type()), "PostgreSQL 的 json 字段不支持去重");
        } else if ("SUM".equals(rule.getMetric())) {
            require(NUMERIC.matcher(column.type()).matches(), "合计只支持数值字段");
        }
    }

    private static String dateRange(Source source, String field, LocalDate businessDate) {
        require(businessDate != null && businessDate.getYear() >= 1000 && businessDate.getYear() < 9999,
                "按日检测缺少有效业务日期");
        String name = quote(source, field);
        return name + " >= '" + businessDate + "' AND " + name + " < '" + businessDate.plusDays(1) + "'";
    }

    private static String aggregate(QualityRule rule, Source source, String filter) {
        String name = "ROW_COUNT".equals(rule.getMetric()) ? "1" : quote(source, rule.getColumnName());
        String field = filter.isEmpty() ? name : "CASE WHEN " + filter + " THEN " + name + " END";
        return switch (rule.getMetric()) {
            case "ROW_COUNT" -> filter.isEmpty() ? "COUNT(*)" : "COUNT(" + field + ")";
            case "NULL_COUNT" -> filter.isEmpty() ? "COUNT(*) - COUNT(" + field + ")"
                    : "COUNT(CASE WHEN " + filter + " AND " + name + " IS NULL THEN 1 END)";
            // COUNT 与 COUNT(DISTINCT) 同时忽略空值，每组只将第一条之后的行计入重复数。
            case "DUPLICATE_COUNT" -> "COUNT(" + field + ") - COUNT(DISTINCT " + field + ")";
            case "SUM" -> "COALESCE(SUM(" + field + "), 0)";
            default -> throw new BusinessException("不支持该质量指标");
        };
    }

    record Projection(QualityRule rule, String filter) {
    }

    static Projection projection(Source db, List<Column> columns, QualityRule rule, LocalDate businessDate,
                                 String windowFilter) {
        validateColumns(rule, db, columns);
        require(!Boolean.TRUE.equals(rule.getWindowed()) || !windowFilter.isEmpty(), "缺少实例增量窗口，无法对账");
        return new Projection(rule, daily(rule) ? dateRange(db, rule.getDateColumn(), businessDate) : windowFilter);
    }

    static String select(Source source, String table, List<Column> columns, List<QualityRule> rules,
                         LocalDate businessDate) {
        return select(source, table, columns, rules.stream()
                .map(rule -> projection(source, columns, rule, businessDate, "")).toList());
    }

    /** 同一范围使用 WHERE；混合范围使用条件聚合，避免按规则逐次扫描。 */
    static String select(Source source, String table, List<Column> columns, List<Projection> projections) {
        String relation = quote(source, table);
        require(MetadataService.visible(source, table), "管理表不能作为检测目标");
        require(!projections.isEmpty(), "没有可执行的质量规则");
        String first = projections.get(0).filter();
        boolean shared = !first.isEmpty() && projections.stream().allMatch(p -> first.equals(p.filter()));
        String where = shared ? " WHERE " + first : "";
        StringJoiner fields = new StringJoiner(", ");
        for (int i = 0; i < projections.size(); i++) {
            Projection item = projections.get(i);
            fields.add(aggregate(item.rule(), source, shared ? "" : item.filter()) + " AS quality_" + i);
        }
        Map<String, Column> flags = MetadataService.validColumn(columns)
                .map(column -> Map.of(table, column)).orElseGet(Map::of);
        return SqlSelect.prepare("SELECT " + fields + " FROM " + relation + where, source.postgres(), flags);
    }

    static boolean matches(String comparison, BigDecimal actual, BigDecimal threshold) {
        int order = actual.compareTo(threshold);
        return switch (comparison) {
            case "EQ" -> order == 0;
            case "GE" -> order >= 0;
            case "LE" -> order <= 0;
            case "GT" -> order > 0;
            case "LT" -> order < 0;
            default -> throw new BusinessException("不支持该比较方式");
        };
    }

    static QualityResult snapshot(SyncTask task, QualityRule rule, Long runId, LocalDate businessDate) {
        QualityResult item = new QualityResult();
        item.setProjectId(task.getProjectId());
        item.setTaskId(task.getId());
        item.setTargetId(task.getTargetId());
        item.setTargetTable(task.getTargetTable());
        item.setSourceId(reconciles(rule.getComparison()) ? task.getSourceId() : null);
        item.setSourceTable(text(rule.getSourceTable()));
        item.setSourceColumn(text(rule.getSourceColumn()));
        item.setSourceDateColumn(text(rule.getSourceDateColumn()));
        item.setWindowed(Boolean.TRUE.equals(rule.getWindowed()));
        if (item.getWindowed()) {
            item.setSourceWindowColumn(task.getWatermarkColumn());
            item.setWindowColumn(QualityWindow.targetColumn(task));
        }
        item.setRunId(runId);
        item.setRuleId(rule.getId());
        item.setMetric(rule.getMetric());
        item.setColumnName(rule.getColumnName());
        item.setDateColumn(daily(rule) ? rule.getDateColumn() : "");
        item.setBusinessDate(daily(rule) ? businessDate : null);
        item.setStrongRule(Boolean.TRUE.equals(rule.getStrongRule()));
        item.setComparison(rule.getComparison());
        item.setThreshold(rule.getThreshold());
        return item;
    }

    static void apply(QualityResult item, String value) {
        try {
            if (value == null) {
                error(item, "未取得检测值");
                return;
            }
            BigDecimal actual = new BigDecimal(value);
            BigDecimal threshold = new BigDecimal(item.getThreshold());
            item.setActualValue(value);
            if (reconciles(item.getComparison())) {
                if (item.getSourceValue() == null) {
                    error(item, "未取得来源对账值");
                    return;
                }
                BigDecimal source = new BigDecimal(item.getSourceValue());
                BigDecimal delta = source.subtract(actual).abs();
                // 交叉相乘，不舍入。来源为 0 时只有目标同为 0 才满足比例阈值。
                boolean percent = "DP".equals(item.getComparison());
                boolean passed = percent ? delta.movePointRight(2).compareTo(source.abs().multiply(threshold)) <= 0
                        : delta.compareTo(threshold) <= 0;
                String detail = "绝对差值 " + delta.stripTrailingZeros().toPlainString();
                if (percent && source.signum() == 0) {
                    detail += "，来源为 0 时目标须为 0";
                }
                item.setStatus(passed ? "PASSED" : "FAILED");
                item.setMessage(detail.substring(0, Math.min(500, detail.length())));
                return;
            }
            boolean passed = matches(item.getComparison(), actual, threshold);
            item.setStatus(passed ? "PASSED" : "FAILED");
            item.setMessage(passed ? "符合阈值" : "实际值未满足条件");
        } catch (NumberFormatException ex) {
            error(item, "检测值超出支持范围或不是有效数字");
        }
    }

    static void error(QualityResult item, String message) {
        item.setStatus("ERROR");
        item.setMessage(message.substring(0, Math.min(message.length(), 500)));
    }
}
