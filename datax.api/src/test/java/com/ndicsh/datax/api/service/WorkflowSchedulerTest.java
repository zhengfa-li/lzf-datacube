package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.dto.WorkflowGraph.Edge;
import com.ndicsh.datax.api.dto.WorkflowGraph.External;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import com.ndicsh.datax.api.service.RunService.Dispatch;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkflowSchedulerTest {
    private final WorkflowMapper workflows = mock(WorkflowMapper.class);
    private final WorkflowRunMapper instances = mock(WorkflowRunMapper.class);
    private final TaskRunMapper taskRuns = mock(TaskRunMapper.class);
    private final RunService runs = mock(RunService.class);
    private final WorkflowStore store = new WorkflowStore(new JsonMapper(), workflows, instances);
    private final QualityService quality = mock(QualityService.class);
    private final WorkflowService service = mock(WorkflowService.class);
    private final AlertService alerts = mock(AlertService.class);
    private final WorkflowScheduler scheduler = new WorkflowScheduler(service, store,
            workflows, instances, runs, taskRuns, new TransactionTemplate(mock(PlatformTransactionManager.class)),
            alerts, quality, new WorkflowUpstream(service, taskRuns, quality), 2);
    private final WorkflowRun instance = new WorkflowRun();
    private final Dispatch first = queued(11L);
    private final Dispatch second = queued(12L);

    @BeforeAll
    static void registerLambdaColumns() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(WorkflowMapper.class);
        configuration.addMapper(WorkflowRunMapper.class);
        configuration.addMapper(TaskRunMapper.class);
    }

    @BeforeEach
    void parallelBranches() {
        List<Node> nodes = List.of(new Node("s", "START", null, 0, 0, null, null, "SUCCEEDED", ""),
                new Node("a", "TASK", 1L, 10, 10, "一", null, "WAITING", ""),
                new Node("b", "TASK", 2L, 10, 20, "二", null, "WAITING", ""),
                new Node("e", "END", null, 20, 20, null, null, "WAITING", ""));
        List<Edge> edges = List.of(new Edge("s", "a"), new Edge("s", "b"), new Edge("a", "e"), new Edge("b", "e"));
        instance.setGraphJson(store.encode(new WorkflowGraph(nodes, edges)));
        instance.setId(7L);
        instance.setStatus("RUNNING");
        when(instances.selectList(any())).thenReturn(List.of(instance));
        when(instances.selectOne(any())).thenReturn(instance);
        when(instances.exists(any())).thenReturn(true);
        when(instances.updateById(instance)).thenReturn(1);
        when(runs.reserve(1L, false, true)).thenReturn(first);
        when(runs.reserve(2L, false, true)).thenReturn(second);
    }

    @Test
    void doesNotDispatchIfSavingWorkflowProgressFails() {
        when(instances.updateById(instance)).thenReturn(0);
        scheduler.tick();

        verify(runs).reserve(1L, false, true);
        verify(runs, never()).dispatch(any());
    }

    private void configureUpstream(External rule) {
        instance.setProjectId(8L);
        instance.setWorkflowId(6L);
        instance.setWorkflowName("汇总");
        var graph = store.decode(instance.getGraphJson());
        var nodes = graph.nodes().stream().map(n -> "a".equals(n.id())
                ? new Node("a", "TASK", 1L, 10, 10, "一", null, "WAITING", "", false, rule) : n).toList();
        instance.setGraphJson(store.encode(new WorkflowGraph(nodes, graph.edges())));
    }

    @Test
    void sameTableCheckDefersJustOneBranchAndRetriesAfterRelease() {
        when(runs.reserve(1L, false, true)).thenReturn(null, first);
        scheduler.tick();
        assertEquals("READY", branch().status());
        assertTrue(branch().message().contains("质量检测"));
        verify(runs).dispatch(second);
        verify(runs, never()).dispatch(first);
        when(taskRuns.selectList(any())).thenReturn(List.of(second.run()));
        scheduler.tick();
        verify(runs).dispatch(first);
    }

    @Test
    void missingOutputForBackfillDayBlocksOnlyDependentBranchAndNeverCreatesAChild() {
        configureUpstream(new External(3L, "SAME_DAY", null, true, 10));
        instance.setTriggerType("BACKFILL");
        LocalDate day = LocalDate.of(2026, 12, 2);
        instance.setBusinessDate(day);
        instance.setBackfillId(4L);
        when(runs.reserve(2L, false, true, day, 4L)).thenReturn(second);
        when(taskRuns.selectOne(any())).thenAnswer(call -> {
            LambdaQueryWrapper<TaskRun> query = call.getArgument(0);
            String sql = query.getSqlSegment();
            assertTrue(sql.contains("business_date =") && sql.contains("ORDER BY id DESC LIMIT 1"));
            assertTrue(!sql.contains("status") && !sql.contains("read_count") && !sql.contains("write_count"));
            assertTrue(query.getParamNameValuePairs().values().containsAll(List.of(8L, 3L, day)));
            return null;
        });
        scheduler.tick();
        verify(runs, never()).reserve(1L, false, true, day, 4L);
        verify(runs).dispatch(second);
        Node node = store.decode(instance.getGraphJson()).nodes().get(1);
        assertEquals("FAILED", node.status());
        assertNull(node.runId());
        assertTrue(node.message().contains(day.toString()));
        second.run().setStatus("SUCCEEDED");
        when(quality.gate(second.run(), 2L)).thenReturn(QualityService.Gate.PASSED);
        when(taskRuns.selectList(any())).thenReturn(List.of(second.run()));
        scheduler.tick();
        assertEquals("FAILED", instance.getStatus());
        assertTrue(instance.getMessage().contains("外部上游 #3 未就绪"));
        assertEquals("SKIPPED", store.decode(instance.getGraphJson()).nodes().get(3).status());
    }

    @Test
    void recentOutputExcludesBackfillsAndRaisesOneWarningWithoutBlocking() {
        configureUpstream(new External(3L, "RECENT", 6, false));
        instance.setTriggerType("MANUAL");
        assertEquals(0, store.decode(instance.getGraphJson()).nodes().get(1).external().waitMinutes());
        when(taskRuns.selectOne(any())).thenAnswer(call -> {
            LambdaQueryWrapper<TaskRun> query = call.getArgument(0);
            String sql = query.getSqlSegment();
            assertTrue(sql.contains("backfill_id IS NULL") && sql.contains("end_time >=") && sql.contains("end_time IS NULL"));
            return null;
        });
        scheduler.tick();
        verify(runs).dispatch(first);
        when(taskRuns.selectList(any())).thenReturn(List.of(first.run(), second.run()));
        scheduler.tick();
        verify(alerts).raise(eq(8L), eq("DEPENDENCY"), eq("WORKFLOW"), eq(6L), eq(7L), eq("汇总"), contains("最近 6 小时"));
    }

    private Node branch() {
        return store.decode(instance.getGraphJson()).nodes().get(1);
    }

    private void expireWait() {
        var graph = store.decode(instance.getGraphJson());
        var nodes = graph.nodes().stream().map(n -> "a".equals(n.id())
                ? n.waitingForExternal(1L, "已到期") : n).toList();
        instance.setGraphJson(store.encode(new WorkflowGraph(nodes, graph.edges())));
    }

    @Test
    void latestIncompleteOrUnusableOutputCannotBeReplacedByAnOlderSuccess() {
        configureUpstream(new External(3L, "RECENT", 6, true, 1));
        instance.setTriggerType("MANUAL");
        TaskRun latest = new TaskRun();
        latest.setReadCount(3L);
        latest.setWriteCount(3L);
        latest.setErrorCount(0L);
        latest.setConfigVersion(5);
        latest.setEndTime(LocalDateTime.now(SchedulingSql.ZONE).minusMinutes(1));
        when(taskRuns.selectOne(any())).thenReturn(latest);
        for (String status : List.of("QUEUED", "RUNNING", "RETRY_WAIT", "UNKNOWN", "CANCELLED", "FAILED")) {
            latest.setStatus(status);
            scheduler.tick();
            assertEquals("WAITING", branch().status());
        }
        latest.setStatus("SUCCEEDED");
        latest.setErrorCount(1L);
        scheduler.tick();
        latest.setErrorCount(0L);
        latest.setWriteCount(0L);
        scheduler.tick();
        latest.setWriteCount(3L);
        latest.setEndTime(LocalDateTime.now(SchedulingSql.ZONE).plusMinutes(1));
        scheduler.tick();
        verify(service, never()).matchesUpstream(any(), eq(5));
        verify(quality, never()).upstreamReady(latest, 3L);
    }

    @Test
    void waitingUsesNoSlotKeepsItsDeadlineAndReleasesOnlyAfterStrongRulesPass() {
        configureUpstream(new External(3L, "RECENT", 6, true, 1));
        instance.setTriggerType("MANUAL");
        when(taskRuns.selectCount(any())).thenReturn(1L);
        TaskRun output = new TaskRun();
        output.setConfigVersion(5);
        output.setStatus("SUCCEEDED");
        output.setEndTime(LocalDateTime.now(SchedulingSql.ZONE).minusMinutes(1));
        output.setReadCount(1L);
        output.setWriteCount(1L);
        output.setErrorCount(0L);
        when(taskRuns.selectOne(any())).thenReturn(output);
        when(service.matchesUpstream(any(), eq(5))).thenReturn(true);
        when(quality.upstreamReady(output, 3L)).thenReturn(false, false, true);
        long start = System.currentTimeMillis();
        scheduler.tick();
        Node waiting = branch();
        assertEquals("WAITING", waiting.status());
        assertNull(waiting.runId());
        assertTrue(waiting.externalDeadline() >= start + 60_000L);
        assertTrue(waiting.externalDeadline() <= System.currentTimeMillis() + 60_000L);
        assertTrue(waiting.message().contains("等待至"));
        verify(runs).dispatch(second);
        when(taskRuns.selectList(any())).thenReturn(List.of(second.run()));
        scheduler.tick();
        assertEquals(waiting, branch());
        verify(instances).updateById(instance);
        verify(runs, never()).reserve(1L, false, true);
        scheduler.tick();
        verify(runs).dispatch(first);
        assertNull(branch().externalDeadline());
        assertEquals(11L, branch().runId());
        verifyNoInteractions(alerts);
    }

    @Test
    void expiredWarningIsCommittedOnceEvenWhileAllChannelsRemainOccupied() {
        configureUpstream(new External(3L, "SAME_DAY", null, false, 5));
        instance.setTriggerType("CRON");
        when(taskRuns.selectCount(any())).thenReturn(2L, 2L, 2L, 0L);
        scheduler.tick();
        assertNotNull(branch().externalDeadline());
        verifyNoInteractions(alerts, runs);
        expireWait();
        scheduler.tick();
        assertEquals("READY", branch().status());
        assertNull(branch().externalDeadline());
        assertEquals("RUNNING", instance.getStatus());
        scheduler.tick();
        verifyNoInteractions(runs);
        scheduler.tick();
        verify(runs).dispatch(first);
        verify(alerts).raise(eq(8L), eq("DEPENDENCY"), eq("WORKFLOW"), eq(6L), eq(7L), eq("汇总"), contains("等待超时"));
    }

    @Test
    void expiredBlockSkipsDependentsAndKeepsTheIndependentBranch() {
        configureUpstream(new External(3L, "SAME_DAY", null, true, 60));
        instance.setTriggerType("CRON");
        scheduler.tick();
        verify(runs).dispatch(second);
        expireWait();
        when(taskRuns.selectList(any())).thenReturn(List.of(second.run()));
        scheduler.tick();
        assertEquals("FAILED", branch().status());
        assertTrue(branch().message().contains("等待超时"));
        assertNull(branch().externalDeadline());
        assertEquals("SKIPPED", store.decode(instance.getGraphJson()).nodes().get(3).status());
        assertEquals("RUNNING", instance.getStatus());
        verify(runs, never()).reserve(1L, false, true);
        verifyNoInteractions(alerts);
    }

    @Test
    void cancellationEndsWaitWithoutReservingOrSendingDependencyAlert() {
        configureUpstream(new External(3L, "SAME_DAY", null, false, 1));
        instance.setTriggerType("MANUAL");
        when(taskRuns.selectCount(any())).thenReturn(2L);
        scheduler.tick();
        assertNotNull(branch().externalDeadline());
        instance.setStatus("CANCELLING");
        scheduler.tick();
        assertEquals("CANCELLED", instance.getStatus());
        assertEquals("SKIPPED", branch().status());
        assertNull(branch().externalDeadline());
        verify(taskRuns).selectOne(any());
        verifyNoInteractions(runs);
        verify(alerts, never()).raise(eq(8L), eq("DEPENDENCY"), any(), eq(6L), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"RESUME", "RECHECK"})
    void resumedFlowsStillCheckImmediately(String trigger) {
        configureUpstream(new External(3L, "SAME_DAY", null, true, 5));
        instance.setTriggerType(trigger);
        scheduler.tick();
        assertEquals("FAILED", branch().status());
        assertNull(branch().externalDeadline());
        verify(runs, never()).reserve(1L, false, true);
    }

    @Test
    void onlyMatchingOutputWithStrongQualityPassReleasesTheNode() {
        configureUpstream(new External(3L, "RECENT", 1, true));
        TaskRun output = new TaskRun();
        output.setConfigVersion(5);
        output.setStatus("SUCCEEDED");
        output.setEndTime(LocalDateTime.now(SchedulingSql.ZONE).minusMinutes(1));
        output.setReadCount(1L);
        output.setWriteCount(1L);
        output.setErrorCount(0L);
        when(taskRuns.selectOne(any())).thenReturn(output);
        when(service.matchesUpstream(any(), eq(5))).thenReturn(true);
        when(quality.upstreamReady(output, 3L)).thenReturn(false, true);
        String original = instance.getGraphJson();
        scheduler.tick();
        verify(runs, never()).dispatch(first);
        instance.setGraphJson(original);
        scheduler.tick();
        verify(runs).dispatch(first);
    }

    @Test
    void cancellationDuringFirstSubmissionStopsSecondBeforeDispatch() {
        when(instances.exists(any())).thenReturn(true, false);
        scheduler.tick();

        verify(runs).dispatch(first);
        verify(runs).cancelBeforeDispatch(second);
        verify(runs, never()).dispatch(second);
    }

    @Test
    void failureCheckingParentStatusReleasesReservationAndContinuesOtherBranches() {
        when(instances.exists(any())).thenThrow(new IllegalStateException()).thenReturn(true);
        scheduler.tick();

        verify(runs).abandonDispatch(first);
        verify(runs, never()).dispatch(first);
        verify(runs).dispatch(second);
    }

    @Test
    void cancelsAllInFlightBranchesEvenIfOneCancellationFails() {
        scheduler.tick();
        instance.setStatus("CANCELLING");
        when(taskRuns.selectList(any())).thenReturn(List.of(first.run(), second.run()));
        when(runs.cancel(11L)).thenThrow(new IllegalStateException());
        scheduler.tick();

        verify(runs).cancel(11L);
        verify(runs).cancel(12L);
        assertEquals("CANCELLING", instance.getStatus());
        first.run().setStatus("CANCELLED");
        second.run().setStatus("CANCELLED");
        scheduler.tick();
        assertEquals("CANCELLED", instance.getStatus());
        assertNotNull(instance.getEndTime());
        assertEquals("SKIPPED", store.decode(instance.getGraphJson()).nodes().get(3).status());
    }

    @Test
    void configuredParallelismLimitsDispatch() {
        var serial = new WorkflowScheduler(service, store, workflows, instances, runs, taskRuns,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), alerts, quality,
                new WorkflowUpstream(service, taskRuns, quality), 1);
        serial.tick();
        verify(runs).dispatch(first);
        verify(runs, never()).reserve(2L, false, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"RUNNING", "CANCELLING"})
    void unknownChildHoldsWorkflowUntilManualConfirmation(String state) {
        scheduler.tick();
        instance.setStatus(state);
        first.run().setStatus("UNKNOWN");
        second.run().setStatus("SUCCEEDED");
        when(taskRuns.selectList(any())).thenReturn(List.of(first.run(), second.run()));
        scheduler.tick();
        scheduler.tick();
        assertEquals("UNKNOWN", branch().status());
        assertEquals(state, instance.getStatus());
        assertNull(instance.getEndTime());
        verify(runs, never()).cancel(11L);
        first.run().setStatus("FAILED");
        scheduler.tick();
        assertEquals("CANCELLING".equals(state) ? "CANCELLED" : "FAILED", instance.getStatus());
        assertEquals("SKIPPED", store.decode(instance.getGraphJson()).nodes().getLast().status());
    }

    @Test
    void waitsForCapacityAndFinishesOnlyAfterBothBranchesSucceed() {
        when(taskRuns.selectCount(any())).thenReturn(1L, 0L);
        scheduler.tick();
        verify(runs).dispatch(first);
        verify(runs, never()).reserve(2L, false, true);
        first.run().setStatus("SUCCEEDED");
        when(taskRuns.selectList(any())).thenReturn(List.of(first.run()));
        scheduler.tick();
        verify(runs).dispatch(second);
        assertEquals("RUNNING", instance.getStatus());
        second.run().setStatus("SUCCEEDED");
        when(taskRuns.selectList(any())).thenReturn(List.of(second.run()));
        scheduler.tick();
        assertEquals("SUCCEEDED", instance.getStatus());
        assertNotNull(instance.getEndTime());
    }

    @Test
    void strongRuleHoldsJoinThenBlocksWithoutReversingTheWrite() {
        scheduler.tick();
        first.run().setStatus("SUCCEEDED");
        first.run().setEndTime(java.time.LocalDateTime.now(SchedulingSql.ZONE));
        second.run().setStatus("SUCCEEDED");
        when(taskRuns.selectList(any())).thenReturn(List.of(first.run(), second.run()));
        when(quality.gate(first.run(), 1L)).thenReturn(QualityService.Gate.PENDING, QualityService.Gate.BLOCKED);
        when(quality.gate(second.run(), 2L)).thenReturn(QualityService.Gate.PASSED);
        scheduler.tick();
        assertEquals("RUNNING", instance.getStatus());
        assertEquals("WAITING", store.decode(instance.getGraphJson()).nodes().get(3).status());
        scheduler.tick();
        var nodes = store.decode(instance.getGraphJson()).nodes();
        assertEquals("FAILED", instance.getStatus());
        assertEquals("FAILED", nodes.get(1).status());
        assertTrue(nodes.get(1).qualityBlocked());
        String old = instance.getGraphJson().replace(",\"qualityBlocked\":true", "");
        assertTrue(store.decode(old).nodes().get(1).qualityBlocked());
        assertEquals("SUCCEEDED", nodes.get(2).status());
        assertEquals("SKIPPED", nodes.get(3).status());
        assertEquals("SUCCEEDED", first.run().getStatus());
    }

    @Test
    void missingStrongResultDoesNotReleaseDependentsAfterRestart() {
        scheduler.tick();
        first.run().setStatus("SUCCEEDED");
        first.run().setEndTime(java.time.LocalDateTime.now(SchedulingSql.ZONE).minusMinutes(2));
        second.run().setStatus("SUCCEEDED");
        when(taskRuns.selectList(any())).thenReturn(List.of(first.run(), second.run()));
        when(quality.gate(first.run(), 1L)).thenReturn(QualityService.Gate.PENDING);
        when(quality.gate(second.run(), 2L)).thenReturn(QualityService.Gate.PASSED);
        scheduler.tick();
        assertEquals("FAILED", instance.getStatus());
        assertEquals("SUCCEEDED", store.decode(instance.getGraphJson()).nodes().get(2).status());
    }

    private static Dispatch queued(long id) {
        TaskRun run = new TaskRun();
        run.setId(id);
        run.setStatus("QUEUED");
        return new Dispatch(run, new JobFactory.Plan(Map.of(), ""), 60);
    }
}
