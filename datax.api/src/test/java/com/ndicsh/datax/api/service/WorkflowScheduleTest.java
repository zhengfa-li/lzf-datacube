package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.dto.WorkflowGraph.Edge;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkflowScheduleTest {
    private final WorkflowMapper flows = mock(WorkflowMapper.class);
    private final WorkflowRunMapper runs = mock(WorkflowRunMapper.class);
    private final SyncTaskMapper tasks = mock(SyncTaskMapper.class);
    private final VersionStore versions = mock(VersionStore.class);
    private final TaskService taskService = mock(TaskService.class);
    private final CatalogService catalog = mock(CatalogService.class);
    private final WorkflowStore store = new WorkflowStore(new JsonMapper(), flows, runs);
    private final WorkflowService service = new WorkflowService(store, flows, runs, tasks, catalog,
            mock(BackfillGuard.class), versions, mock(ResourceRecords.class), mock(AlertService.class),
            mock(WorkflowRecheck.class), new TransactionTemplate(mock(PlatformTransactionManager.class)), taskService);
    private final SyncTask task = new SyncTask();
    private final WorkflowGraph graph = new WorkflowGraph(List.of(
            new Node("s", "START", null, 0, 0, null, null, null, null),
            new Node("a", "TASK", 8L, 1, 0, null, null, null, null),
            new Node("e", "END", null, 2, 0, null, null, null, null)),
            List.of(new Edge("s", "a"), new Edge("a", "e")));
    private final WorkflowGraph.Input input = new WorkflowGraph.Input(2L, "工作流", "", "0 0 2 * * *",
            true, graph.nodes(), graph.edges(), 1);

    @BeforeAll
    static void mappings() {
        new MybatisConfiguration().addMapper(SyncTaskMapper.class);
    }

    @BeforeEach
    void setup() {
        task.setId(8L);
        task.setProjectId(2L);
        task.setName("订单");
        when(tasks.selectList(any())).thenReturn(List.of(task));
        when(taskService.find(8L)).thenReturn(task);
    }

    @Test
    void enablingStopsBeforeLockingWhenNodeCannotRun() {
        doThrow(new BusinessException("质量强规则无效")).when(taskService).requireRunnable(task);
        assertThatThrownBy(() -> service.saveDefinition(3L, input)).hasMessageContaining("订单").hasMessageContaining("强规则");
        verifyNoInteractions(catalog, flows, runs);
    }

    @Test
    void rejectsChangedNodeVersionUnderProjectLock() {
        when(versions.currentVersions(2L, "TASK")).thenReturn(Map.of(8L, 1)).thenReturn(Map.of(8L, 2));
        assertThatThrownBy(() -> service.saveDefinition(3L, input)).hasMessageContaining("校验期间任务 #8 已更新");
        verify(catalog).lockProject(2L);
        verifyNoInteractions(flows, runs);
    }

    @Test
    void manualChecksAllNodesBeforeCreatingAnInstance() {
        Workflow flow = new Workflow();
        flow.setProjectId(2L);
        flow.setGraphJson(store.encode(graph));
        when(flows.selectById(3L)).thenReturn(flow);
        doThrow(new BusinessException("映射阻断")).when(taskService).checkManualRun(8L);
        assertThatThrownBy(() -> service.start(3L, false)).hasMessageContaining("订单").hasMessageContaining("映射阻断");
        verifyNoInteractions(catalog, runs);
    }
}
