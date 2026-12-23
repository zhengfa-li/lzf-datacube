package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QualityRecoveryTest {
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final QualityService quality = mock(QualityService.class);
    private final AlertService alerts = mock(AlertService.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final TargetWriteGuard guard = mock(TargetWriteGuard.class);
    private final QualityRecovery recovery = new QualityRecovery(runs, quality, alerts, mock(TaskService.class),
            guard, transactions);

    @BeforeEach
    void setup() {
        new MybatisConfiguration().addMapper(TaskRunMapper.class);
        doAnswer(call -> {
            Consumer<?> action = call.getArgument(0);
            action.accept(null);
            return null;
        }).when(transactions).executeWithoutResult(any());
    }

    @AfterEach
    void stop() {
        recovery.stop();
    }

    @Test
    void resumesFromLastIdAndChecksForNewerWritesAcrossTasks() {
        TaskRun legacy = run(6);
        legacy.setQualityDeadline(null);
        when(guard.tryAcquire(any())).thenReturn("table");
        when(runs.selectMissingQuality(eq(0L), any(LocalDateTime.class))).thenReturn(List.of(run(3), legacy));
        when(runs.selectMissingQuality(eq(6L), any(LocalDateTime.class))).thenReturn(List.of(run(10)));
        when(runs.hasNewerWrite(3L, 2L, "table")).thenReturn(true);
        when(runs.update(any())).thenReturn(1);
        recovery.recover();
        verify(alerts).raise(eq(1L), eq("QUALITY"), eq("TASK"), eq(2L), eq(3L), eq("同步"), contains("后续运行"));
        verify(guard).tryAcquire(any());
        verify(runs).hasNewerWrite(6L, 2L, "table");
        verify(runs).selectMissingQuality(eq(10L), any(LocalDateTime.class));
    }

    @Test
    void doesNotChangeHistoricalTargetToMatchNewConfiguration() {
        TaskRun legacy = run(1);
        legacy.setQualityDeadline(null);
        when(runs.selectMissingQuality(eq(0L), any(LocalDateTime.class))).thenReturn(List.of(legacy));
        when(guard.tryAcquire(any())).thenReturn("other");
        when(runs.update(any())).thenReturn(1);
        recovery.recover();
        verify(alerts).raise(eq(1L), eq("QUALITY"), eq("TASK"), eq(2L), eq(1L), eq("同步"), contains("目标表已变化"));
        verify(runs, never()).hasNewerWrite(1L, 2L, "other");
    }

    @Test
    void retriesFailedTimeoutCleanupWhileAllowingLaterChecks() {
        TaskRun overdue = run(1);
        overdue.setQualityDeadline(LocalDateTime.now(SchedulingSql.ZONE).minusSeconds(1));
        when(runs.selectList(any())).thenReturn(List.of(overdue, run(2))).thenReturn(List.of(overdue));
        doThrow(new BusinessException("保存告警失败")).doNothing().when(quality).failPending(overdue, "自动检测超时");
        recovery.scan();
        verify(quality, timeout(2000)).afterSuccess(2L);
        recovery.scan();
        verify(quality, times(2)).failPending(overdue, "自动检测超时");
        verify(quality, never()).afterSuccess(1L);
    }

    @Test
    void expiresOverdueRunsAndContinuesAfterCheckFailure() {
        TaskRun expired = run(1);
        expired.setQualityDeadline(LocalDateTime.now(SchedulingSql.ZONE).minusSeconds(1));
        TaskRun broken = run(2);
        doThrow(new BusinessException("快照失效")).when(quality).afterSuccess(2L);
        when(runs.selectList(any())).thenReturn(List.of(expired, broken, run(3)));
        recovery.scan();
        verify(quality, never()).afterSuccess(1L);
        verify(quality).failPending(expired, "自动检测超时");
        verify(quality, timeout(2000)).failPending(broken, "自动检测异常");
        verify(quality, timeout(2000)).afterSuccess(3L);
    }

    private static TaskRun run(long id) {
        TaskRun run = new TaskRun();
        run.setProjectId(1L);
        run.setTaskId(2L);
        run.setTaskName("同步");
        run.setTargetKey("table");
        run.setQualityDeadline(LocalDateTime.now(SchedulingSql.ZONE).plusSeconds(60));
        run.setId(id);
        return run;
    }
}
