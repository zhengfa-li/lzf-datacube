package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.mapper.AlertMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MissedScheduleTest {
    private static final LocalDateTime FRIDAY = LocalDateTime.of(2026, 12, 4, 2, 0);

    @Test
    void normalTriggerDoesNotAlertAndOverdueTriggerExcludesFirstDay() {
        String cron = "0 0 2 * * *";
        assertEquals(List.of(), MissedSchedule.windows(cron, FRIDAY, FRIDAY.plusSeconds(10), false));
        assertEquals(List.of(new MissedSchedule(FRIDAY.plusDays(1), FRIDAY.toLocalDate(),
                        FRIDAY.toLocalDate().plusDays(2))),
                MissedSchedule.windows(cron, FRIDAY, FRIDAY.plusDays(3), false));
    }

    @Test
    void busyWeekdayJobDoesNotIncludeUnscheduledDates() {
        var gaps = MissedSchedule.windows("0 0 2 * * MON-FRI", FRIDAY, FRIDAY.plusDays(4), true);
        assertEquals(2, gaps.size());
        assertEquals("2026-12-03", gaps.get(0).to().toString());
        assertEquals("2026-12-06", gaps.get(1).from().toString());
        assertEquals("2026-12-07", gaps.get(1).to().toString());
    }

    @Test
    void highFrequencyScheduleGroupsByDateAndSplitsAtBackfillLimit() {
        var gaps = MissedSchedule.windows("* * * * * *", FRIDAY, FRIDAY.plusDays(31), true);
        assertEquals(2, gaps.size());
        assertEquals(gaps.get(0).to().plusDays(1), gaps.get(1).from());
        assertEquals(gaps.get(0).from().plusDays(30), gaps.get(0).to());
    }

    @Test
    void duplicateOpenAlertsAreSuppressed() {
        new MybatisConfiguration().addMapper(AlertMapper.class);
        AlertMapper mapper = mock(AlertMapper.class);
        when(mapper.exists(any())).thenReturn(false, true);
        when(mapper.insert(any(Alert.class))).thenReturn(1);
        var service = new AlertService(mapper);
        SyncTask task = new SyncTask();
        task.setId(17L);
        task.setProjectId(8L);
        task.setName("计费");
        task.setNextRunTime(FRIDAY);
        task.setCron("0 0 2 * * *");
        service.checkSchedule(task, FRIDAY, true);
        service.checkSchedule(task, FRIDAY, true);
        var captor = ArgumentCaptor.forClass(Alert.class);
        verify(mapper).insert(captor.capture());
        assertEquals("MISSED", captor.getValue().getKind());
        assertEquals(FRIDAY.toLocalDate().minusDays(1), captor.getValue().getMissedFrom());
        assertEquals(0L, captor.getValue().getRunId());
    }

    @Test
    void backfillOnlyResumesUnfinishedDays() {
        var batch = new Backfill();
        var date = FRIDAY.toLocalDate();
        batch.setStartDate(date.minusDays(2));
        batch.setEndDate(date.plusDays(1));
        batch.setCurrentDate(date);
        assertEquals(date, BackfillService.resumeDate(batch, false));
        assertEquals(date.plusDays(1), BackfillService.resumeDate(batch, true));
        batch.setCurrentDate(batch.getEndDate());
        assertThrows(BusinessException.class, () -> BackfillService.resumeDate(batch, true));
    }
}
