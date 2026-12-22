package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QualityCheckTest {
    private final Source source = new Source();
    private final Column amount = new Column("Amount", "numeric(18,2)", true, false, "");
    private final Column email = new Column("email", "varchar(80)", true, false, "");

    static QualityRule rule(long id, String metric, String name, String comparison, String threshold) {
        QualityRule rule = new QualityRule();
        rule.setId(id);
        rule.setTaskId(8L);
        rule.setProjectId(4L);
        rule.setColumnName(name);
        rule.setMetric(metric);
        rule.setComparison(comparison);
        rule.setThreshold(threshold);
        rule.setEnabled(true);
        return rule;
    }

    @Test
    void windowsOnlyApplyToReconciliationAndRequireExplicitWindowContext() {
        QualityRule rows = rule(1, "ROW_COUNT", "", "GE", "0");
        rows.setWindowed(true);
        assertThatThrownBy(() -> QualityCheck.validate(rows)).hasMessageContaining("仅支持源端与目标端对账");
        rows.setComparison("DP");
        rows.setSourceTable("input");
        rows.setDateColumn("dt");
        assertThatThrownBy(() -> QualityCheck.validate(rows)).hasMessageContaining("不能同时指定");
        rows.setDateColumn("");
        assertThatThrownBy(() -> QualityCheck.select(source, "orders", List.of(), List.of(rows), null))
                .hasMessageContaining("缺少实例增量窗口");
    }

    @Test
    void mysqlChecksOneSnapshotOfAllValidRows() {
        source.setDbType("MYSQL");
        List<QualityRule> rules = List.of(
                rule(1, "ROW_COUNT", "", "GE", "1000"),
                rule(2, "NULL_COUNT", "email", "EQ", "0"),
                rule(3, "DUPLICATE_COUNT", "email", "LE", "1"),
                rule(4, "SUM", "Amount", "GT", "200.50"));
        String sql = QualityCheck.select(source, "orders",
                List.of(new Column("VALID", "int", false, false, ""), email, amount), rules, null);
        assertThat(sql).contains("COUNT(*) AS quality_0", "COUNT(*) - COUNT(`email`) AS quality_1",
                "COUNT(`email`) - COUNT(DISTINCT `email`) AS quality_2", "COALESCE(SUM(`Amount`), 0) AS quality_3",
                "FROM (SELECT * FROM `orders` WHERE `valid` = 1) AS `orders`")
                .doesNotContain("200.50", "1000");
    }

    @Test
    void postgresPreservesCaseAndHandlesBooleanAndNumericFlags() {
        source.setDbType("POSTGRESQL");
        List<QualityRule> rules = List.of(rule(1, "SUM", "Amount", "GE", "-0.25"));
        assertThat(QualityCheck.select(source, "Orders", List.of(amount), rules, null))
                .contains("SUM(\"Amount\")", "FROM \"Orders\"").doesNotContain("WHERE");
        for (String type : List.of("boolean", "integer")) {
            Column active = new Column("Valid", type, false, false, "");
            assertThat(QualityCheck.select(source, "Orders", List.of(amount, active), rules, null))
                    .contains("FROM \"Orders\" WHERE \"Valid\" " + ("boolean".equals(type) ? "IS TRUE" : "= 1"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"date", "DATETIME(6)", "timestamp", "timestamp(3) without time zone"})
    void sameBusinessDayUsesOneHalfOpenWindowWithValidFilter(String type) {
        source.setDbType("MYSQL");
        QualityRule count = rule(1, "ROW_COUNT", "", "GE", "1");
        QualityRule sum = rule(2, "SUM", "Amount", "GE", "1");
        count.setDateColumn("ordered_at");
        sum.setDateColumn("ordered_at");
        List<Column> columns = List.of(amount, new Column("ordered_at", type, true, false, ""),
                new Column("valid", "int", false, false, ""));
        String sql = QualityCheck.select(source, "orders", columns, List.of(count, sum), LocalDate.of(2024, 2, 29));
        assertThat(sql).contains("COUNT(*)", "SUM(`Amount`)", "WHERE `valid` = 1",
                "WHERE `ordered_at` >= '2024-02-29' AND `ordered_at` < '2024-03-01'").doesNotContain("CASE");
    }

    @Test
    void mixedScopesPreserveWholeTableResultsAndIndependentDateFields() {
        source.setDbType("POSTGRESQL");
        List<QualityRule> rules = List.of(rule(1, "ROW_COUNT", "", "GE", "1"),
                rule(2, "NULL_COUNT", "email", "EQ", "0"),
                rule(3, "DUPLICATE_COUNT", "email", "EQ", "0"),
                rule(4, "SUM", "Amount", "EQ", "10.5"),
                rule(5, "ROW_COUNT", "", "GT", "0"));
        rules.subList(1, 4).forEach(rule -> rule.setDateColumn("Day"));
        rules.get(4).setDateColumn("created_at");
        List<Column> columns = List.of(amount, email, new Column("Day", "date", true, false, ""),
                new Column("created_at", "timestamp without time zone", false, false, ""),
                new Column("Valid", "boolean", false, false, ""));
        String sql = QualityCheck.select(source, "orders", columns, rules, LocalDate.of(2026, 12, 31));
        assertThat(sql).contains("COUNT(*) AS quality_0", "WHERE \"Valid\" IS TRUE",
                "CASE WHEN \"Day\" >= '2026-12-31' AND \"Day\" < '2027-01-01' AND \"email\" IS NULL THEN 1 END",
                "COUNT(DISTINCT CASE WHEN \"Day\"", "COALESCE(SUM(CASE WHEN \"Day\"",
                "COUNT(CASE WHEN \"created_at\" >= '2026-12-31' AND \"created_at\" < '2027-01-01' THEN 1 END)");
    }

    @Test
    void rejectsUnknownDatesExpressionsAndMissingBusinessDate() {
        source.setDbType("MYSQL");
        QualityRule count = rule(1, "ROW_COUNT", "", "GE", "1");
        List<Column> columns = List.of(amount, new Column("dt", "date", true, false, ""));
        for (String field : List.of("Amount", "deleted", "dt OR 1=1", "DATE(dt)")) {
            count.setDateColumn(field);
            assertThatThrownBy(() -> QualityCheck.validateColumns(count, source, columns))
                    .isInstanceOf(BusinessException.class);
        }
        count.setDateColumn("dt");
        assertThatThrownBy(() -> QualityCheck.select(source, "orders", columns, List.of(count), null))
                .isInstanceOf(BusinessException.class).hasMessageContaining("业务日期");
    }

    @ParameterizedTest
    @CsvSource({"GE,3,3.0,true", "GE,2,3,false", "LE,-1,0,true", "LT,2,2,false", "GT,4,3,true",
            "EQ,9007199254740993.050,9007199254740993.05,true", "EQ,9007199254740993,9007199254740992,false"})
    void comparesWithoutLosingPrecision(String comparison, String value, String threshold, boolean expected) {
        assertThat(QualityCheck.matches(comparison, new BigDecimal(value), new BigDecimal(threshold))).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e8", "1.1", "-1", "0.0", "0 OR 1=1", "1,000", ""})
    void rejectsInvalidCountThresholds(String value) {
        assertThatThrownBy(() -> QualityCheck.validate(rule(2, "ROW_COUNT", "", "GE", value)))
                .isInstanceOf(BusinessException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"42.1; SELECT 1", "1e8", "NaN", "", "1.1234567890123456789", "1,000"})
    void rejectsInvalidAmounts(String value) {
        assertThatThrownBy(() -> QualityCheck.validate(rule(2, "SUM", "Amount", "GE", value)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void rejectsUnknownColumnsAndArbitraryExpressions() {
        for (QualityRule rule : List.of(rule(1, "SUM", "email", "EQ", "1"),
                rule(2, "SUM", "abs(Amount)", "GT", "1"),
                rule(3, "AVG", "Amount", "LE", "1"),
                rule(4, "SUM", "missing", "EQ", "0"),
                rule(5, "ROW_COUNT", "email", "EQ", "1"),
                rule(6, "SUM", "Amount", "!=", "0"))) {
            assertThatThrownBy(() -> QualityCheck.validateColumns(rule, source, List.of(email, amount)))
                    .isInstanceOf(BusinessException.class);
        }
        source.setDatabaseName("datax");
        for (String table : List.of("t_source", "schema.orders", "orders WHERE 1=1")) {
            assertThatThrownBy(() -> QualityCheck.select(source, table, List.of(amount),
                    List.of(rule(1, "ROW_COUNT", "", "GE", "1")), null)).isInstanceOf(BusinessException.class);
        }
    }

    @Test
    void treatsMissingOrNonNumericAggregateAsError() {
        QualityResult item = new QualityResult();
        item.setComparison("GE");
        item.setThreshold("0");
        QualityCheck.apply(item, null);
        assertThat(item.getStatus()).isEqualTo("ERROR");
        QualityCheck.apply(item, "NaN");
        assertThat(item.getStatus()).isEqualTo("ERROR");
    }

    @ParameterizedTest
    @CsvSource({"DA,9007199254740993.05,9007199254740993.04,0.01,PASSED",
            "DA,9007199254740993.05,9007199254740993.04,0.009999999999999999,FAILED",
            "DP,-100,-95,5,PASSED", "DP,-100,-105.0001,5,FAILED", "DP,3,2,33.333333333333333333,FAILED",
            "DP,0,0,0,PASSED", "DP,0,1,100,FAILED", "DA,0,1,1,PASSED",
            "DA,,1,1,ERROR", "DA,NaN,1,1,ERROR"})
    void reconcilesWithoutRounding(String comparison, String sourceValue, String targetValue, String limit, String status) {
        QualityResult result = new QualityResult();
        result.setSourceValue(sourceValue);
        result.setComparison(comparison);
        result.setThreshold(limit);
        QualityCheck.apply(result, targetValue);
        assertThat(result.getStatus()).isEqualTo(status);
        assertThat(result.getActualValue()).isEqualTo(targetValue);
    }

    @Test
    void rejectsUnsafeOrMismatchedReconciliationSettings() {
        QualityRule check = rule(1, "ROW_COUNT", "", "DA", "0");
        for (String table : List.of("", "db.orders", "orders where 1=1")) {
            check.setSourceTable(table);
            assertThatThrownBy(() -> QualityCheck.validate(check)).isInstanceOf(BusinessException.class);
        }
        check.setSourceTable("orders");
        for (String value : List.of("0.1", "-1", "1e3", "")) {
            check.setThreshold(value);
            assertThatThrownBy(() -> QualityCheck.validate(check)).isInstanceOf(BusinessException.class);
        }
        check.setComparison("DP");
        check.setThreshold("0.1");
        QualityCheck.validate(check);
        check.setSourceColumn("sum(amount)");
        assertThatThrownBy(() -> QualityCheck.validate(check)).isInstanceOf(BusinessException.class);
        check.setSourceColumn("amount");
        check.setSourceDateColumn("placed_at");
        assertThatThrownBy(() -> QualityCheck.validate(check)).isInstanceOf(BusinessException.class);
        check.setDateColumn("dt");
        QualityCheck.validate(check);
        check.setComparison("EQ");
        assertThatThrownBy(() -> QualityCheck.validate(check)).isInstanceOf(BusinessException.class);
    }
}
