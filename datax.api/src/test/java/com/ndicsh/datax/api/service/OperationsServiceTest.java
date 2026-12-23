package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.dto.RunDay;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OperationsServiceTest {
    @BeforeAll
    static void init() {
        new MybatisConfiguration().addMapper(AlertMapper.class);
    }

    private TaskRun run(String status, long seconds) {
        TaskRun run = new TaskRun();
        run.setStartTime(LocalDateTime.of(2024, 2, 29, 23, 59, 59));
        run.setEndTime(run.getStartTime().plusSeconds(seconds));
        run.setStatus(status);
        run.setReadCount(0L);
        return run;
    }

    @Test
    void calendarFillsGapsAndKeepsDatabaseTotalsForLeapMonth() {
        TaskRunMapper mapper = mock(TaskRunMapper.class);
        var service = new OperationsService(mapper, null, mock(AlertMapper.class));
        LocalDate day = LocalDate.of(2024, 2, 29);
        RunDay row = new RunDay(day, 302, 299, 1, 1, 1, 10.0);
        when(mapper.selectDays(1L, day.withDayOfMonth(1).atStartOfDay(), day.plusDays(1).atStartOfDay()))
                .thenReturn(List.of(row));
        var days = service.report(1L, "2024-02", true).days();
        assertEquals(29, days.size());
        assertEquals(RunDay.empty(day.minusDays(1)), days.get(27));
        assertEquals(row, days.getLast());
    }

    @Test
    void trendsIncludeSevenBusinessDaysAndAreIndependentOfRecentRunLimit() {
        TaskRunMapper mapper = mock(TaskRunMapper.class);
        var service = new OperationsService(mapper, null, null);
        LocalDate today = LocalDate.now(SchedulingSql.ZONE);
        RunDay row = new RunDay(today, 280, 260, 20, 0, 0, 1);
        when(mapper.selectDays(2L, today.minusDays(6).atStartOfDay(), today.plusDays(1).atStartOfDay()))
                .thenReturn(List.of(row));
        var days = service.trends(2L);
        assertEquals(7, days.size());
        assertEquals(today.minusDays(6), days.getFirst().date());
        assertEquals(row, days.getLast());
    }

    @Test
    void invalidMonthIsRejected() {
        assertThrows(BusinessException.class, () -> OperationsService.parseMonth("2024-13"));
        assertThrows(BusinessException.class, () -> OperationsService.parseMonth("2024-02-01"));
    }

    @Test
    void terminalOutcomesAreDistinct() {
        assertNull(AlertService.taskKind(run("CANCELLED", 5), null));
        assertNull(AlertService.taskKind(run("RETRY_WAIT", 5), null));
        assertEquals("UNKNOWN", AlertService.taskKind(run("UNKNOWN", 5), null));
        var row = run("SUCCEEDED", 5);
        assertEquals("EMPTY", AlertService.taskKind(row, null));
        row.setReadCount(1L);
        assertNull(AlertService.taskKind(row, null));
        row.setStatus("FAILED");
        row.setMessage("DataX 执行超时，进程已终止");
        assertEquals("FAILED", AlertService.taskKind(row, null));
        row.setMessage("进程终止");
        assertEquals("TIMEOUT", AlertService.taskKind(row, "TIMEOUT"));
    }

    @Test
    void handlingIsIdempotentAndRejectsMissingAlerts() {
        AlertMapper mapper = mock(AlertMapper.class);
        AlertService service = new AlertService(mapper);
        Alert item = new Alert();
        item.setHandled(false);
        Alert saved = new Alert();
        saved.setHandled(true);
        saved.setHandledTime(LocalDateTime.of(2026, 12, 13, 1, 23, 47, 115_000_000));
        when(mapper.selectOne(any())).thenReturn(item, saved, null);
        when(mapper.selectById(4L)).thenReturn(saved);
        when(mapper.updateById(any(Alert.class))).thenReturn(1);
        var first = service.handle(2L, 4L).getHandledTime();
        assertEquals(saved.getHandledTime(), first);
        assertEquals(first, service.handle(2L, 4L).getHandledTime());
        verify(mapper).updateById(item);
        assertThrows(BusinessException.class, () -> service.handle(3L, 4L));
    }
}
