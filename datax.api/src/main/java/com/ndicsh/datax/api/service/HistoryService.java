package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.FailureMapper;
import com.ndicsh.datax.api.mapper.HomeMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import com.ndicsh.datax.api.service.OperationsService.Problem;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 在同一个只读事务中统计和读取对应页。页码从 1 开始。 */
@Service
@Transactional(readOnly = true)
public class HistoryService {
    static final Set<String> LONG_FIELDS = Set.of("log", "retryLog", "qualitySnapshot");
    private final TaskRunMapper tasks;
    private final WorkflowRunMapper flows;
    private final AlertMapper alerts;
    private final FailureMapper failures;
    private final WorkflowStore store;
    private final TaskRunRecheck rechecks;

    public HistoryService(TaskRunMapper tasks, WorkflowRunMapper flows, AlertMapper alerts,
                          FailureMapper failures, WorkflowStore store, TaskRunRecheck rechecks) {
        this.tasks = tasks;
        this.flows = flows;
        this.alerts = alerts;
        this.failures = failures;
        this.store = store;
        this.rechecks = rechecks;
    }

    public record Query(Long projectId, Integer page, Integer size, String query,
                        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        public Query {
            page = page == null ? 1 : page;
            size = size == null ? 20 : size;
            query = query == null ? "" : query.trim();
        }

        void validate() {
            require(projectId != null, "请选择项目");
            validatePage();
        }

        void validatePage() {
            require(projectId == null || projectId > 0, "项目编号无效");
            require(page > 0 && size > 0 && size <= 100, "页码或每页条数无效");
            require(query.length() <= 200, "搜索内容不能超过 200 字");
            require(date == null || date.getYear() >= 1000 && date.getYear() < 9999, "日期超出范围");
        }

        String pattern() {
            return query.isEmpty() ? null :
                    "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        }

        <T> Page<T> read(long total, BiFunction<Long, Integer, List<T>> fetch) {
            // 处理告警后末页可能消失，回到仍然存在的最后一页。
            int current = (int) Math.min(page, 1 + Math.max(0, total - 1) / size);
            return new Page<>(total, current, size, total == 0 ? List.of() : fetch.apply((current - 1L) * size, size));
        }
    }

    public record Page<T>(long total, int page, int size, List<T> rows) {
    }

    public record FlowPage(long total, int page, int size, List<WorkflowRun> rows, boolean active, List<Long> resumed) {
    }

    private static <T> Page<T> list(Query params, BaseMapper<T> mapper, LambdaQueryWrapper<T> filter,
                                    Consumer<LambdaQueryWrapper<T>> projection) {
        long count = mapper.selectCount(filter);
        return params.read(count, (offset, size) -> {
            projection.accept(filter);
            return mapper.selectList(filter.last("LIMIT " + offset + ", " + size));
        });
    }

    public Page<TaskRun> runs(Query params, Long taskId, String status, String trigger) {
        params.validate();
        var filter = lambdaQuery(TaskRun.class).eq(TaskRun::getProjectId, params.projectId())
                .eq(taskId != null, TaskRun::getTaskId, taskId)
                .eq(params.date() != null, TaskRun::getBusinessDate, params.date())
                .eq(!status.isBlank(), TaskRun::getStatus, status);
        if ("BACKFILL".equals(trigger)) {
            filter.and(q -> q.eq(TaskRun::getTriggerType, trigger).or().isNotNull(TaskRun::getBackfillId));
        } else if (!trigger.isBlank()) {
            filter.eq(TaskRun::getTriggerType, trigger);
        }
        if (!params.query().isEmpty()) {
            filter.apply("(task_name LIKE {0} ESCAPE '!' OR id LIKE {0} ESCAPE '!'"
                    + " OR business_date LIKE {0} ESCAPE '!')", params.pattern());
        }
        boolean inspect = (status.isBlank() || "SUCCEEDED".equals(status))
                && (trigger.isBlank() || "MANUAL".equals(trigger) || "CRON".equals(trigger));
        var page = list(params, tasks, filter, q -> q.orderByDesc(TaskRun::getId)
                .select(TaskRun.class, f -> !LONG_FIELDS.contains(f.getProperty())
                        || inspect && "qualitySnapshot".equals(f.getProperty())));
        if (inspect) {
            rechecks.describe(page.rows());
        }
        return page;
    }

    public FlowPage workflows(Query params, long workflowId, Long selectedId) {
        params.validate();
        require(workflowId > 0, "请选择工作流");
        var filter = lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getProjectId, params.projectId())
                .eq(WorkflowRun::getWorkflowId, workflowId)
                .eq(params.date() != null, WorkflowRun::getBusinessDate, params.date());
        Page<WorkflowRun> page = list(params, flows, filter, q -> q.orderByDesc(WorkflowRun::getId));
        // 续跑和补数的互斥状态需要覆盖其他页，以及运维中心直接打开的历史实例。
        boolean active = flows.exists(lambdaQuery(WorkflowRun.class)
                .eq(WorkflowRun::getProjectId, params.projectId()).eq(WorkflowRun::getWorkflowId, workflowId)
                .in(WorkflowRun::getStatus, WorkflowStore.ACTIVE));
        Set<Long> failed = new HashSet<>();
        if (selectedId != null) {
            failed.add(selectedId);
        }
        for (WorkflowRun run : page.rows()) {
            store.expand(run);
            if ("FAILED".equals(run.getStatus())) {
                failed.add(run.getId());
            }
        }
        List<Long> resumed = failed.isEmpty() ? List.of() : flows.resumedIds(params.projectId(), workflowId, failed);
        return new FlowPage(page.total(), page.page(), page.size(), page.rows(), active, resumed);
    }

    public Page<Alert> alerts(Query params, String kind, Boolean handled) {
        require(params.projectId() != null, "请选择项目");
        return homeAlerts(params, kind, handled);
    }

    public Page<Alert> homeAlerts(Query params, String kind, Boolean handled) {
        params.validatePage();
        var filter = lambdaQuery(Alert.class).inSql(Alert::getProjectId, HomeMapper.VALID_PROJECTS)
                .eq(params.projectId() != null, Alert::getProjectId, params.projectId())
                .eq(!kind.isBlank(), Alert::getKind, kind).eq(handled != null, Alert::getHandled, handled);
        if (params.date() != null) {
            filter.ge(Alert::getAddedTime, params.date().atStartOfDay())
                    .lt(Alert::getAddedTime, params.date().plusDays(1).atStartOfDay());
        }
        if (!params.query().isEmpty()) {
            filter.apply("(name LIKE {0} ESCAPE '!' OR message LIKE {0} ESCAPE '!'"
                    + " OR (run_id > 0 AND run_id LIKE {0} ESCAPE '!'))", params.pattern());
        }
        return list(params, alerts, filter, q -> q.orderByAsc(Alert::getHandled).orderByDesc(Alert::getId));
    }

    public Page<Problem> problems(Query params, String month, String type) {
        params.validate();
        YearMonth selected = OperationsService.parseMonth(month);
        require(params.date() == null || selected.equals(YearMonth.from(params.date())), "异常日期与月份不符");
        require(type.isBlank() || "TASK".equals(type) || "WORKFLOW".equals(type), "异常对象类型无效");
        LocalDate start = params.date() == null ? selected.atDay(1) : params.date();
        LocalDate end = params.date() == null ? start.plusMonths(1) : start.plusDays(1);
        FailureMapper.Filter filter = new FailureMapper.Filter(params.projectId(), start.atStartOfDay(),
                end.atStartOfDay(), type.isBlank() ? null : type, params.pattern());
        return params.read(failures.countFailures(filter), (offset, size) -> failures.failures(filter, offset, size));
    }
}
