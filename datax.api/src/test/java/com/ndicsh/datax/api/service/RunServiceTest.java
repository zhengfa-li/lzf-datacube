package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.service.RunService.Dispatch;
import com.ndicsh.datax.api.service.WorkerClient.Snapshot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RunServiceTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);
    private final SyncTaskMapper tasks = mock(SyncTaskMapper.class);
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final TaskService taskService = mock(TaskService.class);
    private final JobFactory jobs = mock(JobFactory.class);
    private final WorkerClient worker = mock(WorkerClient.class);
    private final QualityService quality = mock(QualityService.class);
    private final AlertService alerts = mock(AlertService.class);
    private final VersionStore versions = mock(VersionStore.class);
    private final TargetWriteGuard writeGuard = mock(TargetWriteGuard.class);
    private final SyncTask task = new SyncTask();
    private TransactionTemplate transaction;
    private RunService service;
    private RunScheduler scheduler;
    private TaskRun run;

    @BeforeAll
    static void registerColumns() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(SyncTaskMapper.class);
        configuration.addMapper(TaskRunMapper.class);
    }

    @BeforeEach
    void setup() throws SQLException {
        DataSource database = mock(DataSource.class);
        when(database.getConnection()).thenReturn(mock(Connection.class));
        transaction = new TransactionTemplate(new DataSourceTransactionManager(database));
        service = new RunService(tasks, runs, taskService, jobs, worker, transaction, alerts, quality, versions,
                writeGuard);
        scheduler = new RunScheduler(tasks, runs, service);
        when(writeGuard.tryAcquire(task)).thenReturn("target-key");
        when(versions.forRun(task)).thenReturn(3);
        task.setTimeoutSeconds(60);
        when(taskService.lock(1L)).thenReturn(task);
        when(jobs.build(task, false)).thenReturn(new JobFactory.Plan(Map.of(), "18"));
        when(runs.insert(any(TaskRun.class))).thenAnswer(invocation -> {
            run = invocation.getArgument(0);
            run.setId(9L);
            run.setStartTime(NOW.minusMinutes(1));
            return 1;
        });
        when(runs.selectById(9L)).thenAnswer(invocation -> run);
        when(runs.selectList(any())).thenAnswer(invocation -> List.of(run));
        when(runs.selectOne(any())).thenAnswer(invocation -> run);
        when(runs.updateById(any(TaskRun.class))).thenReturn(1);
        when(tasks.update(any())).thenReturn(1);
    }

    @Test
    void sameTableWorkflowAndBackfillWaitForOutstandingChecksWithoutStartingAnAttempt() {
        when(writeGuard.tryAcquire(task)).thenReturn(null);
        when(writeGuard.checking(task)).thenReturn(true);
        assertNull(service.reserve(1L, false, true));
        assertNull(service.reserve(1L, false, false, NOW.toLocalDate(), 23L));
        assertThrows(BusinessException.class, () -> service.start(1L, false));
        verifyNoInteractions(runs, jobs, worker);
    }

    @Test
    void blocksCompetingManualWriteAndReportsScheduledConflictWithoutDispatch() {
        when(writeGuard.tryAcquire(task)).thenReturn(null);
        var error = assertThrows(BusinessException.class, () -> service.start(1L, false));
        assertTrue(error.getMessage().contains("目标表"));
        task.setId(1L);
        task.setNextRunTime(NOW);
        task.setEnabled(true);
        task.setCron("0 0 3 * * *");
        when(tasks.selectList(any())).thenReturn(List.of(task));
        scheduler.triggerDueTasks();
        verify(alerts).checkSchedule(eq(task), any(), eq(true));
        verify(tasks).update(any());
        verifyNoInteractions(runs, jobs, worker);
    }

    @Test
    void capturesOriginalScheduleAndVersionBeforeAdvancingTheClock() {
        task.setNextRunTime(NOW);
        task.setEnabled(true);
        task.setCron("0 0 3 * * *");
        when(jobs.build(task, false)).thenReturn(new JobFactory.Plan(Map.of(), "12", "18", List.of()));
        Dispatch dispatch = transaction.execute(tx -> service.reserve(1L, true, false));
        assertEquals(NOW, run.getPlannedTime());
        assertEquals(NOW.toLocalDate().minusDays(1), run.getBusinessDate());
        assertEquals(3, run.getConfigVersion());
        assertEquals("12", run.getLowerBound());
        assertEquals("18", run.getUpperBound());
        service.abandonDispatch(dispatch);
    }

    @Test
    void protectsReservedInstanceUntilSubmissionAndAcceptsCounterOnlyChanges() {
        Dispatch dispatch = transaction.execute(tx -> service.reserve(1L, false, true));
        service.reconcile(NOW);
        verifyNoInteractions(worker);
        when(worker.submit(9L, Map.of(), 60)).thenAnswer(invocation -> {
            service.reconcile(NOW.plusSeconds(30));
            return new Snapshot(9L, "RUNNING", "", 0, 0, 0, "执行中", null);
        });
        service.dispatch(dispatch);
        verify(worker, never()).get(9L);
        when(worker.get(9L)).thenReturn(new Snapshot(9L, "RUNNING", "", 3, 0, 0, "执行中", null));
        service.reconcile(NOW.plusMinutes(1));
        assertEquals(3L, run.getReadCount());
        verifyNoInteractions(tasks);
    }

    @Test
    void cancellationBeforeSubmitNeverStartsWorkerOrCommitsWatermark() {
        Dispatch dispatch = transaction.execute(tx -> service.reserve(1L, false, true));
        assertEquals("CANCELLED", service.cancel(9L).getStatus());
        assertEquals("CANCELLED", service.dispatch(dispatch).getStatus());
        assertEquals("CANCELLED", service.cancel(9L).getStatus());
        verifyNoInteractions(worker, tasks);
    }

    @Test
    void cancellationArrivingAtWorkerBeforeSubmitIsRetriedAfterDelivery() throws Exception {
        CountDownLatch submitting = new CountDownLatch(1);
        CountDownLatch firstCancel = new CountDownLatch(1);
        when(worker.submit(9L, Map.of(), 60)).thenAnswer(invocation -> {
            submitting.countDown();
            assertTrue(firstCancel.await(5, TimeUnit.SECONDS));
            return new Snapshot(9L, "QUEUED", "", 0, 0, 0, "已提交", null);
        });
        when(worker.cancel(9L)).thenAnswer(invocation -> {
            firstCancel.countDown();
            throw notFound();
        }).thenReturn(new Snapshot(9L, "CANCELLED", "", 0, 0, 0, "已取消", null));
        try (var executor = new SimpleAsyncTaskExecutor("test-submit-run-")) {
            var start = executor.submit(() -> service.start(1L, false));
            assertTrue(submitting.await(5, TimeUnit.SECONDS));
            assertEquals("CANCELLED", service.cancel(9L).getStatus());
            start.get(5, TimeUnit.SECONDS);
        }
        verifyNoInteractions(tasks);
    }

    @Test
    void rollbackReleasesReservation() {
        transaction.executeWithoutResult(tx -> {
            service.reserve(1L, false, true);
            tx.setRollbackOnly();
        });
        // 模拟恢复时从数据库重新读到同一编号的活动实例。
        when(worker.get(9L)).thenReturn(Snapshot.failure(9L, "已终止", "ENGINE_FAILURE"));
        service.reconcile(NOW);
        verify(worker).get(9L);
        assertEquals("FAILED", run.getStatus());
    }

    @Test
    void unknownResponseAndTransientNotFoundDoNotReleaseTaskOrAdvanceWatermark() {
        when(worker.submit(9L, Map.of(), 60)).thenThrow(new HttpServerErrorException(HttpStatus.BAD_GATEWAY));
        service.start(1L, false);
        when(worker.get(9L)).thenThrow(notFound())
                .thenReturn(new Snapshot(9L, "SUCCEEDED", "", 4, 4, 0, "完成", null));
        service.reconcile(NOW);
        assertEquals("QUEUED", run.getStatus());
        assertNull(run.getEndTime());
        verifyNoInteractions(tasks);
        service.reconcile(NOW.plusSeconds(1));
        service.reconcile(NOW.plusSeconds(2));
        assertEquals("SUCCEEDED", run.getStatus());
        verify(tasks).update(any());
    }

    @Test
    void missingExecutionRetainsOwnershipUntilExplicitConfirmation() {
        Dispatch dispatch = transaction.execute(tx -> service.reserve(1L, false, true));
        service.abandonDispatch(dispatch);
        run.setLog("最后一次进度");
        run.setReadCount(11L);
        assertThrows(BusinessException.class, () -> service.confirmStopped(9L));
        when(worker.get(9L)).thenThrow(notFound());
        service.reconcile(NOW);
        service.reconcile(NOW.plusSeconds(11));
        assertEquals("QUEUED", run.getStatus());
        service.reconcile(NOW.plusSeconds(12));
        assertEquals("UNKNOWN", run.getStatus());
        assertEquals(11L, run.getReadCount());
        assertNull(run.getEndTime());
        assertNull(run.getNextRetryTime());
        assertEquals("UNKNOWN", service.cancel(9L).getStatus());
        service.retry(9L);
        assertEquals("UNKNOWN", run.getStatus());
        assertEquals("FAILED", service.confirmStopped(9L).getStatus());
        assertTrue(run.getLog().contains("最后一次进度"));
        assertTrue(run.getLog().contains("待核对"));
        assertTrue(run.getLog().contains("人工确认"));
        assertThrows(BusinessException.class, () -> service.confirmStopped(9L));
        verify(alerts).taskFinished(run, null);
        verify(worker, never()).cancel(9L);
        verify(quality, never()).schedule(any());
        verifyNoInteractions(tasks);
    }

    @Test
    void connectionLossDoesNotReleaseOwnershipAndLateResultsAreIgnoredAfterConfirmation() {
        when(worker.submit(9L, Map.of(), 60)).thenThrow(new ResourceAccessException("connection lost"));
        service.start(1L, false);
        when(worker.get(9L)).thenThrow(notFound())
                .thenThrow(new ResourceAccessException("connection lost"))
                .thenThrow(notFound())
                .thenThrow(new HttpServerErrorException(HttpStatus.BAD_GATEWAY))
                .thenThrow(notFound()).thenThrow(notFound())
                .thenReturn(new Snapshot(9L, "SUCCEEDED", "", 4, 4, 0, "完成", null));
        service.reconcile(NOW);
        service.reconcile(NOW.plusSeconds(20));
        service.reconcile(NOW.plusSeconds(40));
        assertEquals("QUEUED", run.getStatus());
        service.reconcile(NOW.plusMinutes(1));
        service.reconcile(NOW.plusMinutes(2));
        assertEquals("QUEUED", run.getStatus());
        service.reconcile(NOW.plusMinutes(3));
        service.confirmStopped(9L);
        service.reconcile(NOW.plusMinutes(4));
        assertEquals("FAILED", run.getStatus());
        verifyNoInteractions(tasks);
    }

    private void enableRetry() {
        task.setWriteMode("update");
        task.setRetryCount(1);
        task.setRetryIntervalSeconds(5);
        when(tasks.selectById(1L)).thenReturn(task);
        when(worker.submit(9L, Map.of(), 60)).thenReturn(Snapshot.failure(9L, "超时终止", "TIMEOUT"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"AUTHENTICATION", "CONSTRAINT", "CONFIGURATION", "DIRTY_DATA", "ENGINE_FAILURE", "NEW"})
    void ignoresDisplayMessageWhenErrorIsPermanentOrUnrecognized(String code) {
        enableRetry();
        when(worker.submit(9L, Map.of(), 60)).thenReturn(Snapshot.failure(9L, "DataX 执行超时，进程已终止", code));
        assertEquals("FAILED", service.start(1L, false).getStatus());
        assertNull(run.getNextRetryTime());
        verify(alerts).taskFinished(run, code);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONNECTION", "QUEUE_FULL", "TIMEOUT"})
    void retriesOnlyTransientErrorsForReplayableTasks(String code) {
        enableRetry();
        when(worker.submit(9L, Map.of(), 60)).thenReturn(Snapshot.failure(9L, "失败", code));
        assertEquals("RETRY_WAIT", service.start(1L, false).getStatus());
        verifyNoInteractions(alerts);
    }

    @Test
    void neverRetriesAppendWrites() {
        enableRetry();
        task.setWriteMode("insert");
        assertEquals("FAILED", service.start(1L, false).getStatus());
        verify(alerts).taskFinished(run, "TIMEOUT");
    }

    @Test
    void replayUsesNewWorkerIdAndCommitsOnlyAfterSuccess() {
        enableRetry();
        when(jobs.build(task, false)).thenReturn(new JobFactory.Plan(Map.of(), "12", "18", List.of()));
        service.start(1L, false);
        assertEquals("RETRY_WAIT", run.getStatus());
        assertNull(run.getEndTime());
        verify(tasks, never()).update(any());
        run.setNextRetryTime(LocalDateTime.now(SchedulingSql.ZONE).minusSeconds(1));
        long second = (1L << 60) + 36;
        when(worker.submit(second, Map.of(), 60))
                .thenReturn(new Snapshot(second, "SUCCEEDED", "完成", 3, 3, 0, "完成", null));
        scheduler.retryDueTasks();
        verify(writeGuard).tryAcquire(task);
        assertEquals("12", task.getWatermark());
        assertEquals(3, run.getConfigVersion());
        verify(versions).forRun(task);
        assertEquals("18", task.getWindowUpper());
        assertEquals(2, run.getAttempt());
        assertEquals("SUCCEEDED", run.getStatus());
        assertNull(run.getNextRetryTime());
        assertTrue(run.getLog().contains("超时"));
        verify(tasks).update(any());
    }

    @Test
    void cancelWhileWaitingPreventsFutureAttempts() {
        enableRetry();
        service.start(1L, false);
        assertEquals("CANCELLED", service.cancel(9L).getStatus());
        assertNull(run.getNextRetryTime());
        scheduler.retryDueTasks();
        assertEquals(1, run.getAttempt());
        verify(worker, never()).cancel(9L);
    }

    @Test
    void backfillsNeverAdvanceTheLiveWatermark() {
        var date = NOW.toLocalDate();
        when(worker.submit(9L, Map.of(), 60)).thenReturn(new Snapshot(9L, "SUCCEEDED", "", 4, 4, 0, "完成", null));
        Dispatch dispatch = transaction.execute(tx -> service.reserve(1L, false, true, date, 21L));
        service.dispatch(dispatch);
        assertEquals(date, task.getBusinessDate());
        assertNull(run.getPlannedTime());
        assertTrue(task.getBackfill());
        assertEquals(21L, run.getBackfillId());
        assertEquals("SUCCEEDED", run.getStatus());
        verify(tasks, never()).update(any());
    }

    @Test
    void dirtySuccessfulExitDoesNotAdvanceOrRetry() {
        enableRetry();
        when(worker.submit(9L, Map.of(), 60)).thenReturn(new Snapshot(9L,
                "SUCCEEDED", "日志", 3, 2, 1, "退出码 0", null));
        assertEquals("FAILED", service.start(1L, false).getStatus());
        assertEquals(1L, run.getErrorCount());
        assertNull(run.getNextRetryTime());
        verify(tasks, never()).update(any());
        verify(quality, never()).schedule(any());
        verify(alerts).taskFinished(run, "DIRTY_DATA");
        verify(worker).acknowledge(9L);
    }

    @Test
    void commitFailureLeavesWorkerResultAvailable() {
        when(worker.submit(9L, Map.of(), 60)).thenReturn(new Snapshot(9L,
                "SUCCEEDED", "日志", 3, 3, 0, "完成", null));
        when(runs.updateById(any(TaskRun.class))).thenReturn(0);
        assertThrows(BusinessException.class, () -> service.start(1L, false));
        verify(worker, never()).acknowledge(9L);
    }

    @Test
    void dirtyRowsMustNotBeRetried() {
        enableRetry();
        when(worker.submit(9L, Map.of(), 60)).thenReturn(new Snapshot(9L,
                "FAILED", "", 3, 0, 1, "DataX 退出码 1", "CONNECTION"));
        assertEquals("FAILED", service.start(1L, false).getStatus());
        assertNull(run.getNextRetryTime());
    }

    @Test
    void retryOnlyChecksQualityAndAlertsOnFinalTransition() {
        enableRetry();
        service.start(1L, false);
        verifyNoInteractions(alerts);
        verify(quality, never()).schedule(any());
        run.setNextRetryTime(LocalDateTime.now(SchedulingSql.ZONE).minusSeconds(1));
        long second = (1L << 60) + 36;
        when(worker.submit(second, Map.of(), 60))
                .thenReturn(new Snapshot(second, "SUCCEEDED", "完成", 1, 1, 0, "完成", null));
        scheduler.retryDueTasks();
        when(worker.get(second)).thenReturn(new Snapshot(second, "SUCCEEDED", "", 1, 1, 0, "完成", null));
        service.reconcile(NOW);
        verify(quality).schedule(run);
        verify(worker).acknowledge(9L);
        verify(worker).acknowledge(second);
        verify(quality).snapshot(task);
        verify(alerts).taskFinished(run, null);
    }

    @Test
    void preflightFailureProducesAlertButNoQualityCheck() {
        when(jobs.build(task, false)).thenThrow(new BusinessException("缺少映射"));
        assertEquals("FAILED", service.start(1L, false).getStatus());
        verify(alerts).taskFinished(run, null);
        verifyNoInteractions(worker);
        verify(quality, never()).schedule(any());
    }

    private static HttpClientErrorException notFound() {
        return HttpClientErrorException.create(HttpStatus.NOT_FOUND, "", HttpHeaders.EMPTY, null, null);
    }
}
