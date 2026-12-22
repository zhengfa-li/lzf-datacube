package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SchedulingTest {
    private final SyncTask task = new SyncTask();
    private final Source source = new Source();

    @Test
    void dateVariablesAreIndependentOfWallClockAndHandleLeapDays() {
        String sql = "SELECT ${bizdate}, '${next_day}', ${month_start}, ${today} FROM orders";
        assertEquals("SELECT '2024-02-29', '2024-03-01', '2024-02-01', '2024-03-01' FROM orders",
                SchedulingSql.expand(sql, LocalDate.of(2024, 2, 29)));
        assertThrows(BusinessException.class, () -> SchedulingSql.expand("SELECT ${anything} FROM orders", null));
        assertThrows(BusinessException.class, () -> SchedulingSql.expand("SELECT ${bizdate FROM orders", null));
        assertThrows(BusinessException.class, () -> SchedulingSql.expand("SELECT a${bizdate} FROM orders", null));
    }

    @Test
    void strictTimestampAndDateValidation() {
        assertEquals("2024-02-29 00:00:00", TimeWindow.normalize("2024-02-29"));
        assertThrows(BusinessException.class, () -> TimeWindow.normalize("2023-02-29"));
        assertThrows(BusinessException.class, () -> TimeWindow.normalize("2024-02-29 24:00:00"));
        assertThrows(BusinessException.class, () -> TimeWindow.normalize("2024-02-29 00:00:00' OR 1=1"));
        task.setWatermark("2024-02-29 01:00:00");
        assertThrows(BusinessException.class, () -> filter("date"));
        assertThrows(BusinessException.class, () -> filter("timestamp with time zone"));
        assertThrows(BusinessException.class, () -> filter("varchar(20)"));
    }

    @Test
    void backfillIgnoresLivePositionAndKeepsValidityFilter() {
        source.setDbType("POSTGRESQL");
        task.setLookbackMinutes(5);
        task.setDelayMinutes(2);
        task.setBackfill(true);
        task.setWatermark("2025-01-01 00:00:00");
        task.setBusinessDate(LocalDate.of(2024, 2, 29));
        assertEquals("\"valid\" IS TRUE AND \"created\" >= '2024-02-29 00:00:00' AND \"created\" < '2024-03-01 00:00:00'",
                filter("timestamp(3) without time zone"));
        assertEquals("2025-01-01 00:00:00", task.getWatermark());
        assertEquals("2024-02-29 00:00:00", TimeWindow.lower(task));
        assertEquals("2024-03-01 00:00:00", TimeWindow.upper(task));
    }

    @Test
    void retryFreezesTimestampRange() {
        source.setDbType("MYSQL");
        task.setLookbackMinutes(5);
        task.setDelayMinutes(2);
        task.setWatermark("2025-01-01 00:00:00");
        task.setWindowUpper("2025-01-02 01:02:03");
        assertEquals("`created` >= '2025-01-01 00:00:00' AND `created` < '2025-01-02 01:02:03'", filter("datetime(6)"));
        task.setWindowUpper("2024-12-31");
        assertThrows(BusinessException.class, () -> filter("datetime"));
    }

    @Test
    void delayedWindowLooksBackOnceAndKeepsOriginalCursor() {
        source.setDbType("MYSQL");
        task.setWatermarkColumn("created");
        task.setWatermark("2026-12-01 10:00:00");
        task.setDelayMinutes(2);
        task.setLookbackMinutes(5);
        var columns = List.of(new MetadataService.Column("created", "datetime", false, false, ""));
        LocalDateTime now = LocalDateTime.parse("2026-12-01T11:00:00.987");
        String where = TimeWindow.filter(task, source, columns, "", now);
        assertEquals("`created` >= '2026-12-01 09:55:00' AND `created` < '2026-12-01 10:58:00'", where);
        assertEquals("2026-12-01 09:55:00", TimeWindow.lower(task));
        assertEquals("2026-12-01 10:58:00", TimeWindow.upper(task));
        assertEquals("2026-12-01 10:00:00", task.getWatermark());
        assertEquals(where, TimeWindow.filter(task, source, columns, "", now.plusHours(2)));
    }

    @Test
    void increasingDelayCannotMoveCursorBackwardOrReadAhead() {
        task.setWatermarkColumn("created");
        task.setWatermark("2026-12-01 10:00:00");
        task.setDelayMinutes(10);
        task.setLookbackMinutes(5);
        var columns = List.of(new MetadataService.Column("created", "timestamp", false, false, ""));
        TimeWindow.filter(task, source, columns, "", LocalDateTime.parse("2026-12-01T10:03:00"));
        assertEquals(task.getWatermark(), TimeWindow.lower(task));
        assertEquals(task.getWatermark(), TimeWindow.upper(task));
    }

    @Test
    void minuteOffsetsRequireTimestampAndValidRange() {
        task.setWatermark("2025-01-01");
        task.setDelayMinutes(2);
        assertThrows(BusinessException.class, () -> filter("date"));
        task.setLookbackMinutes(5);
        task.setWatermark("1000-01-01");
        assertThrows(BusinessException.class, () -> filter("timestamp"));
    }

    private String filter(String type) {
        task.setWatermarkColumn("created");
        return TimeWindow.filter(task, source, List.of(new MetadataService.Column("created", type, false, false, "")),
                source.postgres() ? "\"valid\" IS TRUE" : "");
    }
}
