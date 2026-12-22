package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.regex.Pattern;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 时间增量使用左闭右开区间，DATE 只同步已经结束的业务日。 */
final class TimeWindow {
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);
    static final Pattern SUPPORTED = Pattern.compile(
            "date|datetime(?:\\([0-6]\\))?|timestamp(?:\\([0-6]\\))?(?: without time zone)?", Pattern.CASE_INSENSITIVE);

    private TimeWindow() {
    }

    static String normalize(String value) {
        require(value != null && !value.isBlank(), "请填写时间增量起点");
        try {
            LocalDateTime date = LocalDateTime.parse(value.length() == 10 ? value + " 00:00:00" : value, FORMAT);
            require(date.getYear() >= 1000 && date.getYear() <= 9999, "增量日期超出范围");
            return date.format(FORMAT);
        } catch (DateTimeParseException ex) {
            throw new BusinessException("增量位点格式应为 yyyy-MM-dd HH:mm:ss", ex);
        }
    }

    static String lower(SyncTask task) {
        if (Boolean.TRUE.equals(task.getBackfill())) {
            require(task.getBusinessDate() != null, "补数据缺少业务日期");
            return task.getBusinessDate().atStartOfDay().format(FORMAT);
        }
        return normalize(task.getWindowLower() == null ? task.getWatermark() : task.getWindowLower());
    }

    static String filter(SyncTask task, Source source, List<MetadataService.Column> from, String validFilter) {
        return filter(task, source, from, validFilter, LocalDateTime.now(SchedulingSql.ZONE));
    }

    static String filter(SyncTask task, Source source, List<MetadataService.Column> from, String validFilter,
                         LocalDateTime now) {
        String field = task.getWatermarkColumn();
        var column = from.stream().filter(c -> c.name().equals(field)).findFirst()
                .orElseThrow(() -> new BusinessException("时间增量字段不存在"));
        require(SUPPORTED.matcher(column.type()).matches(), "时间字段仅支持 DATE、DATETIME 或无时区 TIMESTAMP");
        boolean daily = "date".equalsIgnoreCase(column.type());
        int delay = task.getDelayMinutes();
        int lookback = task.getLookbackMinutes();
        require(!daily || (delay == 0 && lookback == 0), "DATE 字段按整日同步，不支持分钟延迟或回看");
        String lower = normalize(task.getWatermark());
        require(!daily || lower.endsWith(" 00:00:00"), "DATE 字段的起点必须为零点");
        String end = task.getWindowUpper();
        if (Boolean.TRUE.equals(task.getBackfill())) {
            lower = lower(task);
            end = task.getBusinessDate().plusDays(1).atStartOfDay().format(FORMAT);
        } else if (end == null || end.isEmpty()) {
            LocalDateTime cutoff = daily ? now.toLocalDate().atStartOfDay() : now;
            require(lower.compareTo(cutoff.format(FORMAT)) <= 0, "时间增量起点不得晚于本次截止时间");
            end = cutoff.minusMinutes(delay).format(FORMAT);
            if (end.compareTo(lower) < 0) {
                // 刚加大延迟时截止时间可能早于当前位点，保留空窗口，避免位点倒退。
                end = lower;
            } else if (lookback > 0) {
                lower = normalize(LocalDateTime.parse(lower, FORMAT).minusMinutes(lookback).format(FORMAT));
            }
        } else {
            // 自动重试直接沿用首轮范围，不再回看或重新取时。
            lower = lower(task);
        }
        end = normalize(end);
        require(lower.compareTo(end) <= 0, "时间增量起点不得晚于本次截止时间");
        task.setWindowLower(lower);
        task.setWindowUpper(end);
        String name = MetadataService.quote(source, field);
        return (validFilter.isEmpty() ? "" : validFilter + " AND ") + name + " >= '" + lower
                + "' AND " + name + " < '" + end + "'";
    }

    static String upper(SyncTask task) {
        return task.getWindowUpper();
    }
}
