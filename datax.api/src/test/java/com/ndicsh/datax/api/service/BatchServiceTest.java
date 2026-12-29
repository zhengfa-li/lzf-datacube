package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.service.BatchService.Input;
import com.ndicsh.datax.api.service.BatchService.Item;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BatchServiceTest {
    private final CatalogService catalog = mock(CatalogService.class);
    private final MetadataService metadata = mock(MetadataService.class);
    private final TaskService tasks = mock(TaskService.class);
    private final BatchTableCreator creator = mock(BatchTableCreator.class);
    private final JsonMapper json = new JsonMapper();
    private final BatchService service = new BatchService(catalog, metadata, tasks, creator,
            json, mock(SchemaCheckService.class), mock(SyncTaskMapper.class));
    private final Source source = new Source();
    private final Source target = new Source();
    private final Item create = new Item("orders", "ods_orders", "订单");
    private final Item reuse = new Item("shops", "ods_shops", "门店");
    private final List<Column> fields = List.of(new Column("id", "bigint", false, true, ""),
            new Column("name", "varchar(60)", true, false, "不复制此注释"));

    @BeforeEach
    void setup() {
        source.setHost("localhost");
        source.setDatabaseName("sales");
        source.setPort(3306);
        source.setUsername("reader");
        source.setDbType("MYSQL");
        target.setHost("localhost");
        target.setDatabaseName("dw");
        target.setPort(5432);
        target.setUsername("writer");
        target.setDbType("POSTGRESQL");
        target.setSchemaName("report");
        when(catalog.source(3L, 1L)).thenReturn(source);
        when(catalog.source(3L, 2L)).thenReturn(target);
        when(metadata.tables(source)).thenReturn(List.of("orders", "shops"));
        when(metadata.tables(target)).thenReturn(List.of("ods_shops"));
        when(metadata.columns(source, "orders")).thenReturn(fields);
        when(metadata.columns(source, "shops")).thenReturn(fields);
        when(metadata.columns(target, "ods_shops")).thenReturn(fields);
        SyncTask saved = new SyncTask();
        saved.setId(88L);
        when(tasks.store(isNull(), any())).thenReturn(saved);
    }

    private Input input(String token, Item... items) {
        return new Input(3L, 1L, 2L, "insert", List.of(items), token);
    }

    @Test
    void previewIsReadOnlyAndConfirmationExecutesOnlyNewTablesOnce() {
        var preview = service.preview(input(null, create, reuse));
        verify(creator, never()).create(any(), any());
        verify(tasks, never()).store(any(), any());
        assertThat(preview.items().get(0).ddl()).startsWith("CREATE TABLE \"report\".\"ods_orders\"")
                .contains("\"added_by\"", "\"last_modified_by\"", "\"added_time\"", "\"last_modified_time\"",
                        "\"valid\"", "PRIMARY KEY (\"id\")")
                .doesNotContain("DROP", "ALTER", "IF NOT EXISTS", "不复制此注释");
        assertThat(preview.items().get(1).ddl()).isEmpty();
        Input request = input(preview.token(), create, reuse);
        var done = service.confirm(request);
        assertThat(done.items()).allMatch(r -> r.success() && r.taskId() == 88L);
        verify(creator).create(eq(target), any());
        assertThatThrownBy(() -> service.confirm(request)).hasMessageContaining("预览");
    }

    @Test
    void comparesBatchTargetsUsingTheSameRulesAsExecution() {
        var lower = new Item("orders", "ods_shops", "订单");
        var upper = new Item("shops", "ODS_SHOPS", "门店");
        assertThat(service.preview(input(null, lower, upper)).items()).allMatch(row -> row.success());
        target.setDbType("MYSQL");
        var second = service.preview(input(null, lower, upper)).items().get(1);
        assertThat(second.success()).isFalse();
        assertThat(second.message()).contains("目标表重复");
    }

    @Test
    void previewWarnsForShrinkingTextAndNullabilityWithoutBlockingCreation() {
        var name = new Column("name", "character varying(20)", false, false, "");
        when(metadata.columns(target, "ods_shops")).thenReturn(List.of(fields.get(0), name));
        var preview = service.preview(input(null, reuse));
        assertThat(preview.token()).isNotBlank();
        assertThat(preview.items().get(0).warnings()).singleElement().asString()
                .contains("长度缩短", "来源可空");
    }

    @Test
    void changingInputOrSchemaRequiresAnotherPreview() {
        var one = service.preview(input(null, create));
        assertThatThrownBy(() -> service.confirm(input(one.token(), reuse))).hasMessageContaining("与预览不一致");
        var two = service.preview(input(null, create));
        when(metadata.columns(source, "orders")).thenReturn(List.of(fields.get(0)));
        var result = service.confirm(input(two.token(), create)).items().get(0);
        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("重新预览");
        verify(creator, never()).create(any(), any());
        verify(tasks, never()).store(any(), any());
    }

    @Test
    void deniedDdlDoesNotStopOtherTasksAndNeverRunsThem() {
        String token = service.preview(input(null, create, reuse)).token();
        doThrow(new BusinessException("缺少 CREATE 权限")).when(creator).create(eq(target), any());
        var results = service.confirm(input(token, create, reuse)).items();
        assertThat(results.get(0).message()).contains("CREATE 权限");
        assertThat(results.get(1).success()).isTrue();
        var saved = ArgumentCaptor.forClass(TaskInput.class);
        verify(tasks).store(isNull(), saved.capture());
        assertThat(saved.getValue().targetTable()).isEqualTo("ods_shops");
        assertThat(saved.getValue().syncMode()).isEqualTo("FULL");
        assertThat(saved.getValue().enabled()).isFalse();
        assertThat(saved.getValue().cron()).isEmpty();
        assertThat(BatchTableCreator.message(new SQLException("hidden", "42501"))).contains("CREATE").doesNotContain("hidden");
    }

    @Test
    void taskFailureDoesNotDropCreatedTable() {
        String token = service.preview(input(null, create)).token();
        when(tasks.store(isNull(), any())).thenThrow(new BusinessException("名称冲突"));
        var result = service.confirm(input(token, create)).items().get(0);
        assertThat(result.message()).contains("目标表已建", "名称冲突");
        assertThat(result.success()).isFalse();
        verify(creator).create(eq(target), any());
    }

    @Test
    void blocksUnknownFieldsUnsupportedTypesAndInvalidNames() {
        assertThatThrownBy(() -> json.readValue("""
                {"sourceTable":"a","targetTable":"b","taskName":"demo","ddl":"CREATE TABLE something"}
                """, Item.class)).hasMessageContaining("不接受");
        assertThatThrownBy(() -> BatchDdl.targetType("varchar(16) default 1", true))
                .isInstanceOf(BusinessException.class);
        var row = service.preview(input(null, new Item("orders", "invalid name", "订单"))).items().get(0);
        assertThat(row.action()).isEqualTo("BLOCKED");
        assertThat(row.ddl()).isEmpty();
        assertThatThrownBy(() -> service.confirm(input(null, create))).hasMessageContaining("预览");
    }

    @Test
    void batchDdlPreservesDefaultPostgresFractionalPrecisionOnMysql() {
        var columns = List.of(fields.getFirst(),
                new Column("placed_at", "timestamp without time zone", false, false, ""),
                new Column("cutoff", "time without time zone", false, false, ""));
        var layout = BatchDdl.create(source, "orders", columns);
        assertThat(layout.ddl()).contains("`placed_at` DATETIME(6) NOT NULL", "`cutoff` TIME(6) NOT NULL");
        assertThat(MappingCompatibility.risk(columns.get(1), layout.columns().get(1))).isEmpty();
        assertThat(BatchDdl.targetType("timestamp(0) without time zone", false)).isEqualTo("DATETIME(0)");
        assertThat(BatchDdl.targetType("time(3) without time zone", false)).isEqualTo("TIME(3)");
        assertThat(BatchDdl.targetType("timestamp", false)).isEqualTo("DATETIME");
        assertThat(BatchDdl.targetType("time", false)).isEqualTo("TIME");
    }

    @Test
    void generatedIdFollowsTargetDialectAndPreservesPostgresNaturalKey() {
        var natural = List.of(new Column("code", "varchar(20)", false, true, ""));
        var pg = BatchDdl.create(target, "items", natural);
        assertThat(pg.ddl()).contains("IDENTITY", "PRIMARY KEY (\"code\")");
        var mysql = BatchDdl.create(source, "items", natural);
        assertThat(mysql.ddl()).contains("AUTO_INCREMENT", "PRIMARY KEY (\u0060id\u0060)");
        assertThat(mysql.warnings()).isNotEmpty();
        assertThat(BatchDdl.targetType("bigint unsigned", true)).isEqualTo("NUMERIC(20,0)");
        assertThat(BatchDdl.targetType("timestamp(6) without time zone", false)).isEqualTo("DATETIME(6)");
        assertThat(BatchDdl.targetType("character varying(128)", false)).isEqualTo("VARCHAR(128)");
    }
}
