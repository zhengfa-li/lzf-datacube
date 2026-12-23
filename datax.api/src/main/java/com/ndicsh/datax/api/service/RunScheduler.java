package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;

/** 定时扫描只选择候选编号。派发、重试均由运行服务在锁内复核，避免处理已取消或变更的任务。 */
@Component
class RunScheduler {
    private static final Logger log = LoggerFactory.getLogger(RunScheduler.class);
    private static final long TRIGGER_INTERVAL_MILLIS = 1_000L;
    private static final long RECONCILE_INTERVAL_MILLIS = 1_500L;

    private final SyncTaskMapper tasks;
    private final TaskRunMapper runs;
    private final RunService service;

    RunScheduler(SyncTaskMapper tasks, TaskRunMapper runs, RunService service) {
        this.tasks = tasks;
        this.runs = runs;
        this.service = service;
    }

    @Scheduled(fixedDelay = TRIGGER_INTERVAL_MILLIS)
    void triggerDueTasks() {
        var due = tasks.selectList(lambdaQuery(SyncTask.class).select(SyncTask::getId)
                .eq(SyncTask::getEnabled, true).le(SyncTask::getNextRunTime, LocalDateTime.now(SchedulingSql.ZONE))
                .orderByAsc(SyncTask::getNextRunTime).last("LIMIT 32"));
        for (SyncTask task : due) {
            try {
                service.start(task.getId(), true);
            } catch (RuntimeException ex) {
                log.warn("调度任务 {} 失败，异常类型 {}", task.getId(), ex.getClass().getName());
            }
        }
    }

    @Scheduled(fixedDelay = TRIGGER_INTERVAL_MILLIS)
    void retryDueTasks() {
        var due = runs.selectList(lambdaQuery(TaskRun.class).select(TaskRun::getId)
                .eq(TaskRun::getStatus, "RETRY_WAIT")
                .le(TaskRun::getNextRetryTime, LocalDateTime.now(SchedulingSql.ZONE))
                .orderByAsc(TaskRun::getNextRetryTime).last("LIMIT 16"));
        for (TaskRun run : due) {
            try {
                service.retry(run.getId());
            } catch (RuntimeException ex) {
                log.warn("重试实例 {} 失败，异常类型 {}", run.getId(), ex.getClass().getName());
            }
        }
    }

    @Scheduled(fixedDelay = RECONCILE_INTERVAL_MILLIS)
    void reconcile() {
        service.reconcile(LocalDateTime.now(SchedulingSql.ZONE));
    }
}
