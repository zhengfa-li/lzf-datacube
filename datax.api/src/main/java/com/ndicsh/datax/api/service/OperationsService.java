package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.RunDay;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 按任务启动日统计，工作流仅列出异常，避免父子实例重复计数。 */
@Service
public class OperationsService {
    private static final int LIMIT = 100;
    private final TaskRunMapper tasks;
    private final HistoryService history;
    private final AlertMapper alerts;

    public OperationsService(TaskRunMapper tasks, HistoryService history, AlertMapper alerts) {
        this.tasks = tasks;
        this.history = history;
        this.alerts = alerts;
    }

    public record Problem(String objectType, long objectId, long runId, String name, String status,
                          String message, LocalDateTime startTime) {
    }

    public record Report(List<RunDay> days, List<Problem> exceptions, List<Alert> alerts, long openCount) {
    }

    public Report report(long projectId, String month, boolean summary) {
        YearMonth selected = parseMonth(month);
        LocalDate start = selected.atDay(1);
        // 运维中心单独分页获取异常，告警迁至首页。保留旧调用的列表和未处理数。
        HistoryService.Query first = new HistoryService.Query(projectId, 1, LIMIT, "", null);
        List<Alert> rows = summary ? List.of() : history.alerts(first, "", null).rows();
        List<Problem> problems = summary ? List.of() : history.problems(first, month, "").rows();
        long open = alerts.selectCount(lambdaQuery(Alert.class).eq(Alert::getProjectId, projectId)
                .eq(Alert::getHandled, false));
        return new Report(calendar(projectId, start, start.plusMonths(1)), problems, rows, open);
    }

    static YearMonth parseMonth(String month) {
        try {
            YearMonth value = YearMonth.parse(month);
            require(value.getYear() >= 1000 && value.getYear() < 9999, "月份超出范围");
            return value;
        } catch (DateTimeParseException ex) {
            throw new BusinessException("月份格式应为 yyyy-MM", ex);
        }
    }

    public List<RunDay> trends(Long projectId) {
        LocalDate end = LocalDate.now(SchedulingSql.ZONE).plusDays(1);
        return calendar(projectId, end.minusDays(7), end);
    }

    private List<RunDay> calendar(Long projectId, LocalDate start, LocalDate end) {
        Map<LocalDate, RunDay> days = tasks.selectDays(projectId, start.atStartOfDay(), end.atStartOfDay())
                .stream().collect(Collectors.toMap(RunDay::date, Function.identity()));
        return start.datesUntil(end).map(date -> days.computeIfAbsent(date, RunDay::empty)).toList();
    }
}
