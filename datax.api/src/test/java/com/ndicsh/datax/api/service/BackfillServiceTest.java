package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.BackfillMapper;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BackfillServiceTest {
    private static final LocalDate DAY = LocalDate.of(2025, 1, 3);
    private final BackfillMapper batches = mock(BackfillMapper.class);
    private final TaskService tasks = mock(TaskService.class);
    private final RunService runs = mock(RunService.class);
    private final TaskRunMapper taskRuns = mock(TaskRunMapper.class);
    private final JobFactory jobs = mock(JobFactory.class);
    private final QualityService quality = mock(QualityService.class);
    private final QualityResultMapper results = mock(QualityResultMapper.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final WorkflowRecheck rechecks = new WorkflowRecheck(tasks, taskRuns, mock(QualityRuleMapper.class),
            results, quality);
    private final BackfillService service = new BackfillService(batches, tasks, runs, jobs, mock(WorkflowService.class),
            mock(WorkflowStore.class), mock(CatalogService.class), new TransactionTemplate(manager),
            quality, rechecks, taskRuns);

    private final Backfill batch = new Backfill();
    private final SyncTask task = new SyncTask();
    private final TaskRun run = new TaskRun();
    private final QualityRule rule = new QualityRule();
    private Backfill next;

    @BeforeAll
    static void mappings() {
        var configuration = new MybatisConfiguration();
        configuration.addMapper(BackfillMapper.class);
        configuration.addMapper(TaskRunMapper.class);
    }

    @BeforeEach
    void setup() {
        batch.setId(8L);
        batch.setStatus("RUNNING");
        batch.setProjectId(1L);
        batch.setTaskId(5L);
        batch.setTaskIds(",5,");
        batch.setCurrentRunId(64L);
        batch.setStartDate(DAY);
        batch.setCurrentDate(DAY);
        batch.setEndDate(DAY.plusDays(2));
        batch.setCompletedDays(0);
        run.setProjectId(1L);
        run.setId(64L);
        run.setTaskId(5L);
        run.setStatus("SUCCEEDED");
        run.setEndTime(LocalDateTime.now());
        run.setBusinessDate(DAY);
        run.setTriggerType("BACKFILL");
        run.setBackfillId(8L);
        run.setQualitySnapshot("frozen");
        task.setId(5L);
        task.setProjectId(1L);
        task.setSyncMode("TIME");
        task.setWriteMode("update");
        task.setWatermark("2025-12-01 00:00:00");
        when(batches.selectById(8L)).thenReturn(batch);
        when(batches.selectOne(any())).thenReturn(batch);
        when(batches.selectList(any())).thenReturn(List.of(batch));
        when(batches.updateById(batch)).thenReturn(1);
        when(batches.insert(any(Backfill.class))).thenAnswer(call -> {
            next = call.getArgument(0);
            next.setId(9L);
            return 1;
        });
        when(batches.selectById(9L)).thenAnswer(call -> next);
        when(tasks.lock(5L)).thenReturn(task);
        when(tasks.find(5L)).thenReturn(task);
        when(runs.find(64L)).thenReturn(run);
        when(quality.frozen(task, run, true)).thenReturn(List.of(rule));
        when(results.insert(any(QualityResult.class))).thenReturn(1);
    }

    @Test
    void waitsForStrongRulesThenAdvancesOnlyOneDay() {
        when(quality.gate(run, 5L)).thenReturn(QualityService.Gate.PENDING, QualityService.Gate.PASSED);
        service.advance();
        assertThat(batch.getMessage()).contains("等待");
        assertThat(batch.getCurrentDate()).isEqualTo(DAY);
        assertThat(batch.getCompletedDays()).isZero();
        service.advance();
        assertThat(batch.getStatus()).isEqualTo("QUEUED");
        assertThat(batch.getCurrentRunId()).isNull();
        assertThat(batch.getCompletedDays()).isOne();
        assertThat(batch.getCurrentDate()).isEqualTo(DAY.plusDays(1));
    }

    @Test
    void timesOutWithNoAutomaticResultAndIdentifiesWrittenDayInHistory() {
        run.setEndTime(LocalDateTime.now().minusSeconds(61));
        when(quality.gate(run, 5L)).thenReturn(QualityService.Gate.PENDING);
        service.advance();
        assertThat(batch.getStatus()).isEqualTo("FAILED");
        assertThat(batch.getMessage()).contains("缺失");
        assertThat(batch.getCompletedDays()).isZero();
        when(batches.selectList(any())).thenReturn(List.of(batch)).thenReturn(List.of());
        when(taskRuns.selectList(any())).thenReturn(List.of(run));
        assertThat(service.list(1L, 5L, null)).singleElement().matches(Backfill::isQualityBlocked);
    }

    @Test
    void blockedDayCannotBeRewrittenByOrdinaryResume() {
        when(quality.gate(run, 5L)).thenReturn(QualityService.Gate.BLOCKED);
        service.advance();
        assertThat(batch.getStatus()).isEqualTo("FAILED");
        assertThat(batch.getCurrentDate()).isEqualTo(DAY);
        assertThat(batch.getCurrentRunId()).isEqualTo(64L);
        when(batches.selectOne(any())).thenReturn(batch, (Backfill) null);
        assertThatThrownBy(() -> service.resume(8L)).hasMessageContaining("重新校验");
        verify(batches, never()).insert(any(Backfill.class));
    }

    @Test
    void cancellationDoesNotWaitForThePendingCheck() {
        batch.setStatus("CANCELLING");
        service.advance();
        assertThat(batch.getStatus()).isEqualTo("CANCELLED");
        assertThat(batch.getCompletedDays()).isZero();
        verifyNoInteractions(quality);
    }

    @Test
    void normalDataxFailureStillResumesFromTheFailedDay() {
        run.setStatus("FAILED");
        service.advance();
        assertThat(batch.getStatus()).isEqualTo("FAILED");
        assertThatThrownBy(() -> service.recheck(8L)).hasMessageContaining("成功写入");
        when(batches.selectOne(any())).thenReturn(batch, (Backfill) null);
        assertThat(service.resume(8L).getStartDate()).isEqualTo(DAY);
        verifyNoInteractions(quality);
    }

    private QualityResult recheckResult(String status) {
        batch.setStatus("FAILED");
        QualityResult row = new QualityResult();
        row.setStatus(status);
        when(quality.evaluate(task, List.of(rule), null, DAY, run)).thenReturn(List.of(row));
        when(batches.selectOne(any())).thenReturn(batch, null, batch, new Backfill());
        return row;
    }

    @Test
    void failedRecheckCommitsAuditButDoesNotContinue() {
        QualityResult row = recheckResult("FAILED");
        assertThatThrownBy(() -> service.recheck(8L)).hasMessageContaining("复检未通过");
        verify(manager).commit(any());
        verify(results).insert(row);
        assertThat(row.getRecheckOfRunId()).isEqualTo(64L);
        assertThat(row.getRunId()).isNull();
        verify(batches, never()).insert(any(Backfill.class));
    }

    @Test
    void reusesFrozenRulesAndOnlyContinuesDatesAfterRecheckedDayOnce() {
        recheckResult("PASSED");
        var continued = service.recheck(8L);
        assertThat(continued.getStartDate()).isEqualTo(DAY.plusDays(1));
        assertThat(continued.getEndDate()).isEqualTo(DAY.plusDays(2));
        assertThat(continued.getResumeOfId()).isEqualTo(8L);
        assertThat(continued.getStatus()).isEqualTo("QUEUED");
        assertThat(task.getWatermark()).isEqualTo("2025-12-01 00:00:00");
        assertThat(batch.getStatus()).isEqualTo("FAILED");
        verify(quality, times(2)).frozen(task, run, true);
        assertThatThrownBy(() -> service.recheck(8L)).hasMessageContaining("已经续跑");
        verify(results).insert(any(QualityResult.class));
        verify(batches).insert(any(Backfill.class));
    }

    @Test
    void lastDayRecheckOnlyArchivesSuccessWithOriginalInstance() {
        batch.setEndDate(DAY);
        recheckResult("PASSED");
        Backfill done = service.recheck(8L);
        assertThat(done.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(done.getCurrentRunId()).isEqualTo(64L);
        assertThat(done.getCompletedDays()).isOne();
        assertThat(done.getTotalDays()).isOne();
        assertThat(done.getResumeOfId()).isEqualTo(batch.getId());
        assertThat(batch.getStatus()).isEqualTo("FAILED");
        verifyNoInteractions(jobs);
        verify(runs, never()).dispatch(any());
    }

    @Test
    void rejectsIncorrectDayAndConnectionChangesDuringRecheck() {
        recheckResult("PASSED");
        run.setBusinessDate(DAY.plusDays(1));
        assertThatThrownBy(() -> service.recheck(8L)).hasMessageContaining("业务日期");
        run.setBusinessDate(DAY);
        when(quality.frozen(task, run, true)).thenReturn(List.of(rule))
                .thenThrow(new BusinessException("地址已变化"));
        assertThatThrownBy(() -> service.recheck(8L)).hasMessageContaining("地址已变化");
        verify(results, never()).insert(any(QualityResult.class));
        verify(batches, never()).insert(any(Backfill.class));
    }
}
