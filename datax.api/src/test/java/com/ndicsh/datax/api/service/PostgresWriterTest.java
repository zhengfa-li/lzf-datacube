package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PostgresWriterTest {
    private final List<Column> columns = List.of(
            new Column("id", "bigint", false, true, ""),
            new Column("tenant", "integer", false, true, ""),
            new Column("label", "text", true, false, ""));

    private Source postgres() {
        Source target = new Source();
        target.setDbType("POSTGRESQL");
        target.setHost("127.0.0.1");
        target.setDatabaseName("test");
        target.setSchemaName("public");
        target.setPort(5432);
        return target;
    }

    @Test
    void generatesQualifiedJdbcAddressAndQuotedIdentifiers() {
        Source target = postgres();
        assertEquals("jdbc:postgresql://127.0.0.1:5432/test?currentSchema=public&connectTimeout=5",
                JdbcConnections.url(target));
        assertEquals("\"order\"", MetadataService.quote(target, "order"));
        assertThrows(BusinessException.class, () -> MetadataService.quote(target, "orders.id"));
    }

    @Test
    void requiresAllKeysAndAnotherColumnForUpsert() {
        Map<String, Object> writer = new HashMap<>();
        JobFactory.configureWrite(writer, postgres(), "update", columns, List.of("tenant", "label", "id"));
        assertEquals("upsert", writer.get("writeMode"));
        assertEquals(List.of("\"id\"", "\"tenant\""), writer.get("uniqueIndexColumn"));
        assertThrows(BusinessException.class, () ->
                JobFactory.configureWrite(writer, postgres(), "update", columns, List.of("tenant", "label")));
        assertThrows(BusinessException.class, () ->
                JobFactory.configureWrite(writer, postgres(), "update", columns, List.of("tenant", "id")));
    }

    @Test
    void insertDoesNotSpecifyConflictColumns() {
        Map<String, Object> writer = new HashMap<>();
        JobFactory.configureWrite(writer, postgres(), "insert", columns, List.of("label"));
        assertEquals(Map.of("writeMode", "insert"), writer);
    }
}
