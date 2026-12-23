package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.service.VersionService.Rollback;
import com.ndicsh.datax.api.service.VersionStore.Key;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static com.ndicsh.datax.api.service.VersionStoreTest.task;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class VersionServiceTest {
    private final VersionStore store = mock(VersionStore.class);
    private final TaskService tasks = mock(TaskService.class);
    private final WorkflowService workflows = mock(WorkflowService.class);
    private final WorkflowStore workflowStore = mock(WorkflowStore.class);
    private final CatalogService catalog = mock(CatalogService.class);
    private final VersionService service = new VersionService(store, tasks, workflows, workflowStore,
            catalog, new JsonMapper());
    private final Key key = new Key(1, "TASK", 4);
    private final Rollback input = new Rollback(1, "TASK", 4, 1, 3, null, null, null);

    @Test
    void restoresThroughTaskSaveWithCurrentCursorInsideProjectLock() {
        SyncTask current = task("当前");
        current.setWatermark("605");
        when(tasks.lock(4)).thenReturn(current);
        when(store.latest(key)).thenReturn(3);
        when(store.read(key, 1)).thenReturn(VersionSnapshot.Task.from(task("原定义")));
        assertThat(service.rollback(input)).isEqualTo(4);
        var order = inOrder(catalog, tasks, store);
        order.verify(catalog).lockProject(1);
        order.verify(tasks).lock(4);
        order.verify(store).latest(key);
        var saved = ArgumentCaptor.forClass(TaskInput.class);
        order.verify(tasks).store(eq(4L), saved.capture());
        order.verify(store).markRestored(key, 4, 1);
        assertThat(saved.getValue().name()).isEqualTo("原定义");
        assertThat(saved.getValue().configVersion()).isEqualTo(3);
        assertThat(saved.getValue().watermark()).isEqualTo("605");
        assertThat(saved.getValue().expectedWatermark()).isEqualTo("605");
        assertThat(saved.getValue().retryCount()).isEqualTo(1);
    }

    @Test
    void workflowRestoreReusesDefinitionValidationAndAppendsNewVersion() {
        Key flowKey = new Key(1, "WORKFLOW", 4);
        Workflow flow = new Workflow();
        flow.setProjectId(1L);
        when(workflowStore.lock(4)).thenReturn(flow);
        when(store.latest(flowKey)).thenReturn(2);
        var snapshot = new VersionSnapshot.Flow("工作流", "", List.of(),
                List.of(new WorkflowGraph.Edge("a", "b")), "0 0 7 * * *", true);
        when(store.read(flowKey, 1)).thenReturn(snapshot);
        assertThat(service.rollback(new Rollback(1, "WORKFLOW", 4, 1, 2, null, null, null))).isEqualTo(3);
        verify(workflows).saveDefinition(4L, snapshot.restore(1, 2));
        verify(store).markRestored(flowKey, 3, 1);
        verifyNoInteractions(tasks);
    }

    @Test
    void refusesOtherProjectAndStaleOrCurrentVersion() {
        when(tasks.lock(4)).thenReturn(task("当前"));
        when(tasks.find(4)).thenReturn(task("当前"));
        assertThatThrownBy(() -> service.history(new Key(2, "TASK", 4))).hasMessageContaining("不属于");
        assertThatThrownBy(() -> service.rollback(new Rollback(2, "TASK", 4, 1, 3, null, null, null))).hasMessageContaining("不属于");
        assertThatThrownBy(() -> service.rollback(new Rollback(1, "TASK", 4, 3, 3, null, null, null))).hasMessageContaining("早于");
        verify(store).history(new Key(2, "TASK", 4));
        verify(store, never()).latest(any());
        when(store.latest(key)).thenReturn(4);
        assertThatThrownBy(() -> service.rollback(input)).hasMessageContaining("已更新");
        verify(store, never()).read(key, 1);
        verify(tasks, never()).store(anyLong(), any());
    }

    @Test
    void deletedDefinitionsRetainReadOnlyProjectScopedHistory() {
        var flow = new Key(1, "WORKFLOW", 4);
        var summary = new VersionStore.Summary(1, null, null);
        when(store.history(key)).thenReturn(List.of(summary));
        when(store.history(flow)).thenReturn(List.of(summary));
        when(store.read(key, 1)).thenReturn(VersionSnapshot.Task.from(task("已删除任务")));
        when(store.read(flow, 1)).thenReturn(new VersionSnapshot.Flow("已删除工作流", "", List.of(), List.of(), "", false));
        for (var resource : List.of(key, flow)) {
            assertThat(service.history(resource)).containsExactly(summary);
            assertThat(service.diff(resource, 1, 1)).isNotEmpty().noneMatch(VersionService.Field::changed);
        }
        verifyNoInteractions(tasks, workflows);
        when(tasks.lock(4)).thenThrow(new BusinessException("任务已删除"));
        when(workflowStore.lock(4)).thenThrow(new BusinessException("工作流已删除"));
        assertThatThrownBy(() -> service.rollback(input)).hasMessageContaining("任务已删除");
        assertThatThrownBy(() -> service.rollback(new Rollback(1, "WORKFLOW", 4, 1, 2, null, null, null)))
                .hasMessageContaining("工作流已删除");
        verify(store, never()).latest(any());
    }

    @Test
    void incompatibleCursorAndActiveBackfillCannotProduceVersions() {
        SyncTask current = task("当前");
        when(tasks.lock(4)).thenReturn(current);
        when(store.latest(key)).thenReturn(3);
        when(store.read(key, 1)).thenReturn(VersionSnapshot.Task.from(task("历史")));
        current.setSyncMode("TIME");
        assertThatThrownBy(() -> service.rollback(input)).hasMessageContaining("增量位点");
        current.setSyncMode("INCREMENTAL");
        current.setSourceTable("other");
        assertThatThrownBy(() -> service.rollback(input)).hasMessageContaining("增量位点");
        verify(tasks, never()).store(anyLong(), any());
        current.setSourceTable("orders");
        when(tasks.store(eq(4L), any())).thenThrow(new BusinessException("运行或补数据中"));
        assertThatThrownBy(() -> service.rollback(input)).hasMessageContaining("补数据");
        verify(store, never()).markRestored(key, 4, 1);
    }

    @Test
    void changedTargetNeedsDecisionButUnchangedRollbackCannotResetPosition() {
        SyncTask current = task("当前");
        var previous = VersionSnapshot.Task.from(current);
        var reset = new Rollback(1, "TASK", 4, 1, 3, "RESET", "-10", "38");
        assertThat(previous.restore(current, reset).watermark()).isEqualTo("38");
        current.setTargetTable("another_target");
        assertThatThrownBy(() -> previous.restore(current, input)).hasMessageContaining("增量位点");
        var confirmed = previous.restore(current, reset);
        TaskService.checkWatermark(current, confirmed);
        assertThat(confirmed.watermark()).isEqualTo("-10");
        var keep = new Rollback(1, "TASK", 4, 1, 3, "KEEP", null, "38");
        assertThat(previous.restore(current, keep).watermark()).isEqualTo("38");
        current.setWatermark("55");
        assertThatThrownBy(() -> TaskService.checkWatermark(current, previous.restore(current, keep)))
                .hasMessageContaining("位点已变化");
    }

    @Test
    void diffHidesSqlStringLiteralsAndReportsChangesEvenAfterMasking() {
        SyncTask before = task("SQL");
        before.setMappingMode("SQL");
        before.setQuerySql("SELECT id FROM orders WHERE name='private'");
        SyncTask after = task("SQL");
        after.setMappingMode("SQL");
        after.setQuerySql("SELECT id FROM orders WHERE name='changed'");
        after.setWatermark("1000");
        when(tasks.find(4)).thenReturn(after);
        when(store.read(key, 1)).thenReturn(VersionSnapshot.Task.from(before));
        when(store.read(key, 2)).thenReturn(VersionSnapshot.Task.from(after));
        var fields = service.diff(key, 1, 2);
        assertThat(fields).extracting(VersionService.Field::field).doesNotContain("watermark", "password", "secret");
        assertThat(fields).filteredOn(VersionService.Field::changed)
                .extracting(VersionService.Field::field).containsExactly("querySql");
        assertThat(fields.toString()).doesNotContain("private", "name='changed'", "1000").contains("***");
    }
}
