package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.ScheduleService.Batch;
import com.ndicsh.datax.api.service.ScheduleService.Item;
import com.ndicsh.datax.api.service.ScheduleService.Outcome;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class ScheduleServiceTest {
    private final TaskService tasks = mock(TaskService.class);
    private final VersionStore versions = mock(VersionStore.class);
    private final ScheduleService schedules = new ScheduleService(tasks, versions);

    @Test
    void previewUsesTheSameCronAndBusinessDateAsScheduledRuns() {
        var now = LocalDateTime.of(2026, 12, 31, 23, 59);
        var times = ScheduleService.preview("0 0 0 * * *", now);
        assertThat(times).hasSize(5);
        assertThat(times.getFirst().time()).isEqualTo(LocalDateTime.of(2027, 1, 1, 0, 0));
        assertThat(times.getFirst().businessDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(times.getLast().businessDate()).isEqualTo(LocalDate.of(2027, 1, 4));
        assertThatThrownBy(() -> ScheduleService.preview("0 0 * * *", now)).hasMessageContaining("六段");
    }

    @Test
    void enablingValidatesEachTaskIndependentlyAndPreservesOrder() {
        var good = task(1L);
        var bad = task(2L);
        var missing = task(3L);
        missing.setCron("");
        doThrow(new BusinessException("阻断项")).when(tasks).requireRunnable(bad);
        doThrow(new BusinessException("版本过期")).when(tasks).changeSchedule(1L, 4L, 2, true);
        task(4L);
        var batch = new Batch(1L, true, List.of(new Item(2L, 1), new Item(1L, 1), new Item(3L, 1), new Item(4L, 2)));
        assertThat(schedules.change(batch)).containsExactly(new Outcome(2L, false, "阻断项"),
                new Outcome(1L, true, "已启用"), new Outcome(3L, false, "请先填写 Cron"), new Outcome(4L, false, "版本过期"));
        verify(tasks).requireRunnable(good);
        verify(tasks, never()).changeSchedule(1L, 2L, 1, true);
        verify(tasks, never()).changeSchedule(1L, 3L, 1, true);
    }

    @Test
    void disablingDoesNotRequireRemoteConnectivityAndDuplicatesAreRejectedUpFront() {
        var item = new Item(5L, 2);
        assertThatThrownBy(() -> schedules.change(new Batch(1L, false, List.of(item, item))))
                .hasMessageContaining("重复");
        assertThat(schedules.change(new Batch(1L, false, List.of(item))))
                .containsExactly(new Outcome(5L, true, "已停用"));
        verify(tasks).changeSchedule(1L, 5L, 2, false);
        verifyNoMoreInteractions(tasks);
    }

    private SyncTask task(long id) {
        var task = new SyncTask();
        task.setId(id);
        task.setProjectId(1L);
        task.setCron("0 0 3 * * *");
        when(tasks.find(id)).thenReturn(task);
        return task;
    }
}
