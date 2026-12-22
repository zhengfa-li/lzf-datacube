package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 按任务启动日统计，工作流仅列出异常，避免父子实例重复计数。 */
@Service
@RequiredArgsConstructor
public class OperationsService {
    private static final int LIMIT = 100;
    private final TaskRunMapper tasks;
    private final HistoryService history;
    private final AlertMapper alerts;

    public record Day(LocalDate date, int total, int succeeded, int failed, int cancelled,
                      int running, double averageSeconds) {
    }

    public record Problem(String objectType, long objectId, long runId, String name, String status,
                          String message, LocalDateTime startTime) {
    }

    public record Report(List<Day> days, List<Problem> exceptions, List<Alert> alerts, long openCount) {
    }

    public Report report(long projectId, String month, boolean summary) {
        YearMonth selected = parseMonth(month);
        LocalDateTime start = selected.atDay(1).atStartOfDay();
        LocalDateTime end = selected.plusMonths(1).atDay(1).atStartOfDay();
        List<TaskRun> runs = tasks.selectList(lambdaQuery(TaskRun.class)
                .select(TaskRun::getStatus, TaskRun::getStartTime, TaskRun::getEndTime)
                .eq(TaskRun::getProjectId, projectId).ge(TaskRun::getStartTime, start).lt(TaskRun::getStartTime, end));
        // 新界面按当前页单独获取异常和告警，旧调用仍返回原有列表。
        HistoryService.Query first = new HistoryService.Query(projectId, 1, LIMIT, "", null);
        List<Alert> rows = summary ? List.of() : history.alerts(first, "", null).rows();
        List<Problem> problems = summary ? List.of() : history.problems(first, month, "").rows();
        long open = alerts.selectCount(lambdaQuery(Alert.class).eq(Alert::getProjectId, projectId)
                .eq(Alert::getHandled, false));
        return new Report(calendar(selected, runs), problems, rows, open);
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

    static List<Day> calendar(YearMonth month, List<TaskRun> runs) {
        Map<LocalDate, List<TaskRun>> dates = runs.stream()
                .collect(Collectors.groupingBy(run -> run.getStartTime().toLocalDate()));
        return IntStream.rangeClosed(1, month.lengthOfMonth()).mapToObj(month::atDay)
                .map(date -> summarize(date, dates.getOrDefault(date, List.of()))).toList();
    }

    private static Day summarize(LocalDate date, List<TaskRun> runs) {
        int succeeded = 0;
        int failed = 0;
        int cancelled = 0;
        int measured = 0;
        long millis = 0;
        for (TaskRun run : runs) {
            switch (run.getStatus()) {
                case "SUCCEEDED" -> succeeded++;
                case "FAILED" -> failed++;
                case "CANCELLED" -> {
                    cancelled++;
                    continue;
                }
                default -> {
                    continue;
                }
            }
            if (run.getEndTime() != null && !run.getEndTime().isBefore(run.getStartTime())) {
                measured++;
                millis += Duration.between(run.getStartTime(), run.getEndTime()).toMillis();
            }
        }
        int running = runs.size() - succeeded - failed - cancelled;
        return new Day(date, runs.size(), succeeded, failed, cancelled, running,
                measured == 0 ? 0 : millis / (1000.0 * measured));
    }
}
