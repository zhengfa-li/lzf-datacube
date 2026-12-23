package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.AlertMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 在实例结束或转入待核对状态的事务内写入告警。自动重试尚未结束时不报失败。 */
@Service
public class AlertService {
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final AlertMapper alerts;

    public AlertService(AlertMapper alerts) {
        this.alerts = alerts;
    }

    void taskFinished(TaskRun run, String errorCode) {
        String kind = taskKind(run, errorCode);
        if (kind != null) {
            String message = "EMPTY".equals(kind) ? "同步成功，本次读取 0 行，请检查来源数据和筛选范围" : run.getMessage();
            raise(run.getProjectId(), kind, "TASK", run.getTaskId(), run.getId(), run.getTaskName(), message);
        }
    }

    static String taskKind(TaskRun run, String errorCode) {
        return switch (run.getStatus()) {
            case "UNKNOWN" -> "UNKNOWN";
            case "FAILED" -> "TIMEOUT".equals(errorCode) ? "TIMEOUT" : "FAILED";
            case "SUCCEEDED" -> Long.valueOf(0).equals(run.getReadCount()) ? "EMPTY" : null;
            default -> null;
        };
    }

    void workflowFinished(WorkflowRun run) {
        if ("FAILED".equals(run.getStatus())) {
            raise(run.getProjectId(), "FAILED", "WORKFLOW", run.getWorkflowId(), run.getId(),
                    run.getWorkflowName(), run.getMessage());
        }
    }

    public void raise(long projectId, String kind, String objectType, long objectId, Long runId,
                      String name, String message) {
        Alert row = create(projectId, kind, objectType, objectId, runId, name, message);
        require(alerts.insert(row) == 1, "保存运维告警失败");
    }

    void checkSchedule(SyncTask task, LocalDateTime now, boolean busy) {
        for (var gap : MissedSchedule.windows(task.getCron(), task.getNextRunTime(), now, busy)) {
            missed(task.getProjectId(), "TASK", task.getId(), task.getName(), gap,
                    busy ? "任务或目标表正在使用，或执行结果待核对" : "调度延迟跨过了后续计划");
        }
    }

    void checkSchedule(Workflow flow, LocalDateTime now, String reason) {
        for (var gap : MissedSchedule.windows(flow.getCron(), flow.getNextRunTime(), now, reason != null)) {
            missed(flow.getProjectId(), "WORKFLOW", flow.getId(), flow.getName(), gap,
                    reason != null ? reason : "调度延迟跨过了后续计划");
        }
    }

    private void missed(long projectId, String type, long id, String name, MissedSchedule gap, String reason) {
        // 调度持有定义行锁。同一日期内频繁触发时只保留一条待处理提醒。
        if (alerts.exists(lambdaQuery(Alert.class).eq(Alert::getProjectId, projectId)
                .eq(Alert::getObjectType, type).eq(Alert::getObjectId, id).eq(Alert::getKind, "MISSED")
                .eq(Alert::getHandled, false).le(Alert::getMissedFrom, gap.from()).ge(Alert::getMissedTo, gap.to()))) {
            return;
        }
        String days = gap.from().equals(gap.to()) ? gap.from().toString() : gap.from() + " 至 " + gap.to();
        String message = reason + "，首个跳过计划 " + gap.first().format(MOMENT) + "，涉及业务日 " + days;
        Alert row = create(projectId, "MISSED", type, id, 0L, name, message);
        row.setMissedFrom(gap.from());
        row.setMissedTo(gap.to());
        require(alerts.insert(row) == 1, "保存漏调告警失败");
    }

    private static Alert create(long projectId, String kind, String objectType, long objectId, Long runId,
                                String name, String message) {
        Alert row = new Alert();
        row.setProjectId(projectId);
        row.setKind(kind);
        row.setObjectType(objectType);
        row.setObjectId(objectId);
        row.setRunId(runId);
        row.setName(name);
        row.setHandled(false);
        String reason = CatalogService.text(message);
        row.setMessage(reason.substring(0, Math.min(1000, reason.length())));
        return row;
    }

    @Transactional(rollbackFor = Exception.class)
    public Alert handle(long projectId, long id) {
        Alert row = alerts.selectOne(lambdaQuery(Alert.class).eq(Alert::getProjectId, projectId)
                .eq(Alert::getId, id).last("FOR UPDATE"));
        require(row != null, "当前项目中没有此告警");
        if (!Boolean.TRUE.equals(row.getHandled())) {
            row.setHandled(true);
            row.setHandledTime(LocalDateTime.now(SchedulingSql.ZONE));
            require(alerts.updateById(row) == 1, "更新告警状态失败");
            // 使用数据库实际保存的毫秒精度及审计时间，确保首次和重复处理返回一致。
            return alerts.selectById(id);
        }
        return row;
    }
}
