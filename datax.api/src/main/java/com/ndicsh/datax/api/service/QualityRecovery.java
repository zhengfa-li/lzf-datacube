package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaUpdate;

/** 自动检测只消费已提交的成功实例，独立于 DataX 并发额度。重启时按物理目标核实是否还能补检。 */
@Component
class QualityRecovery {
    private static final Logger log = LoggerFactory.getLogger(QualityRecovery.class);
    private static final int PARALLELISM = 2;
    private final LocalDateTime startup = LocalDateTime.now(SchedulingSql.ZONE);
    private final Set<Long> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newFixedThreadPool(PARALLELISM,
            Thread.ofPlatform().daemon().name("quality-", 0).factory());
    private final TaskRunMapper runs;
    private final QualityService quality;
    private final AlertService alerts;
    private final TaskService tasks;
    private final TargetWriteGuard guard;
    private final TransactionTemplate transactions;
    private boolean recovered;

    QualityRecovery(TaskRunMapper runs, QualityService quality, AlertService alerts, TaskService tasks,
                    TargetWriteGuard guard, TransactionTemplate transactions) {
        this.runs = runs;
        this.quality = quality;
        this.alerts = alerts;
        this.tasks = tasks;
        this.guard = guard;
        this.transactions = transactions;
    }

    @Scheduled(fixedDelay = 1_000)
    void scan() {
        if (!recovered) {
            recover();
            recovered = true;
        }
        var pending = runs.selectList(lambdaQuery(TaskRun.class)
                .select(TaskRun::getId, TaskRun::getProjectId, TaskRun::getTaskId,
                        TaskRun::getTaskName, TaskRun::getQualityDeadline)
                .isNotNull(TaskRun::getQualityDeadline).orderByAsc(TaskRun::getQualityDeadline, TaskRun::getId)
                .last("LIMIT 32"));
        for (TaskRun run : pending) {
            if (!run.getQualityDeadline().isAfter(LocalDateTime.now(SchedulingSql.ZONE))) {
                try {
                    quality.failPending(run, "自动检测超时");
                } catch (RuntimeException ex) {
                    // 清理和告警同事务回滚，下次扫描再试，不影响本轮其他实例。
                    log.warn("实例 {} 自动检测超时处理失败，异常类型 {}", run.getId(), ex.getClass().getSimpleName());
                }
            } else if (active.size() < PARALLELISM && active.add(run.getId())) {
                executor.execute(() -> check(run));
            }
        }
    }

    private void check(TaskRun run) {
        try {
            quality.afterSuccess(run.getId());
        } catch (RuntimeException ex) {
            log.warn("实例 {} 自动检测异常，异常类型 {}", run.getId(), ex.getClass().getSimpleName());
            quality.failPending(run, "自动检测异常");
        } finally {
            active.remove(run.getId());
        }
    }

    void recover() {
        long after = 0;
        while (true) {
            var batch = runs.selectMissingQuality(after, startup);
            if (batch.isEmpty()) {
                return;
            }
            for (TaskRun run : batch) {
                transactions.executeWithoutResult(tx -> resume(run));
            }
            after = batch.getLast().getId();
        }
    }

    private void resume(TaskRun run) {
        // 旧记录尚未占表，必须重新预留。没有物理摘要的后续运行也不能推定为无关写入。
        String key = run.getTargetKey();
        if (run.getQualityDeadline() == null || key == null) {
            try {
                key = guard.tryAcquire(tasks.lock(run.getTaskId()));
            } catch (BusinessException ex) {
                key = null;
            }
        }
        if (key == null || run.getTargetKey() != null && !run.getTargetKey().equals(key)
                || runs.hasNewerWrite(run.getId(), run.getTaskId(), key)) {
            if (runs.update(lambdaUpdate(TaskRun.class).eq(TaskRun::getId, run.getId())
                    .set(TaskRun::getQualityDeadline, null)) == 1) {
                alerts.raise(run.getProjectId(), "QUALITY", "TASK", run.getTaskId(), run.getId(),
                        run.getTaskName(), "目标表已变化、被占用或存在后续运行，无法安全补检，请手动复查数据质量");
            }
            return;
        }
        runs.update(lambdaUpdate(TaskRun.class).eq(TaskRun::getId, run.getId())
                .set(TaskRun::getTargetKey, key).set(TaskRun::getQualityDeadline,
                        LocalDateTime.now(SchedulingSql.ZONE).plusSeconds(QualityService.WAIT_SECONDS)));
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
