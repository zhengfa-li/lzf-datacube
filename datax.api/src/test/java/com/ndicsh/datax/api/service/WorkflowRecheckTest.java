package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.dto.WorkflowGraph.Edge;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.BackfillMapper;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.List;

import static com.ndicsh.datax.api.service.QualityCheckTest.rule;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkflowRecheckTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 4);
    private final WorkflowRunMapper flows = mock(WorkflowRunMapper.class);
    private final WorkflowMapper workflows = mock(WorkflowMapper.class);
    private final SyncTaskMapper sync = mock(SyncTaskMapper.class);
    private final QualityRuleMapper rules = mock(QualityRuleMapper.class);
    private final QualityResultMapper results = mock(QualityResultMapper.class);
    private final TaskService tasks = mock(TaskService.class);
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final QualityService quality = mock(QualityService.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final WorkflowStore store = new WorkflowStore(new JsonMapper(), workflows, flows);
    private final WorkflowService service = new WorkflowService(store, workflows, flows, sync,
            mock(CatalogService.class), mock(BackfillGuard.class), mock(VersionStore.class),
            mock(ResourceRecords.class), mock(AlertService.class),
            new WorkflowRecheck(tasks, runs, rules, results, quality), new TransactionTemplate(manager), tasks);
    private final WorkflowRun failed = new WorkflowRun();
    private final SyncTask task = new SyncTask();
    private final TaskRun run = new TaskRun();
    private final QualityRule count = rule(1L, "ROW_COUNT", "", "GE", "10");
    private final Node start = new Node("s", "START", null, 0, 0, null, null, "SUCCEEDED", "");
    private final Node blocked = new Node("a", "TASK", 8L, 5, 0, "明细", null, null, null).blocked(51L, "已写入");
    private final Node end = new Node("e", "END", null, 10, 0, null, null, "SKIPPED", "");
    private final List<Edge> edges = List.of(new Edge("s", "a"), new Edge("a", "e"));
    private WorkflowRun inserted;

    @BeforeAll
    static void mappings() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(WorkflowMapper.class);
        configuration.addMapper(BackfillMapper.class);
        configuration.addMapper(WorkflowRunMapper.class);
        configuration.addMapper(SyncTaskMapper.class);
        configuration.addMapper(TaskRunMapper.class);
        configuration.addMapper(QualityRuleMapper.class);
        configuration.addMapper(QualityResultMapper.class);
    }

    @BeforeEach
    void setup() {
        task.setId(8L);
        task.setName("明细");
        task.setProjectId(4L);
        task.setTargetId(15L);
        task.setTargetTable("orders");
        task.setWatermark("50");
        count.setStrongRule(true);
        count.setDateColumn("ordered_at");
        failed.setId(20L);
        failed.setWorkflowId(3L);
        failed.setProjectId(4L);
        failed.setBusinessDate(DAY);
        failed.setBackfillId(7L);
        failed.setStatus("FAILED");
        failed.setGraphJson(store.encode(new WorkflowGraph(List.of(start, blocked, end), edges)));
        Workflow flow = new Workflow();
        flow.setProjectId(4L);
        flow.setId(3L);
        flow.setGraphJson(failed.getGraphJson());
        when(workflows.selectById(3L)).thenReturn(flow);
        when(workflows.selectOne(any())).thenReturn(flow);
        when(sync.selectList(any())).thenReturn(List.of(task));
        when(flows.selectById(20L)).thenReturn(failed);
        when(flows.insert(any(WorkflowRun.class))).thenAnswer(call -> {
            inserted = call.getArgument(0);
            inserted.setId(21L);
            return 1;
        });
        when(flows.selectById(21L)).thenAnswer(call -> inserted);
        when(tasks.find(8L)).thenReturn(task);
        when(tasks.lock(8L)).thenReturn(task);
        run.setId(51L);
        when(runs.selectOne(any())).thenReturn(run);
        when(rules.selectList(any())).thenReturn(List.of(count));
        QualityResult original = QualityCheck.snapshot(task, count, 51L, DAY);
        original.setStatus("FAILED");
        when(results.selectList(any())).thenReturn(List.of(original));
        when(results.insert(any(QualityResult.class))).thenReturn(1);
        when(quality.evaluate(task, List.of(count), null, DAY, run)).thenReturn(check("PASSED"));
    }

    private List<QualityResult> check(String status) {
        QualityResult row = QualityCheck.snapshot(task, count, null, DAY);
        row.setStatus(status);
        return List.of(row);
    }

    @Test
    void deletedWorkflowCanBeViewedButCannotRecheckOrResume() {
        when(workflows.selectById(3L)).thenReturn(null);
        when(workflows.selectOne(any())).thenReturn(null);
        assertThat(service.instance(20L).getStatus()).isEqualTo("FAILED");
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("已删除");
        assertThatThrownBy(() -> service.resume(20L)).hasMessageContaining("已删除");
        verifyNoInteractions(quality, tasks);
        verify(flows, never()).insert(any(WorkflowRun.class));
    }

    @Test
    void onlyCommitsChecksUntilAllPassThenContinuesWithoutRewritingOrAdvancing() {
        when(quality.evaluate(task, List.of(count), null, DAY, run)).thenReturn(check("FAILED")).thenReturn(check("PASSED"));
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("未通过");
        verify(manager).commit(any());
        verify(flows, never()).insert(any(WorkflowRun.class));
        WorkflowRun next = service.recheck(20L);
        assertThat(next.getResumeOfId()).isEqualTo(20L);
        assertThat(next.getTriggerType()).isEqualTo("RECHECK");
        assertThat(next.getBackfillId()).isEqualTo(7L);
        assertThat(next.getBusinessDate()).isEqualTo(DAY);
        assertThat(next.getNodes()).extracting(Node::status).containsExactly("SUCCEEDED", "SUCCEEDED", "WAITING");
        assertThat(next.getNodes().get(1).runId()).isEqualTo(51L);
        assertThat(failed.getNodes().get(1).status()).isEqualTo("FAILED");
        assertThat(task.getWatermark()).isEqualTo("50");
        ArgumentCaptor<QualityResult> rows = ArgumentCaptor.forClass(QualityResult.class);
        verify(results, times(2)).insert(rows.capture());
        assertThat(rows.getAllValues()).extracting(QualityResult::getStatus).containsExactly("FAILED", "PASSED");
        assertThat(rows.getAllValues()).extracting(QualityResult::getRecheckOfRunId).containsOnly(51L);
        assertThat(rows.getAllValues()).extracting(QualityResult::getRunId).containsOnlyNulls();
    }

    @Test
    void refusesNormalResumeAndRecheckingDataxFailures() {
        assertThatThrownBy(() -> service.resume(20L)).hasMessageContaining("重新校验");
        Node failedWrite = blocked.state(51L, "FAILED", "DataX 运行失败");
        failed.setGraphJson(store.encode(new WorkflowGraph(List.of(start, failedWrite, end), edges)));
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("没有因强规则阻断");
        verifyNoInteractions(quality);
        verify(flows, never()).insert(any(WorkflowRun.class));
    }

    @Test
    void cannotBypassMissingSnapshotInactiveRulesOrChangedLimitsAndTarget() {
        count.setThreshold("0");
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("已改变");
        count.setThreshold("10");
        task.setTargetTable("orders_copy");
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("已改变");
        task.setTargetTable("orders");
        when(rules.selectList(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("已改变");
        when(results.selectList(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("缺少原强规则");
        when(runs.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("原同步实例");
        verifyNoInteractions(quality);
    }

    @Test
    void detectsRuleEditedWhileReadOnlyCheckWasRunning() {
        when(quality.evaluate(task, List.of(count), null, DAY, run)).thenAnswer(call -> {
            var passed = check("PASSED");
            count.setDateColumn("updated_at");
            return passed;
        });
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("已改变");
        verify(results, never()).insert(any(QualityResult.class));
        verify(flows, never()).insert(any(WorkflowRun.class));
    }

    @Test
    void interruptedAutomaticCheckUsesFrozenScopeAndOriginalRunWithoutRewriting() {
        run.setQualitySnapshot("frozen");
        run.setLowerBound("40");
        run.setUpperBound("50");
        when(quality.frozen(task, run, true)).thenReturn(List.of(count));
        when(results.selectList(any())).thenReturn(List.of());
        when(rules.selectList(any())).thenReturn(List.of());
        WorkflowRun next = service.recheck(20L);
        assertThat(next.getNodes().get(1).runId()).isEqualTo(51L);
        assertThat(next.getNodes().get(1).status()).isEqualTo("SUCCEEDED");
        assertThat(next.getTriggerType()).isEqualTo("RECHECK");
        assertThat(task.getWatermark()).isEqualTo("50");
        verify(quality).evaluate(task, List.of(count), null, DAY, run);
        verify(quality, times(2)).frozen(task, run, true);
        verifyNoInteractions(rules);
        verify(results, never()).selectList(any());
        verify(results).insert(any(QualityResult.class));
    }

    @Test
    void cannotBypassBlockedNodeUsingEmptyOrWeakOnlySnapshot() {
        run.setQualitySnapshot("weak");
        when(quality.frozen(task, run, true)).thenReturn(List.of());
        assertThatThrownBy(() -> service.recheck(20L)).hasMessageContaining("缺少强规则");
        verify(results, never()).insert(any(QualityResult.class));
        verify(flows, never()).insert(any(WorkflowRun.class));
    }

    @Test
    void backfillResumeCannotBypassQualityAndRecoveredDayStillSkipsForward() {
        var batches = mock(BackfillMapper.class);
        var backfills = new BackfillService(batches, tasks, mock(RunService.class),
                service, store, mock(CatalogService.class), new TransactionTemplate(manager),
                quality, mock(WorkflowRecheck.class), runs);
        Backfill batch = new Backfill();
        batch.setStatus("FAILED");
        batch.setProjectId(4L);
        batch.setWorkflowId(3L);
        batch.setStartDate(DAY);
        batch.setCurrentDate(DAY);
        batch.setEndDate(DAY);
        when(batches.selectOne(any())).thenReturn(batch, null, batch, null);
        when(flows.selectOne(any())).thenReturn(failed);
        assertThatThrownBy(() -> backfills.resume(7L)).hasMessageContaining("#20").hasMessageContaining("重新校验");
        when(flows.exists(any())).thenReturn(true);
        assertThatThrownBy(() -> backfills.resume(7L)).hasMessageContaining("无需继续补数据");
        verify(flows, times(1)).selectOne(any());
        verify(batches, never()).insert(any(Backfill.class));
    }

    @Test
    void resumeRejectsChangedAddressBeforeReusingSuccessfulBranch() {
        Node done = blocked.state(51L, "SUCCEEDED", "完成");
        Node other = new Node("b", "TASK", 9L, 5, 4, "另一分支", 52L, "FAILED", "执行失败");
        WorkflowGraph graph = new WorkflowGraph(List.of(start, done, other, end), List.of(
                new Edge("s", "a"), new Edge("s", "b"), new Edge("a", "e"), new Edge("b", "e")));
        failed.setGraphJson(store.encode(graph));
        Workflow flow = new Workflow();
        flow.setId(3L);
        flow.setProjectId(4L);
        flow.setGraphJson(failed.getGraphJson());
        when(workflows.selectOne(any())).thenReturn(flow);
        SyncTask sibling = new SyncTask();
        sibling.setId(9L);
        sibling.setName("另一分支");
        when(sync.selectList(any())).thenReturn(List.of(task, sibling));
        doThrow(new BusinessException("数据源地址已变化")).when(quality).verifyEndpoints(task, run);

        assertThatThrownBy(() -> service.resume(20L)).hasMessageContaining("数据源地址已变化");
        verify(flows, never()).insert(any(WorkflowRun.class));
        verifyNoInteractions(results);
    }

    @Test
    void backfillAllowsOrdinaryFailuresWithoutRecheck() {
        Node failedWrite = blocked.state(51L, "FAILED", "DataX 运行失败");
        failed.setGraphJson(store.encode(new WorkflowGraph(List.of(start, failedWrite, end), edges)));
        when(flows.selectOne(any())).thenReturn(failed);
        service.checkBackfillRetry(7L, DAY);
        verifyNoInteractions(quality);
    }
}
