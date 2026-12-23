package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.dto.Inputs.SourceInput;
import com.ndicsh.datax.api.dto.Inputs.WatermarkChoice;
import com.ndicsh.datax.api.entity.Asset;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.mapper.AssetMapper;
import com.ndicsh.datax.api.mapper.BackfillMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SourceImpactServiceTest {
    private final AssetMapper assets = mock(AssetMapper.class);
    private final SyncTaskMapper tasks = mock(SyncTaskMapper.class);
    private final WorkflowMapper workflows = mock(WorkflowMapper.class);
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final WorkflowRunMapper instances = mock(WorkflowRunMapper.class);
    private final BackfillMapper batches = mock(BackfillMapper.class);
    private final SourceImpactService service = new SourceImpactService(assets, tasks, workflows,
            new WorkflowStore(new JsonMapper(), workflows, instances), runs, instances, batches);
    private final Source source = new Source();
    private final SourceInput input = new SourceInput(1L, "库", "localhost", 5432, "test", "POSTGRESQL",
            "other", "reader", "new-password", "修改说明", null);

    @BeforeAll
    static void registerQueries() {
        var config = new MybatisConfiguration();
        config.addMapper(AssetMapper.class);
        config.addMapper(SyncTaskMapper.class);
        config.addMapper(WorkflowMapper.class);
        config.addMapper(TaskRunMapper.class);
        config.addMapper(WorkflowRunMapper.class);
        config.addMapper(BackfillMapper.class);
    }

    @BeforeEach
    void setup() {
        source.setId(7L);
        source.setProjectId(1L);
        source.setDbType("POSTGRESQL");
        source.setHost("localhost");
        source.setPort(5432);
        source.setDatabaseName("test");
        source.setSchemaName("dw");
        source.setSecret("saved-secret");
    }

    @Test
    void countsDirectAndExternalReferencesOnceAndExcludesCredentials() throws Exception {
        references();
        var result = service.inspect(source, false);
        assertThat(result.endpoint()).isEqualTo("localhost:5432/test.dw");
        assertThat(result.tasks()).extracting(SourceImpactService.Reference::id).containsExactly(11L);
        assertThat(result.workflows()).extracting(SourceImpactService.Reference::id).containsExactly(1L, 2L);
        assertThat(result.busy()).isFalse();
        assertThat(new JsonMapper().writeValueAsString(result)).doesNotContain("saved-secret", "graphJson");
        assertThatThrownBy(() -> service.verify(source, input, "other", null))
                .isInstanceOf(BusinessException.class).hasMessageContaining("确认");
        service.verify(source, input, "other", result.token());
        source.setDatabaseName("new_db");
        assertThatThrownBy(() -> service.verify(source, input, "other", result.token()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("刷新");
    }

    @Test
    void unreferencedSwitchNeedsNoTokenButNewAssetInvalidatesOldPreview() {
        service.verify(source, input, "other", null);
        String old = service.inspect(source, false).token();
        Asset table = new Asset();
        table.setId(5L);
        table.setName("订单");
        when(assets.selectList(any())).thenReturn(List.of(table));
        assertThatThrownBy(() -> service.verify(source, input, "other", old)).hasMessageContaining("刷新");
        assertThatThrownBy(() -> service.verify(source, input, "other", null)).hasMessageContaining("确认");
        verifyNoInteractions(workflows, runs, instances, batches);
    }

    @Test
    void rechecksActiveAndRetryingTasksUnderLockEvenWithCorrectConfirmation() {
        references();
        String token = service.inspect(source, false).token();
        when(tasks.selectList(any())).thenAnswer(call -> {
            LambdaQueryWrapper<SyncTask> query = call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("project_id", "source_id", "target_id", "FOR UPDATE");
            return List.of(job());
        });
        when(runs.exists(any())).thenAnswer(call -> {
            LambdaQueryWrapper<TaskRun> query = call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("task_id", "project_id", "status");
            assertThat(query.getParamNameValuePairs().values())
                    .contains(1L, 11L, "QUEUED", "RUNNING", "RETRY_WAIT", "UNKNOWN");
            return true;
        });
        assertThatThrownBy(() -> service.verify(source, input, "other", token)).hasMessageContaining("等待重试");
    }

    @Test
    void blocksWhileWorkflowOrBackfillIsActiveEvenBetweenChildRuns() {
        references();
        when(instances.exists(any())).thenReturn(true, false);
        assertThat(service.inspect(source, false).busy()).isTrue();
        when(batches.exists(any())).thenAnswer(call -> {
            LambdaQueryWrapper<Backfill> query = call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("task_id", "workflow_id", "project_id", "status");
            assertThat(query.getParamNameValuePairs().values()).contains(11L, 2L, "CANCELLING", "RUNNING", "QUEUED");
            return true;
        });
        assertThatThrownBy(() -> service.verify(source, input, "other", null)).hasMessageContaining("补数据");
    }

    @Test
    void passwordOrDescriptionChangeDoesNotRequireImpactCheck() {
        source.setSchemaName("other");
        service.verify(source, input, "other", null);
        verifyNoInteractions(assets, tasks, workflows, runs, instances, batches);
    }

    @Test
    void previewIncludesIncrementalTasksOnceWithReadWriteRolesAndRejectsStaleRanges() {
        SyncTask reader = incremental(11L, 7L, 8L, "INCREMENTAL", "id", "88");
        SyncTask writer = incremental(12L, 8L, 7L, "TIME", "updated_at", "2025-12-31 00:00:00");
        SyncTask both = incremental(13L, 7L, 7L, "INCREMENTAL", "id", "-3");
        when(tasks.selectList(any())).thenReturn(List.of(reader, writer, both, incremental(14L, 7L, 8L, "FULL", "", "0")));
        var preview = service.inspect(source, false);
        assertThat(preview.tasks()).hasSize(4);
        assertThat(preview.incrementalTasks()).extracting(SourceImpactService.IncrementalTask::direction)
                .containsExactly("SOURCE", "TARGET", "BOTH");
        var request = choices(keep(reader), keep(writer), keep(both));
        service.verify(source, request, "other", preview.token());
        reader.setWatermark("89");
        assertThatThrownBy(() -> service.verify(source, request, "other", preview.token())).hasMessageContaining("刷新");
        reader.setWatermark("88");
        reader.setWatermarkColumn("seq");
        assertThat(service.inspect(source, false).token()).isNotEqualTo(preview.token());
        reader.setWatermarkColumn("id");
        reader.setTargetTable("archive");
        assertThat(service.inspect(source, false).token()).isNotEqualTo(preview.token());
        reader.setTargetTable("result");
        reader.setSyncMode("TIME");
        assertThat(service.inspect(source, false).token()).isNotEqualTo(preview.token());
        reader.setSyncMode("INCREMENTAL");
        reader.setSourceId(8L);
        reader.setTargetId(7L);
        assertThat(service.inspect(source, false).token()).isNotEqualTo(preview.token());
        verify(tasks, never()).update(any());
    }

    @Test
    void switchAppliesOnlyExplicitResetsUsingExistingNumberAndTimeFormats() {
        SyncTask reader = incremental(11L, 7L, 8L, "INCREMENTAL", "id", "88");
        SyncTask writer = incremental(12L, 8L, 7L, "TIME", "updated_at", "2025-12-31 00:00:00");
        SyncTask both = incremental(13L, 7L, 7L, "INCREMENTAL", "id", "-3");
        when(tasks.selectList(any())).thenReturn(List.of(reader, writer, both));
        var updates = new java.util.ArrayList<LambdaUpdateWrapper<SyncTask>>();
        when(tasks.update(any())).thenAnswer(call -> {
            updates.add(call.getArgument(0));
            return 1;
        });
        service.verify(source, choices(keep(both), reset(writer, "2024-02-29"), reset(reader, "-002")),
                "other", service.inspect(source, false).token());
        assertThat(updates).hasSize(2).allSatisfy(update -> {
            assertThat(update.getSqlSegment()).contains("project_id", "id", "watermark");
            assertThat(update.getSqlSet()).startsWith("watermark=").doesNotContain("next_run_time");
            assertThat(update.getParamNameValuePairs().values()).contains(1L).doesNotContain(13L);
        });
        assertThat(updates.get(0).getParamNameValuePairs().values()).contains(11L, "88", "-2");
        assertThat(updates.get(1).getParamNameValuePairs().values()).contains(12L, "2025-12-31 00:00:00", "2024-02-29 00:00:00");
    }

    @Test
    void rejectsIncompleteDuplicateForeignOrInvalidChoicesBeforeWritingAnyTask() {
        SyncTask a = incremental(11L, 7L, 8L, "INCREMENTAL", "id", "88");
        SyncTask b = incremental(12L, 8L, 7L, "TIME", "updated_at", "2025-12-31 00:00:00");
        when(tasks.selectList(any())).thenReturn(List.of(a, b));
        var token = service.inspect(source, false).token();
        var valid = reset(a, "0");
        for (var invalid : List.of(input, choices(valid), choices(valid, valid), choices(valid, keep(b), keep(a)),
                choices(valid, new WatermarkChoice(99L, "0", "KEEP", null)),
                choices(new WatermarkChoice(11L, "87", "RESET", "0"), keep(b)),
                choices(new WatermarkChoice(11L, "88", "KEEP", "1"), keep(b)),
                choices(new WatermarkChoice(11L, "88", "AUTO", null), keep(b)),
                choices(reset(a, ""), keep(b)), choices(reset(a, "123456789012345678901"), keep(b)),
                choices(valid, reset(b, "2025-02-29")), choices(valid, reset(b, "9999-01-01")))) {
            assertThatThrownBy(() -> service.verify(source, invalid, "other", token)).isInstanceOf(BusinessException.class);
        }
        assertThatThrownBy(() -> service.verify(source, choices(valid, keep(b)), "dw", token))
                .isInstanceOf(BusinessException.class);
        verify(tasks, never()).update(any());
    }

    private SourceInput choices(WatermarkChoice... rows) {
        return new SourceInput(1L, "库", "localhost", 5432, "test", "POSTGRESQL",
                "other", "reader", "", "", List.of(rows));
    }

    private static WatermarkChoice keep(SyncTask task) {
        return new WatermarkChoice(task.getId(), task.getWatermark(), "KEEP", null);
    }

    private static WatermarkChoice reset(SyncTask task, String watermark) {
        return new WatermarkChoice(task.getId(), task.getWatermark(), "RESET", watermark);
    }

    private SyncTask incremental(long id, long from, long to, String mode, String column, String watermark) {
        SyncTask task = job();
        task.setId(id);
        task.setSourceId(from);
        task.setSourceTable("orders");
        task.setTargetId(to);
        task.setTargetTable("result");
        task.setSyncMode(mode);
        task.setWatermarkColumn(column);
        task.setWatermark(watermark);
        return task;
    }

    private SyncTask job() {
        SyncTask task = new SyncTask();
        task.setId(11L);
        task.setName("订单增量");
        return task;
    }

    private void references() {
        when(tasks.selectList(any())).thenReturn(List.of(job()));
        when(workflows.selectList(any())).thenReturn(List.of(flow(1L, "\"taskId\":11"),
                flow(2L, "\"taskId\":12,\"external\":{\"taskId\":11,\"policy\":\"SAME_DAY\",\"block\":true}"),
                flow(3L, "\"taskId\":111")));
    }

    private Workflow flow(long id, String node) {
        Workflow flow = new Workflow();
        flow.setId(id);
        flow.setName("汇总" + id);
        flow.setGraphJson("{\"nodes\":[{\"type\":\"START\"},{\"type\":\"TASK\"," + node + "}],\"edges\":[]}");
        return flow;
    }
}
