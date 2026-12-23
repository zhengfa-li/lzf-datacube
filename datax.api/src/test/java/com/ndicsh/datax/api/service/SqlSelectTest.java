package com.ndicsh.datax.api.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlSelectTest {
    @ParameterizedTest
    @CsvFileSource(resources = "/sql-select.csv", delimiter = '|', quoteCharacter = '^')
    void matchesWorkerContract(boolean postgres, int columns, String sql, String prepared) {
        if (columns == 0) {
            assertThatThrownBy(() -> SqlSelect.tables(sql, postgres)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> SqlSelect.prepare(sql, postgres, Map.of())).isInstanceOf(BusinessException.class);
            return;
        }
        var flags = new HashMap<String, MetadataService.Column>();
        var valid = new MetadataService.Column("valid", postgres ? "boolean" : "integer", false, false, "");
        SqlSelect.tables(sql, postgres).forEach(table -> flags.put(table, valid));
        assertThat(SqlSelect.prepare(sql, postgres, flags)).isEqualTo(prepared);
    }

    @Test
    void listsPhysicalTablesOnceAndFiltersEachJoinInput() {
        String sql = "select a.id, b.name, c.id as parent_id from `orders` a "
                + "left join users b on b.id = a.user_id left join orders c on c.id = a.parent_id "
                + "where a.amount > 0 or a.amount is null;";
        assertThat(SqlSelect.tables(sql)).containsExactly("orders", "users");
        assertThat(SqlSelect.prepare(sql, Set.of("orders", "users"))).isEqualTo(
                "SELECT a.id, b.name, c.id AS parent_id FROM (SELECT * FROM `orders` WHERE `valid` = 1) AS a "
                        + "LEFT JOIN (SELECT * FROM `users` WHERE `valid` = 1) AS b ON b.id = a.user_id "
                        + "LEFT JOIN (SELECT * FROM `orders` WHERE `valid` = 1) AS c ON c.id = a.parent_id "
                        + "WHERE a.amount > 0 OR a.amount IS NULL");
    }

    @Test
    void allowsQuotedChineseQualifiersOnFilteredJoinInputs() {
        String sql = "SELECT `订单`.*, CAST(`客户`.id AS SIGNED) AS `编号` FROM orders AS `订单` "
                + "LEFT JOIN users AS `客户` ON `客户`.id = `订单`.user_id";
        assertThat(SqlSelect.tables(sql)).containsExactly("orders", "users");
        assertThat(SqlSelect.prepare(sql, Set.of("orders", "users"))).contains(
                "`订单`.*", "AS `订单`", "AS `客户`", "ON `客户`.id = `订单`.user_id");
    }

    @Test
    void preservesWildcardAndImplicitTableReference() {
        String sql = "select *, count(*) as n from t group by t.id having count(*)>1 order by n desc limit 10";
        assertThat(SqlSelect.prepare(sql, Set.of("t"))).isEqualTo(
                "SELECT *, count(*) AS n FROM (SELECT * FROM `t` WHERE `valid` = 1) AS t "
                        + "GROUP BY t.id HAVING count(*) > 1 ORDER BY n DESC LIMIT 10");
    }

    @Test
    void keepsUnmarkedTablesAndStringLiteralsIntact() {
        String sql = "select a.*, sum(case when b.kind in ('A','B') then b.amount else 0 end) total "
                + "from a inner join b on a.id=b.a_id where a.name='a@b;test' group by a.id";
        assertThat(SqlSelect.prepare(sql, Set.of("b"))).contains("a.*", "a.name = 'a@b;test'",
                "FROM a INNER JOIN (SELECT * FROM `b` WHERE `valid` = 1) AS b ON a.id = b.a_id");
    }

    @Test
    void preservesNestedFiltersAndOrderedMysqlAggregates() {
        String sql = "SELECT GROUP_CONCAT(DISTINCT TRIM(name) ORDER BY id SEPARATOR ':') AS labels, "
                + "CAST(SUM(amount) AS DECIMAL(12,2)) AS amount FROM orders "
                + "WHERE (active = TRUE OR id IN (1, 2)) AND kind IN ('A')";
        assertThat(SqlSelect.prepare(sql, Set.of("orders")))
                .contains("GROUP_CONCAT(DISTINCT", "ORDER BY id SEPARATOR ':'", "CAST(SUM(amount) AS DECIMAL")
                .contains("FROM (SELECT * FROM `orders` WHERE `valid` = 1) AS orders")
                .containsIgnoringCase("WHERE (active = TRUE OR id IN (1, 2)) AND kind IN ('A')");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "SELECT * FROM (SELECT * FROM `orders` WHERE `valid` = 1) AS o")
    void rejectsMissingInputAndUserSuppliedDerivedTables(String sql) {
        assertThatThrownBy(() -> SqlSelect.tables(sql)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> SqlSelect.prepare(sql, Set.of())).isInstanceOf(BusinessException.class);
    }
}
