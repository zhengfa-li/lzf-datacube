package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SchemaCheckServiceTest {
    private final CatalogService catalog = mock(CatalogService.class);
    private final MetadataService metadata = mock(MetadataService.class);
    private final SchemaCheckService schemas = new SchemaCheckService(catalog, metadata, new JsonMapper());
    private final Source source = new Source();
    private final Source target = new Source();
    private final SyncTask task = new SyncTask();
    private final Column id = new Column("id", "int", false, true, "");
    private final Column name = new Column("name", "varchar(60)", true, false, "注释不进入快照");

    @BeforeEach
    void setup() {
        task.setProjectId(1L);
        task.setSourceId(2L);
        task.setTargetId(3L);
        task.setMappingMode("SQL");
        task.setSourceTables(List.of("orders", "users"));
        task.setTargetTable("sales");
        when(catalog.source(1L, 2L)).thenReturn(source);
        when(catalog.source(1L, 3L)).thenReturn(target);
        when(metadata.columns(source, "orders")).thenReturn(List.of(id, name));
        when(metadata.columns(source, "users")).thenReturn(List.of(id, name));
        when(metadata.columns(target, "sales")).thenReturn(List.of(id, name));
    }

    @Test
    void oldTaskHasNoFabricatedBaseline() {
        assertThat(schemas.check(task).hasBaseline()).isFalse();
        assertThat(schemas.changes(task)).anyMatch(message -> message.contains("尚未建立"));
        var watch = schemas.watch(task);
        watch.inspect(true, source, "orders", List.of(id));
        assertThat(watch.source("orders").columns()).containsExactly(id);
        assertThat(watch.changes()).isEmpty();
        verifyNoInteractions(metadata);
    }

    @Test
    void reportsDifferencesOnBothSidesOfMultiTableTask() {
        task.setSchemaJson(schemas.capture(task));
        assertThat(task.getSchemaJson()).doesNotContain("注释不进入快照");
        assertThat(schemas.changes(task)).isEmpty();
        when(metadata.columns(source, "orders")).thenReturn(List.of(name, id));
        when(metadata.columns(source, "users")).thenReturn(List.of(
                new Column("id", "bigint", true, false, "", true)));
        when(metadata.columns(target, "sales")).thenReturn(List.of(id, name,
                new Column("area", "int", true, false, "")));
        assertThat(schemas.changes(task)).anyMatch(c -> c.contains("来源 orders") && c.contains("顺序"))
                .anyMatch(c -> c.contains("来源 users.id") && c.contains("bigint") && c.contains("改为可空")
                        && c.contains("移出主键") && c.contains("默认值"))
                .anyMatch(c -> c.contains("来源 users 缺少字段 name"))
                .anyMatch(c -> c.contains("目标 sales 新增字段 area"));
    }

    @Test
    void reportsMissingSourceAndStillChecksTarget() {
        task.setMappingMode("FIELD");
        task.setSourceTables(null);
        task.setSourceTable("orders");
        task.setSchemaJson(schemas.capture(task));
        when(metadata.columns(source, "orders")).thenThrow(new BusinessException("没有权限"));
        when(metadata.columns(target, "sales")).thenReturn(List.of(id));
        assertThat(schemas.changes(task)).containsExactly("来源 orders 无法检查，没有权限",
                "目标 sales 缺少字段 name（原类型 varchar(60)）");
    }

    private JobFactory factory(boolean sql) {
        source.setHost("reader");
        target.setHost("writer");
        for (Source connection : List.of(source, target)) {
            connection.setDbType("MYSQL");
            connection.setPort(3306);
            connection.setDatabaseName("demo");
            connection.setSecret("sealed");
        }
        SecretStore secrets = mock(SecretStore.class);
        when(secrets.open("sealed")).thenReturn("sample");
        task.setSourceTable("orders");
        task.setWriteMode("update");
        task.setChannel(1);
        task.setMappings(List.of(new Mapping("id", "id"), new Mapping("name", "name")));
        if (sql) {
            task.setQuerySql("SELECT o.id, u.name FROM orders o JOIN users u ON o.id = u.id");
            when(metadata.tables(source)).thenReturn(task.getSourceTables());
            when(metadata.resultColumns(eq(source), anyString())).thenReturn(List.of(id, name));
        } else {
            task.setMappingMode("FIELD");
            task.setSourceTables(List.of("orders"));
        }
        task.setSchemaJson(schemas.capture(task));
        return new JobFactory(catalog, metadata, secrets, new SqlMappingService(catalog, metadata), schemas);
    }

    @Test
    void automaticMultiTableCheckUsesEachMetadataReadOnceAndLeavesJobPayloadUntouched() {
        JobFactory jobs = factory(true);
        when(metadata.columns(source, "users")).thenReturn(List.of(id,
                new Column("name", "varchar(90)", true, false, "")));
        when(metadata.columns(target, "sales")).thenReturn(List.of(id, name,
                new Column("area", "int", true, false, "")));
        clearInvocations(metadata);
        JobFactory.Plan plan = jobs.build(task, false);
        assertThat(plan.schemaChanges()).hasSize(2)
                .anyMatch(change -> change.contains("来源 users.name 类型"))
                .anyMatch(change -> change.contains("目标 sales 新增字段 area"));
        verify(metadata).columns(source, "orders");
        verify(metadata).columns(source, "users");
        verify(metadata).columns(target, "sales");
        assertThat(plan.job()).containsOnlyKeys("job");
    }

    @Test
    void unmappedFieldRemovalIsAdvisoryButDroppedMappedFieldStopsTheJob() {
        JobFactory jobs = factory(false);
        task.setMappings(List.of(new Mapping("id", "id")));
        when(metadata.columns(source, "orders")).thenReturn(List.of(id));
        assertThat(jobs.build(task, false).schemaChanges()).anyMatch(c -> c.contains("来源 orders 缺少字段 name"));
        task.setMappings(List.of(new Mapping("name", "name")));
        assertThatThrownBy(() -> jobs.build(task, false)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("表结构变更").hasMessageContaining("来源 orders 缺少字段 name");
    }

    @Test
    void missingValidColumnOrChangedUpsertKeyCannotSilentlyAlterWrites() {
        when(metadata.columns(source, "users")).thenReturn(List.of(id, name,
                new Column("valid", "int", false, false, "")));
        JobFactory jobs = factory(true);
        when(metadata.columns(source, "users")).thenReturn(List.of(id, name));
        assertThatThrownBy(() -> jobs.build(task, false)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("来源 users 缺少 valid");
        task.setSchemaJson(schemas.capture(task));
        when(metadata.columns(target, "sales")).thenReturn(List.of(
                new Column("id", "int", false, false, ""), name));
        assertThatThrownBy(() -> jobs.build(task, false)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("目标 sales 主键已变更");
    }
}
