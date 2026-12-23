package com.ndicsh.datax.worker;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlSelectTest {
    @ParameterizedTest
    @CsvFileSource(resources = "/sql-select.csv", delimiter = '|', quoteCharacter = '^')
    void matchesApiContract(boolean postgres, int columns, String sql, String prepared) {
        if (columns == 0) {
            assertThatThrownBy(() -> SqlSelect.columnCount(sql, postgres)).isInstanceOf(ResponseStatusException.class);
            return;
        }
        assertThat(SqlSelect.columnCount(sql, postgres)).isEqualTo(columns);
        assertThat(SqlSelect.columnCount(prepared, postgres)).isEqualTo(columns);
    }

    @Test
    void distinguishesProjectedWildcardsFromAggregateArguments() {
        String from = " FROM (SELECT * FROM `orders` WHERE `valid` = 1) AS o";
        assertThat(SqlSelect.columnCount("SELECT o.*, COUNT(*) AS n" + from, false)).isEqualTo(-1);
        String query = "SELECT COUNT(*), GROUP_CONCAT(DISTINCT TRIM(name) ORDER BY id SEPARATOR ':')"
                + from + " WHERE (active = TRUE OR id IN (1, 2)) AND kind IN ('A')";
        assertThat(SqlSelect.columnCount(query, false)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM (SELECT * FROM `orders` WHERE `valid` = 0) AS o",
            "SELECT * FROM (SELECT * FROM `orders` WHERE `valid` = 1 OR id = 1) AS o",
            "SELECT * FROM (SELECT * FROM `orders` WHERE `valid` = 1)"
    })
    void rejectsModifiedDerivedTables(String sql) {
        assertThatThrownBy(() -> SqlSelect.columnCount(sql, false)).isInstanceOf(ResponseStatusException.class);
    }
}
