package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.service.MetadataService.Column;

import java.math.BigInteger;
import java.util.List;
import java.util.regex.Pattern;

import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.MetadataService.isIdentifier;

/** 实例上下界来自实际同步计划。仅当位点一对一写入目标时，才能在两端复用该范围。 */
record QualityWindow(String sourceColumn, String targetColumn, boolean timed) {
    private static final Pattern INTEGER = Pattern.compile(
            "(tinyint|smallint|mediumint|int[248]?|integer|bigint)(?:\\(\\d+\\))?(?: unsigned)?(?: zerofill)?",
            Pattern.CASE_INSENSITIVE);

    static String targetColumn(SyncTask task) {
        String field = task.getWatermarkColumn();
        if (!"FIELD".equals(task.getMappingMode()) || !isIdentifier(field) || task.getMappings() == null
                || (task.getSourceTables() != null && task.getSourceTables().size() != 1)
                || !("INCREMENTAL".equals(task.getSyncMode()) || "TIME".equals(task.getSyncMode()))) {
            return null;
        }
        var matches = task.getMappings().stream().filter(m -> field.equals(m.source())).toList();
        if (matches.size() != 1 || !isIdentifier(matches.get(0).target())) {
            return null;
        }
        String target = matches.get(0).target();
        return task.getMappings().stream().filter(m -> target.equals(m.target())).count() == 1 ? target : null;
    }

    static QualityWindow mapping(SyncTask task, QualityRule rule) {
        String target = targetColumn(task);
        require(target != null && task.getSourceTable() != null && task.getSourceTable().equals(rule.getSourceTable()),
                "增量窗口对账仅支持位点字段一对一映射的单表增量任务");
        return new QualityWindow(task.getWatermarkColumn(), target, "TIME".equals(task.getSyncMode()));
    }

    void validateColumns(List<Column> target, List<Column> source) {
        Column to = validateColumn(target, false);
        Column from = validateColumn(source, true);
        require(!"date".equalsIgnoreCase(to.type()) || "date".equalsIgnoreCase(from.type()),
                "来源时间位点映射到 DATE 会丢失时分秒，无法按实例窗口对账");
    }

    Column validateColumn(List<Column> columns, boolean fromSource) {
        String field = fromSource ? sourceColumn : targetColumn;
        return columns.stream().filter(c -> field.equals(c.name())
                        && (timed ? TimeWindow.SUPPORTED : INTEGER).matcher(c.type()).matches())
                .findFirst().orElseThrow(() -> new BusinessException(
                        (fromSource ? "来源" : "目标") + "位点字段 " + field + " 不存在或类型不匹配"));
    }

    String filter(Source db, boolean fromSource, QualityResult row) {
        String name = MetadataService.quote(db, fromSource ? sourceColumn : targetColumn);
        require(row.getLowerBound() != null && row.getUpperBound() != null, "缺少实例增量窗口，无法对账");
        if (timed) {
            String lower = TimeWindow.normalize(row.getLowerBound());
            String upper = TimeWindow.normalize(row.getUpperBound());
            require(lower.compareTo(upper) <= 0, "时间增量窗口起点晚于截止时间");
            return name + " >= '" + lower + "' AND " + name + " < '" + upper + "'";
        }
        BigInteger lower = JobFactory.position(row.getLowerBound());
        BigInteger upper = JobFactory.position(row.getUpperBound());
        require(lower.compareTo(upper) <= 0, "增量窗口上界小于起点");
        return name + " > " + lower + " AND " + name + " <= " + upper;
    }
}
