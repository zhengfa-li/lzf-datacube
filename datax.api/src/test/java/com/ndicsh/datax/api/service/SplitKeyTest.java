package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SplitKeyTest {
    private final SyncTask task = VersionStoreTest.task("订单");
    private final Column id = new Column("id", "bigint unsigned", false, true, "");
    private final Column flag = new Column("valid", "int", false, false, "");

    @Test
    void splitUsesTheOriginalNumericWindowAndDoesNotAlterTheWriter() {
        task.setWindowUpper("56");
        JobFactory jobs = factory(false);
        assertThat(reader(jobs).has("splitPk")).isFalse();
        task.setSplitPk("id");
        JsonNode job = new JsonMapper().valueToTree(jobs.build(task, false).job());
        assertThat(job.at("/job/content/0/reader/parameter/splitPk").stringValue()).isEqualTo("id");
        assertThat(job.at("/job/content/0/reader/parameter/where").stringValue())
                .isEqualTo("`valid` = 1 AND `id` > 38 AND `id` <= 56");
        assertThat(job.at("/job/content/0/writer/parameter").has("splitPk")).isFalse();
    }

    @Test
    void postgresDayFilterRemainsIndependentOfTheIntegerKey() {
        task.setSplitPk("id");
        task.setSyncMode("TIME");
        task.setBackfill(true);
        task.setWatermarkColumn("created");
        task.setWatermark("2026-12-08 00:00:00");
        task.setBusinessDate(LocalDate.of(2026, 12, 2));
        JsonNode reader = reader(factory(true));
        assertThat(reader.path("splitPk").stringValue()).isEqualTo("id");
        assertThat(reader.path("where").stringValue()).isEqualTo(
                "\"valid\" IS TRUE AND \"created\" >= '2026-12-02 00:00:00' AND \"created\" < '2026-12-03 00:00:00'");
    }

    @Test
    void rejectsMissingCompositeChangedOrNonIntegerPrimaryKeys() {
        task.setSplitPk("id");
        assertThatThrownBy(() -> JobFactory.splitKey(task, List.of(flag))).hasMessageContaining("单列整数主键");
        assertThatThrownBy(() -> JobFactory.splitKey(task, List.of(id, new Column("k", "int", false, true, ""))))
                .hasMessageContaining("单列整数主键");
        assertThatThrownBy(() -> JobFactory.splitKey(task, List.of(new Column("id", "interval", false, true, ""))))
                .hasMessageContaining("单列整数主键");
        task.setSplitPk("valid");
        assertThatThrownBy(() -> JobFactory.splitKey(task, List.of(id, flag))).hasMessageContaining("不一致");
        task.setSplitPk("id");
        task.setChannel(1);
        assertThatThrownBy(() -> JobFactory.splitKey(task, List.of(id))).hasMessageContaining("通道");
    }

    @Test
    void unquotedNameCannotInjectSqlOrFoldAPostgresKeyToAnotherColumn() {
        var meta = new MetadataService(mock(SecretStore.class));
        Source source = new Source();
        assertThatThrownBy(() -> meta.checkSplitKey(source, "orders", "id , id")).isInstanceOf(BusinessException.class);
        source.setDbType("POSTGRESQL");
        assertThatThrownBy(() -> meta.checkSplitKey(source, "orders", "Id")).hasMessageContaining("小写列名");
    }

    private JsonNode reader(JobFactory jobs) {
        return new JsonMapper().valueToTree(jobs.build(task, true).job()).at("/job/content/0/reader/parameter");
    }

    private JobFactory factory(boolean pg) {
        var catalog = mock(CatalogService.class);
        var metadata = mock(MetadataService.class);
        var secrets = mock(SecretStore.class);
        var source = new Source();
        source.setDbType(pg ? "POSTGRESQL" : "MYSQL");
        source.setHost("localhost");
        source.setPort(pg ? 5432 : 3306);
        source.setDatabaseName("sales");
        source.setSchemaName("public");
        var target = new Source();
        target.setDbType("MYSQL");
        target.setHost("target");
        target.setPort(3306);
        target.setDatabaseName("warehouse");
        when(catalog.source(1L, 2L)).thenReturn(source);
        when(catalog.source(1L, 3L)).thenReturn(target);
        when(secrets.open(null)).thenReturn("value");
        when(metadata.columns(source, "orders")).thenReturn(pg
                ? List.of(new Column("id", "integer", false, true, ""),
                new Column("valid", "boolean", false, false, ""), new Column("created", "date", false, false, ""))
                : List.of(id, flag));
        when(metadata.columns(target, "ods_orders")).thenReturn(List.of(id));
        return new JobFactory(catalog, metadata, secrets, mock(SqlMappingService.class),
                new SchemaCheckService(catalog, metadata, new JsonMapper()));
    }
}
