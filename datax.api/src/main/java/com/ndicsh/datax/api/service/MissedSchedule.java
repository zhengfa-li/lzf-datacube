package com.ndicsh.datax.api.service;

import org.springframework.scheduling.support.CronExpression;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/** 漏调按业务日归并。跨日时跳过同一天内的其他触发点，保留 Cron 中的休息日。 */
record MissedSchedule(LocalDateTime first, LocalDate from, LocalDate to) {
    static List<MissedSchedule> windows(String expression, LocalDateTime due, LocalDateTime now,
                                        boolean firstSkipped) {
        CronExpression cron = CronExpression.parse(expression);
        LocalDateTime next = firstSkipped ? due : cron.next(due);
        List<MissedSchedule> windows = new ArrayList<>();
        while (next != null && !next.isAfter(now)) {
            LocalDateTime first = next;
            LocalDate start = next.toLocalDate();
            LocalDate end = start;
            // 补数据接口每次最多接受连续 31 天，不把周末等无调度的日期加进补跑范围。
            while (true) {
                next = cron.next(end.atTime(LocalTime.MAX));
                if (next == null || next.isAfter(now) || !next.toLocalDate().equals(end.plusDays(1))
                        || !next.toLocalDate().isBefore(start.plusDays(31))) {
                    break;
                }
                end = next.toLocalDate();
            }
            windows.add(new MissedSchedule(first, start.minusDays(1), end.minusDays(1)));
        }
        return windows;
    }
}
