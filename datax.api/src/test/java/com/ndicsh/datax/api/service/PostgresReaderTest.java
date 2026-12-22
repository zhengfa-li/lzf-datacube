package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PostgresReaderTest {
    private final Column active = new Column("Valid", "boolean", false, false, "");
    private final Column enabled = new Column("valid", "integer", false, false, "");

    private Source source(String schema) {
        Source source = new Source();
        source.setDbType("POSTGRESQL");
        source.setDatabaseName("demo");
        source.setSchemaName(schema);
        source.setHost("localhost");
        source.setPort(5432);
        return source;
    }

    @Test
    void preservesQuotedIdentifiersAndFoldsUnquotedTableNames() {
        String sql = "select o.\"Id\" as \"编号\", u.name from \"Orders\" o "
                + "left join USERS u on o.user_id=u.id where o.amount>0";
        assertThat(SqlSelect.tables(sql, true)).containsExactly("Orders", "users");
        String prepared = SqlSelect.prepare(sql, true, Map.of("Orders", active, "users", enabled));
        assertThat(prepared).contains("o.\"Id\" AS \"编号\"",
                "FROM (SELECT * FROM \"Orders\" WHERE \"Valid\" IS TRUE) AS o",
                "LEFT JOIN (SELECT * FROM \"users\" WHERE \"valid\" = 1) AS u ON o.user_id = u.id",
                "WHERE o.amount > 0");
    }

    @Test
    void usesRealFlagTypesAndSchemaCase() {
        Source source = source("Sales");
        assertThat(MetadataService.url(source)).contains("currentSchema=%22Sales%22");
        assertThat(MetadataService.validFilter(source, List.of(active))).isEqualTo("\"Valid\" IS TRUE");
        assertThat(MetadataService.validFilter(source, List.of(enabled))).isEqualTo("\"valid\" = 1");
        assertThat(MetadataService.validFilter(source, List.of())).isEmpty();
        assertThat(JobFactory.sameEndpoint(source, source("sales"))).isFalse();
        assertThat(JobFactory.sameTable(source, "Orders", "orders")).isFalse();
        assertThatThrownBy(() -> MetadataService.validFilter(source, List.of(active, enabled)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void allowsOnlyReadOnlyPostgresFunctions() {
        String sql = "SELECT DATE_TRUNC('day', \"CreatedAt\") AS d, COUNT(*) AS n FROM \"Orders\" GROUP BY 1";
        assertThat(SqlSelect.prepare(sql, true, Map.of())).contains("DATE_TRUNC", "GROUP BY 1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SELECT pg_sleep(1) FROM orders", "SELECT nextval('seq') FROM orders",
            "SELECT pg_catalog.sum(amount) FROM orders", "SELECT * FROM other.orders",
            "SELECT * FROM orders FOR SHARE", "SELECT * INTO copy FROM orders",
            "SELECT id FROM orders ORDER BY set_config('k', 'v', false)",
            "SELECT * FROM orders WHERE pg_advisory_lock(1) IS NULL", "SELECT `id` FROM orders",
            "SELECT * FROM orders; SELECT * FROM users", "SELECT id FROM orders /* ignored */"})
    void rejectsMutatingOrUnapprovedQueries(String sql) {
        assertThatThrownBy(() -> SqlSelect.tables(sql, true)).isInstanceOf(BusinessException.class);
    }

    @Test
    void validatesFrozenNumericBounds() {
        assertThat(JobFactory.position("18446744073709551615")).isEqualTo(new BigInteger("18446744073709551615"));
        assertThatThrownBy(() -> JobFactory.position("12 OR 1=1")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> JobFactory.position("1.2")).isInstanceOf(BusinessException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TIME", "RETRY", "BACKFILL"})
    void requiresReplayableWrites(String mode) {
        SyncTask task = new SyncTask();
        task.setSyncMode("TIME".equals(mode) ? "TIME" : "FULL");
        task.setRetryCount("RETRY".equals(mode) ? 1 : 0);
        task.setBackfill("BACKFILL".equals(mode));
        List<Column> keys = List.of(new Column("tenant", "integer", false, true, ""),
                new Column("Id", "bigint", false, true, ""));
        List<String> writes = List.of("tenant", "Id", "amount");
        task.setWriteMode("insert");
        assertThatThrownBy(() -> JobFactory.checkReplay(task, keys, writes)).isInstanceOf(BusinessException.class);
        task.setWriteMode("update");
        assertThatThrownBy(() -> JobFactory.checkReplay(task, keys, List.of("Id"))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> JobFactory.checkReplay(task, List.of(), writes)).isInstanceOf(BusinessException.class);
        JobFactory.checkReplay(task, keys, writes);
    }
}
