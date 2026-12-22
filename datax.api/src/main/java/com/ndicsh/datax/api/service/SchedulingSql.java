package com.ndicsh.datax.api.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 在 SELECT 解析和表权限检查前，仅将固定日期变量转换为日期字面量。 */
final class SchedulingSql {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern VARIABLE = Pattern.compile(
            "(?<![\\w`\"'])('?)\\$\\{(bizdate|today|month_start|next_day)}\\1(?![\\w`\"'])");

    private SchedulingSql() {
    }

    static LocalDate yesterday() {
        return LocalDate.now(ZONE).minusDays(1);
    }

    static boolean usesDate(String sql) {
        return sql != null && VARIABLE.matcher(sql).find();
    }

    static String expand(String sql, LocalDate businessDate) {
        if (sql == null || !sql.contains("${")) {
            return sql;
        }
        LocalDate date = businessDate == null ? yesterday() : businessDate;
        require(date.getYear() >= 1000 && date.getYear() < 9999, "业务日期超出范围");
        Matcher matcher = VARIABLE.matcher(sql);
        String expanded = matcher.replaceAll(match -> "'" + switch (match.group(2)) {
            case "bizdate" -> date;
            case "month_start" -> date.withDayOfMonth(1);
            default -> date.plusDays(1);
        } + "'");
        require(!expanded.contains("${"), "日期变量无效，请使用独立的 bizdate、today、month_start 或 next_day 占位符");
        return expanded;
    }
}
