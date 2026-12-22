package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskServiceTest {
    private final SyncTaskMapper tasks = mock(SyncTaskMapper.class);
    private final SqlMappingService sql = mock(SqlMappingService.class);
    private final TaskService service = new TaskService(tasks, mock(TaskRunMapper.class), mock(CatalogService.class),
            new ObjectMapper(), mock(JobFactory.class), mock(WorkflowStore.class), sql,
            mock(SchemaCheckService.class), mock(BackfillGuard.class), mock(VersionStore.class),
            mock(ResourceRecords.class));

    @BeforeAll
    static void registerColumns() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(SyncTaskMapper.class);
        configuration.addMapper(TaskRunMapper.class);
    }

    @BeforeEach
    void persistedTask() {
        SyncTask current = new SyncTask();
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
    void allowsExplicitWatermarkResetAndDisablesScheduleWithoutCron() {
        service.store(5L, input("45"));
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
        var legacy = new ObjectMapper().readValue("{}", VersionSnapshot.Task.class);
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
        verify(sql, never()).inspect(any());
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
    void savesBlockedSqlWithSeverityAndReloadsTheSameMappings() {
        var mapping = List.of(new Mapping("id", ""));
        var messages = List.of(new SqlIssue(SqlIssue.Level.BLOCKING, "查询字段 id 未匹配目标字段"));
        when(sql.inspect(any())).thenReturn(new SqlMappingService.Inspection(
                List.of("orders"), List.of(), mapping, messages));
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
