package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.service.MetadataService.Column;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 单表、SQL 和批量映射共用。仅提示源值可能超出目标范围的情况，不改变派发条件。 */
final class MappingCompatibility {
    private static final Pattern NUMBER = Pattern.compile(
            "(bigint|smallint|tinyint|mediumint|int|decimal|numeric|double|float|real|bit|bool).*");
    private static final Pattern TIME = Pattern.compile("(date|time|year).*");
    private static final Pattern TEXT = Pattern.compile("(char|varchar|.*text|enum|set|json).*");
    private static final Pattern LENGTH = Pattern.compile(
            "(?:varchar|character varying|char|character)\\((\\d{1,8})\\)");
    private static final Pattern DECIMAL = Pattern.compile(
            "(?:numeric|decimal)\\((\\d{1,4})(?:,\\s*(-?\\d{1,4}))?\\)(?: unsigned)?");
    private static final Pattern CLOCK = Pattern.compile(
            "(datetime|timestamp|time)(?:\\(([0-6])\\))?( (?:with|without) time zone)?");

    private MappingCompatibility() {
    }

    static List<String> inspect(List<Mapping> mappings, List<Column> from, List<Column> to) {
        Map<String, Column> left = from.stream().collect(Collectors.toMap(Column::name, Function.identity()));
        Map<String, Column> right = to.stream().collect(Collectors.toMap(Column::name, Function.identity()));
        return mappings.stream().map(pair -> risk(left.get(pair.source()), right.get(pair.target())))
                .filter(message -> !message.isEmpty()).toList();
    }

    static String risk(Column source, Column target) {
        String from = source.type().toLowerCase(Locale.ROOT);
        String to = target.type().toLowerCase(Locale.ROOT);
        List<String> reasons = new ArrayList<>();
        if (!family(from).equals(family(to))) {
            reasons.add("类型不同，请确认可转换");
        } else if (!from.equals(to)) {
            Matcher left = LENGTH.matcher(from);
            Matcher right = LENGTH.matcher(to);
            if (right.matches() && (from.endsWith("text") || from.equals("character varying")
                    || left.matches() && integer(left, 1) > integer(right, 1))) {
                reasons.add("目标字符长度缩短，可能截断");
            }
            Matcher original = DECIMAL.matcher(from);
            Matcher result = DECIMAL.matcher(to);
            if (original.matches() && result.matches()) {
                int scale = integer(original, 2);
                int targetScale = integer(result, 2);
                if (integer(original, 1) - scale > integer(result, 1) - targetScale) {
                    reasons.add("目标整数位减少，可能溢出");
                }
                if (scale > targetScale) {
                    reasons.add("目标小数位减少，可能丢失精度");
                }
            }
            Matcher clock = CLOCK.matcher(from);
            Matcher dest = CLOCK.matcher(to);
            if (clock.matches() && to.equals("date")) {
                reasons.add("目标 DATE 无法保留时分秒");
            } else if (clock.matches() && dest.matches() && precision(clock) > precision(dest)) {
                reasons.add("目标时间小数秒精度降低");
            }
        }
        if (source.nullableKnown() && source.nullable() && !target.nullable()) {
            reasons.add("来源可空，目标要求非空");
        }
        return reasons.isEmpty() ? "" : source.name() + "（" + source.type() + "） → " + target.name()
                + "（" + target.type() + "）" + String.join("，", reasons);
    }

    private static int integer(Matcher match, int group) {
        return match.group(group) == null ? 0 : Integer.parseInt(match.group(group));
    }

    private static int precision(Matcher match) {
        // PostgreSQL 的 format_type 省略默认 6 位精度，MySQL 未指定时为 0。
        return match.group(2) == null && match.group(3) != null ? 6 : integer(match, 2);
    }

    private static String family(String type) {
        if (NUMBER.matcher(type).matches()) {
            return "number";
        }
        if (TIME.matcher(type).matches()) {
            return "time";
        }
        if (TEXT.matcher(type).matches()) {
            return "text";
        }
        return type;
    }
}
