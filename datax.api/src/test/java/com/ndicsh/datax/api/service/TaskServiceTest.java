package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskServiceTest {
    private final SyncTaskMapper tasks = mock(SyncTaskMapper.class);
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final SqlMappingService sql = mock(SqlMappingService.class);
    private final WorkflowStore workflows = mock(WorkflowStore.class);
    private final JobFactory factory = mock(JobFactory.class);
    private final VersionStore versions = mock(VersionStore.class);
    private final CatalogService catalog = mock(CatalogService.class);
    private final TaskService service = new TaskService(tasks, runs, catalog,
            new JsonMapper(), factory, workflows, sql, mock(SchemaCheckService.class),
            mock(BackfillGuard.class), versions, mock(ResourceRecords.class), mock(QualityRuleMapper.class));

    @BeforeAll
    static void registerColumns() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(SyncTaskMapper.class);
        configuration.addMapper(TaskRunMapper.class);
    }

    @BeforeEach
    void persistedTask() {
        SyncTask current = new SyncTask();
        current.setId(5L);
        current.setProjectId(1L);
        current.setSourceId(2L);
        current.setTargetId(3L);
        current.setSourceTable("orders");
        current.setTargetTable("ods_orders");
        current.setSyncMode("INCREMENTAL");
        current.setWatermarkColumn("id");
        current.setWatermark("45");
        current.setMappingJson("[]");
        when(tasks.selectOne(any())).thenReturn(current);
        when(tasks.selectById(5L)).thenReturn(current);
        when(tasks.updateById(any(SyncTask.class))).thenReturn(1);
    }

    @Test
    void staleEditorDoesNotRollBackWatermark() {
        assertThatThrownBy(() -> service.store(5L, input("42")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("位点已变化");
        verify(tasks, never()).updateById(any(SyncTask.class));
    }

    @Test
    void ordinaryEditsPreserveTheLockedCursorEvenWhenTheSubmittedCursorIsStaleOrMissing() {
        service.store(5L, input(null));
        service.store(5L, input("45", null, null));
        var saved = ArgumentCaptor.forClass(SyncTask.class);
        verify(tasks, times(2)).updateById(saved.capture());
        assertThat(saved.getAllValues()).extracting(SyncTask::getWatermark).containsExactly("45", "45");
    }

    @Test
    void differentAccountsCanShareAnUpstreamOnlyForTheSameEndpointAndTable() {
        var reader = new SyncTask();
        reader.setProjectId(1L);
        reader.setSourceId(10L);
        reader.setSourceTables(List.of("Orders", "users"));
        var writer = new SyncTask();
        writer.setProjectId(1L);
        writer.setTargetId(11L);
        writer.setTargetTable("Orders");
        var read = endpoint("localhost", "reader");
        var write = endpoint("127.0.0.1", "writer");
        when(catalog.source(1L, 10L)).thenReturn(read);
        when(catalog.source(1L, 11L)).thenReturn(write);
        assertThat(service.matchesUpstream(reader, writer)).isTrue();
        writer.setTargetTable("orders");
        assertThat(service.matchesUpstream(reader, writer)).isFalse();
        writer.setTargetTable("Orders");
        write.setSchemaName("other");
        assertThat(service.matchesUpstream(reader, writer)).isFalse();
    }

    private static Source endpoint(String host, String username) {
        var source = new Source();
        source.setDbType("POSTGRESQL");
        source.setHost(host);
        source.setPort(5432);
        source.setDatabaseName("warehouse");
        source.setSchemaName("sales");
        source.setUsername(username);
        return source;
    }

    @Test
    void enablingScheduleUsesShanghaiTimeAndKeepsLatestCursor() {
        var current = tasks.selectById(5L);
        current.setSyncMode("TIME");
        current.setWatermarkColumn("created_at");
        current.setWatermark("2026-12-01 10:58:00");
        var input = new TaskInput(1L, "订单", 2L, "orders", 3L, "ods_orders", "FIELD", "",
                List.of(new Mapping("id", "id")), "TIME", "created_at", "2026-12-01 09:30:00", null,
                "update", 1, 60, "0 * * * * *", true, "", 0, 60, null, null, null, null, 1);
        var before = LocalDateTime.now(SchedulingSql.ZONE);
        service.store(5L, input);
        var after = LocalDateTime.now(SchedulingSql.ZONE);
        var saved = ArgumentCaptor.forClass(SyncTask.class);
        verify(tasks).updateById(saved.capture());
        assertThat(saved.getValue().getWatermark()).isEqualTo("2026-12-01 10:58:00");
        assertThat(saved.getValue().getNextRunTime())
                .isBetween(TaskService.nextTime(input.cron(), before), TaskService.nextTime(input.cron(), after));
    }

    @Test
    void sameRangeResetRequiresOriginalAndNewCursor() {
        assertThatThrownBy(() -> service.store(5L, input(null, "RESET", "0"))).hasMessageContaining("原增量位点");
        assertThatThrownBy(() -> service.store(5L, input("44", "RESET", "0"))).hasMessageContaining("位点已变化");
        assertThatThrownBy(() -> service.store(5L, input("45", "RESET", ""))).hasMessageContaining("指定起点");
        verify(tasks, never()).updateById(any(SyncTask.class));
    }

    @Test
    void blocksEditsWhileAWorkerResultNeedsConfirmation() {
        when(runs.exists(any())).thenAnswer(call -> {
            LambdaQueryWrapper<TaskRun> query = call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("task_id", "status", "quality_deadline IS NOT NULL");
            assertThat(query.getParamNameValuePairs().values())
                    .contains(5L, "QUEUED", "RUNNING", "RETRY_WAIT", "UNKNOWN");
            return true;
        });
        assertThatThrownBy(() -> service.store(5L, input(null))).hasMessageContaining("待核对");
        verify(tasks, never()).updateById(any(SyncTask.class));
    }

    @Test
    void allowsExplicitWatermarkResetAndDisablesScheduleWithoutCron() {
        service.store(5L, input("45", "RESET", "0"));
        ArgumentCaptor<SyncTask> saved = ArgumentCaptor.forClass(SyncTask.class);
        verify(tasks).updateById(saved.capture());
        assertThat(saved.getValue().getWatermark()).isEqualTo("0");
        assertThat(saved.getValue().getEnabled()).isFalse();
        assertThat(saved.getValue().getNextRunTime()).isNull();
        assertThat(saved.getValue().getDelayMinutes()).isZero();
        assertThat(saved.getValue().getLookbackMinutes()).isZero();
    }

    @Test
    void timeOffsetsTravelWithTheVersionWhileTheLiveCursorStaysPut() throws Exception {
        SyncTask timed = new SyncTask();
        timed.setProjectId(1L);
        timed.setSyncMode("TIME");
        timed.setWatermarkColumn("created_at");
        timed.setWriteMode("update");
        timed.setWatermark("2026-12-01 10:00:00");
        timed.setDelayMinutes(2);
        timed.setLookbackMinutes(5);
        var version = VersionSnapshot.Task.from(timed);
        timed.setWatermark("2026-12-01 10:58:00");
        TaskInput restored = version.restore(timed, new VersionService.Rollback(1, "TASK", 5, 1, 2, null, null, null));
        assertThat(restored.watermark()).isEqualTo(timed.getWatermark());
        assertThat(restored.delayMinutes()).isEqualTo(2);
        assertThat(restored.lookbackMinutes()).isEqualTo(5);
        var legacy = new JsonMapper().readValue("{}", VersionSnapshot.Task.class);
        assertThat(legacy.delayMinutes()).isZero();
        assertThat(legacy.lookbackMinutes()).isZero();
        assertThat(legacy.splitPk()).isEmpty();
    }

    @Test
    void partitionedFieldModePersistsWithoutWarningsAndRestoresWithTheVersion() {
        var input = new TaskInput(1L, "订单", 2L, "orders", 3L, "ods_orders", "FIELD", "",
                List.of(new Mapping("id", "id")), "INCREMENTAL", "id", "45", "45",
                "update", 4, 60, "", false, "", 0, 60, null, null, null, "id", 1);
        service.store(5L, input);
        var saved = ArgumentCaptor.forClass(SyncTask.class);
        verify(tasks).updateById(saved.capture());
        var stored = saved.getValue();
        stored.setSplitPk("");
        SyncTask row = service.decode(stored);
        assertThat(row.getSplitPk()).isEqualTo("id");
        assertThat(row.getMappingMode()).isEqualTo("FIELD");
        assertThat(row.getWarnings()).isEmpty();
        var version = VersionSnapshot.Task.from(row);
        assertThat(version.restore(row, new VersionService.Rollback(1, "TASK", 5, 1, 2, null, null, null))
                .splitPk()).isEqualTo("id");
        row.setMappingJson("[]");
        assertThat(service.decode(row).getSplitPk()).isEmpty();
    }

    @Test
    void sqlTasksRejectSplitKeysBeforeInspection() {
        var input = new TaskInput(1L, "订单", 2L, "", 3L, "ods_orders", "SQL", "select id from orders",
                List.of(), "FULL", "", "0", null, "update", 2, 60, "", false, "", 0, 60, null, null, null, "id", 1);
        assertThatThrownBy(() -> service.store(5L, input)).hasMessageContaining("SQL 映射不支持主键分片");
        verify(sql, never()).analyze(any(), any(), any(), any());
    }

    @Test
    void targetChangeRequiresExplicitChoiceAndMatchingCursor() {
        var current = tasks.selectById(5L);
        current.setTargetTable("other");
        assertThatThrownBy(() -> service.store(5L, input("45"))).hasMessageContaining("增量范围已变化");
        assertThatThrownBy(() -> service.store(5L, input(null, "KEEP", "45"))).hasMessageContaining("原增量位点");
        assertThatThrownBy(() -> service.store(5L, input("44", "KEEP", "45"))).hasMessageContaining("位点已变化");
        assertThatThrownBy(() -> service.store(5L, input("45", "KEEP", "0"))).hasMessageContaining("不能修改");
        assertThatThrownBy(() -> service.store(5L, input("45", "RESET", ""))).hasMessageContaining("指定起点");
        verify(tasks, never()).updateById(any(SyncTask.class));
        service.store(5L, input("45", "KEEP", "45"));
        service.store(5L, input("45", "RESET", "-1"));
        var saved = ArgumentCaptor.forClass(SyncTask.class);
        verify(tasks, times(2)).updateById(saved.capture());
        assertThat(saved.getAllValues()).extracting(SyncTask::getWatermark).containsExactly("45", "-1");
    }

    @Test
    void sourceOrColumnChangeCannotSilentlyCarryTheOldCursor() {
        var current = tasks.selectById(5L);
        current.setSourceId(20L);
        assertThatThrownBy(() -> service.store(5L, input("45"))).hasMessageContaining("增量范围");
        current.setSourceId(2L);
        current.setWatermarkColumn("seq");
        assertThatThrownBy(() -> service.store(5L, input("45"))).hasMessageContaining("增量范围");
        current.setWatermarkColumn("id");
        current.setTargetId(99L);
        assertThatThrownBy(() -> service.store(5L, input("45"))).hasMessageContaining("增量范围");
        current.setSyncMode("TIME");
        current.setWatermark("2026-12-01 12:00:00");
        assertThatThrownBy(() -> service.store(5L, input(current.getWatermark(), "KEEP", "45")))
                .hasMessageContaining("不能互用");
        verify(tasks, never()).updateById(any(SyncTask.class));
    }

    @Test
    void restoresLegacyMappingArraysInOrderWithoutChangingTheCursor() {
        SyncTask task = tasks.selectById(5L);
        task.setMappingJson("""
                [{"source":"order_id","target":"id"},{"source":"title","target":"name"}]
                """);
        SyncTask restored = service.decode(task);
        assertThat(restored.getMappings())
                .containsExactly(new Mapping("order_id", "id"), new Mapping("title", "name"));
        assertThat(restored.getSourceTables()).containsExactly("orders");
        assertThat(restored.getWatermark()).isEqualTo("45");
        assertThat(restored.getMappingMode()).isEqualTo("FIELD");
        assertThat(restored.getSplitPk()).isEmpty();
    }

    @Test
    void oldSqlWarningsRemainReadableWithoutSavingTheTaskAgain() {
        SyncTask task = new SyncTask();
        task.setMappingJson("""
                {"querySql":"select id from orders","sourceTables":["orders"],"mappings":[],
                 "warnings":["目标必填字段 name 未映射","id 与 id 类型不同，请确认可转换","未映射的可选目标字段将使用默认值或空值：area"]}
                """);
        when(tasks.selectById(6L)).thenReturn(task);
        SyncTask found = service.find(6L);
        assertThat(found.getIssues()).extracting(SqlIssue::level)
                .containsExactly(SqlIssue.Level.BLOCKING, SqlIssue.Level.RISK, SqlIssue.Level.INFO);
        assertThat(found.getWarnings()).hasSize(3);
        verify(tasks, never()).updateById(any(SyncTask.class));
    }

    @Test
    void blockingSqlCannotBeEnabledOrBreakAnEnabledWorkflow() {
        var mapping = List.of(new Mapping("id", ""));
        var inspection = new SqlMappingService.Inspection(List.of("orders"), List.of(), mapping, List.of());
        when(sql.analyze(any(), any(), any(), any())).thenReturn(
                new SqlMappingService.Analysis("", inspection, List.of(), List.of("字段 id 未映射")));
        var scheduled = new TaskInput(1L, "订单", 2L, "", 3L, "ods_orders", "SQL", "select id from orders",
                mapping, "FULL", "", "0", null, "update", 1, 60, "0 0 0 * * *", true, "", 0, 60,
                null, null, null, null, 1);
        assertThatThrownBy(() -> service.store(5L, scheduled)).hasMessageContaining("字段 id 未映射");
        when(workflows.scheduledReferences(1L, 5L)).thenReturn(List.of(
                new Node("a", "TASK", 5L, 0, 0, "订单", null, null, null)));
        var manual = new TaskInput(1L, "订单", 2L, "", 3L, "ods_orders", "SQL", "select id from orders",
                mapping, "FULL", "", "0", null, "update", 1, 60, "", false, "", 0, 60, null, null, null, null, 1);
        assertThatThrownBy(() -> service.store(5L, manual)).hasMessageContaining("字段 id 未映射");
        verify(tasks, never()).updateById(any(SyncTask.class));
    }

    @Test
    void sameScheduleDoesNotCreateAVersionAndBusyTaskCannotChangeSchedule() {
        var current = tasks.selectById(5L);
        current.setEnabled(false);
        service.changeSchedule(1L, 5L, 1, false);
        when(runs.exists(any())).thenReturn(true);
        assertThatThrownBy(() -> service.changeSchedule(1L, 5L, 1, true)).hasMessageContaining("质量检测");
        verify(versions, never()).recordTask(any(), any(), anyInt());
    }

    @Test
    void savesBlockedSqlWithSeverityAndReloadsTheSameMappings() {
        var mapping = List.of(new Mapping("id", ""));
        var messages = List.of(new SqlIssue(SqlIssue.Level.BLOCKING, "查询字段 id 未匹配目标字段"));
        var inspection = new SqlMappingService.Inspection(List.of("orders"), List.of(), mapping, messages);
        when(sql.analyze(any(), any(), any(), any())).thenReturn(
                new SqlMappingService.Analysis("", inspection, List.of(), inspection.warnings()));
        SyncTask persisted = new SyncTask();
        when(tasks.selectById(5L)).thenReturn(persisted);
        when(tasks.updateById(any(SyncTask.class))).thenAnswer(invocation -> {
            SyncTask saved = invocation.getArgument(0);
            persisted.setMappingJson(saved.getMappingJson());
            return 1;
        });
        var input = new TaskInput(1L, "订单", 2L, "", 3L, "ods_orders", "SQL", "select id from orders",
                mapping, "FULL", "", "0", null, "update", 1, 60, "", false, "", 0, 60, null, null, null, null, 1);
        SyncTask saved = service.store(5L, input);
        assertThat(saved.getIssues()).isEqualTo(messages);
        assertThat(saved.getWarnings()).containsExactly(messages.get(0).message());
        assertThat(service.find(5L).getMappings()).isEqualTo(mapping);
    }

    private static TaskInput input(String expectedWatermark) {
        return input(expectedWatermark, null, "0");
    }

    private static TaskInput input(String expectedWatermark, String action, String cursor) {
        return new TaskInput(1L, "订单", 2L, "orders", 3L, "ods_orders", "FIELD", "",
                List.of(new Mapping("id", "id")), "INCREMENTAL", "id", cursor, expectedWatermark,
                "update", 1, 60, " ", true, "", 0, 60, null, null, action, null, 1);
    }
}
