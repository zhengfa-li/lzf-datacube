package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.AlertMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.YearMonth;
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
    void calendarCountsEachRunOnceAndMeasuresOnlySuccessOrFailure() {
        var days = OperationsService.calendar(YearMonth.of(2024, 2), List.of(
                run("SUCCEEDED", 5), run("FAILED", 15), run("CANCELLED", 100), run("RETRY_WAIT", 0)));
        assertEquals(29, days.size());
        assertEquals(0, days.get(27).total());
        var last = days.get(28);
        assertEquals(4, last.total());
        assertEquals(1, last.running());
        assertEquals(1, last.cancelled());
        assertEquals(1, last.failed());
        assertEquals(1, last.succeeded());
        assertEquals(10.0, last.averageSeconds());
    }

    @Test
    void invalidMonthIsRejected() {
        assertThrows(BusinessException.class, () -> OperationsService.parseMonth("2024-13"));
        assertThrows(BusinessException.class, () -> OperationsService.parseMonth("2024-02-01"));
    }

    @Test
    void terminalOutcomesAreDistinct() {
        assertNull(AlertService.taskKind(run("CANCELLED", 5)));
        assertNull(AlertService.taskKind(run("RETRY_WAIT", 5)));
        var row = run("SUCCEEDED", 5);
        assertEquals("EMPTY", AlertService.taskKind(row));
        row.setReadCount(1L);
        assertNull(AlertService.taskKind(row));
        row.setStatus("FAILED");
        assertEquals("FAILED", AlertService.taskKind(row));
        row.setMessage("DataX 执行超时，进程已终止");
        assertEquals("TIMEOUT", AlertService.taskKind(row));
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
