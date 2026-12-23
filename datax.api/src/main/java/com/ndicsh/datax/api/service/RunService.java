package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.TaskRunSummary;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.service.WorkerClient.Snapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaUpdate;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 单实例任务预留、派发，以及执行状态和增量位点的事务性更新。 */
@Service
public class RunService {
    private static final Logger log = LoggerFactory.getLogger(RunService.class);
    private static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING");
    private static final long RETRY_ID_BASE = 1L << 60;
    private static final int ATTEMPTS_PER_RUN = 4;
    private static final int NOT_FOUND_GRACE_SECONDS = 12;

    private static final class Delivery {
        private static final int WAIT_SECONDS = 8;
        private final AtomicBoolean claimed = new AtomicBoolean();
        private final CountDownLatch completed = new CountDownLatch(1);

        boolean claim() {
            return claimed.compareAndSet(false, true);
        }

        void awaitCompletion() {
            try {
                require(completed.await(WAIT_SECONDS, TimeUnit.SECONDS), "正在派发，请刷新后重试取消");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException("取消请求已中断，请刷新状态", e);
            }
        }
    }

    // 预检和同批其他分支可能耗时很长。事务提交后、HTTP 返回前，执行器的 404 不能用于判定失败。
    private final ConcurrentMap<Long, Delivery> deliveries = new ConcurrentHashMap<>();
    // 仅由 fixedDelay 的单次对账循环访问，从首次收到 404 起计时，不占用预检或派发时间。
    private final Map<Long, LocalDateTime> missingSince = new HashMap<>();
    private final SyncTaskMapper tasks;
    private final TaskRunMapper runs;
    private final TaskService taskService;
    private final JobFactory jobs;
    private final WorkerClient worker;
    private final TransactionTemplate transaction;
    private final AlertService alerts;
    private final QualityService quality;
    private final VersionStore versions;
    private final TargetWriteGuard writeGuard;

    public RunService(SyncTaskMapper tasks, TaskRunMapper runs, TaskService taskService, JobFactory jobs,
                      WorkerClient worker, TransactionTemplate transaction, AlertService alerts,
                      QualityService quality, VersionStore versions, TargetWriteGuard writeGuard) {
        this.tasks = tasks;
        this.runs = runs;
        this.taskService = taskService;
        this.jobs = jobs;
        this.worker = worker;
        this.transaction = transaction;
        this.alerts = alerts;
        this.quality = quality;
        this.versions = versions;
        this.writeGuard = writeGuard;
    }

    public List<TaskRun> list(long projectId, Long taskId) {
        return runs.selectList(lambdaQuery(TaskRun.class)
                .select(TaskRun.class, field -> !HistoryService.LONG_FIELDS.contains(field.getProperty()))
                .eq(TaskRun::getProjectId, projectId).eq(taskId != null, TaskRun::getTaskId, taskId)
                .orderByDesc(TaskRun::getId).last("LIMIT 200"));
    }

    public List<TaskRunSummary> latest(long projectId) {
        return runs.selectLatestByProject(projectId);
    }

    public TaskRun find(long id) {
        return CatalogService.get(runs, id);
    }

    /** 人工核实原进程已终止后释放占用。保留原告警和计数，不能据此确认已写入或推进位点。 */
    public TaskRun confirmStopped(long id) {
        return transaction.execute(status -> {
            TaskRun run = lockRun(id);
            require("UNKNOWN".equals(run.getStatus()), "仅结果待核对的实例可确认停止");
            run.setStatus("FAILED");
            run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
            appendMessage(run, "已人工确认原执行停止，按失败结束。已提交的数据不会回滚，日常位点未推进");
            require(runs.updateById(run) == 1, "保存人工确认失败");
            return run;
        });
    }

    private TaskRun stopRetry(TaskRun current) {
        if (!"RETRY_WAIT".equals(current.getStatus())) {
            return current;
        }
        return transaction.execute(tx -> {
            TaskRun locked = lockRun(current.getId());
            if ("RETRY_WAIT".equals(locked.getStatus())) {
                locked.setStatus("CANCELLED");
                locked.setNextRetryTime(null);
                locked.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
                locked.setMessage("已取消后续重试");
                require(runs.updateById(locked) == 1, "取消重试失败");
            }
            return locked;
        });
    }

    public TaskRun cancel(long id) {
        TaskRun current = stopRetry(find(id));
        if (!ACTIVE.contains(current.getStatus())) {
            return current;
        }
        Delivery delivery = deliveries.get(id);
        if (delivery != null && delivery.claim()) {
            return cancelReserved(find(id));
        }
        try {
            return cancelSubmitted(current, delivery);
        } catch (RestClientException e) {
            TaskRun latest = find(id);
            if (!ACTIVE.contains(latest.getStatus())) {
                return latest;
            }
            log.warn("取消实例 {} 未确认，异常类型 {}", id, e.getClass().getName());
            throw new BusinessException("取消请求未确认，请检查执行服务并刷新状态", e);
        }
    }

    private TaskRun cancelSubmitted(TaskRun run, Delivery delivery) {
        long id = run.getId();
        try {
            TaskRun result = record(id, worker.cancel(executionId(run)));
            return stopRetry(result);
        } catch (HttpClientErrorException.NotFound e) {
            if (delivery == null) {
                throw e;
            }
            // PUT 可能先于 POST 到达。仅在该编号的派发尚未结束时等待，随后最多补发一次取消。
            delivery.awaitCompletion();
            TaskRun latest = find(id);
            return stopRetry(ACTIVE.contains(latest.getStatus())
                    ? record(id, worker.cancel(executionId(latest))) : latest);
        }
    }

    private TaskRun cancelReserved(TaskRun run) {
        long id = run.getId();
        try {
            String reason = "派发前已取消";
            return record(id, new Snapshot(executionId(run), "CANCELLED", reason, 0, 0, 0, reason, "NOT_SUBMITTED"));
        } finally {
            releaseDelivery(id);
        }
    }

    record Dispatch(TaskRun run, JobFactory.Plan plan, int timeout) {
    }

    /** 先提交实例记录，再发起 HTTP 请求，避免执行器已启动但库中无记录。 */
    public TaskRun start(long taskId, boolean scheduled) {
        Dispatch dispatch = transaction.execute(status -> reserve(taskId, scheduled, false));
        return dispatch(dispatch);
    }

    TaskRun dispatch(Dispatch dispatch) {
        if (dispatch == null) {
            return null;
        }
        TaskRun run = dispatch.run();
        if (dispatch.plan() == null) {
            return run;
        }
        Delivery delivery = deliveries.get(run.getId());
        if (delivery == null || !delivery.claim()) {
            return find(run.getId());
        }
        try {
            return submit(dispatch);
        } finally {
            abandonDispatch(dispatch);
        }
    }

    void cancelBeforeDispatch(Dispatch dispatch) {
        long id = dispatch.run().getId();
        Delivery delivery = deliveries.get(id);
        if (delivery != null && delivery.claim()) {
            cancelReserved(dispatch.run());
        }
    }

    void abandonDispatch(Dispatch dispatch) {
        releaseDelivery(dispatch.run().getId());
    }

    private void releaseDelivery(long id) {
        Delivery delivery = deliveries.remove(id);
        if (delivery != null) {
            delivery.completed.countDown();
        }
    }

    private TaskRun submit(Dispatch dispatch) {
        TaskRun run = dispatch.run();
        Snapshot snapshot;
        try {
            snapshot = worker.submit(executionId(run), dispatch.plan().job(), dispatch.timeout());
        } catch (RestClientException e) {
            // 超时有可能发生在对端已接受任务之后。保留实例，由轮询确认，避免重复执行。
            return find(run.getId());
        }
        return record(run.getId(), snapshot);
    }

    Dispatch reserve(long taskId, boolean scheduled, boolean workflow) {
        return reserve(taskId, scheduled, workflow, null, null);
    }

    Dispatch reserve(long taskId, boolean scheduled, boolean workflow, LocalDate date, Long backfillId) {
        SyncTask task = taskService.lock(taskId);
        LocalDateTime now = LocalDateTime.now(SchedulingSql.ZONE);
        if (scheduled) {
            if (!task.getEnabled() || task.getNextRunTime() == null || task.getNextRunTime().isAfter(now)) {
                return null;
            }
            require(tasks.update(lambdaUpdate(SyncTask.class).eq(SyncTask::getId, taskId)
                    .set(SyncTask::getNextRunTime, TaskService.nextTime(task.getCron(), now))) == 1, "更新调度时间失败");
        }
        boolean busy = taskService.busy(taskId, backfillId);
        String targetKey = busy ? null : writeGuard.tryAcquire(task);
        if (scheduled) {
            alerts.checkSchedule(task, now, targetKey == null);
        }
        if (targetKey == null) {
            // 前一节点或上一业务日可能仍在检测弱规则。仅同表后续写入等待，不占用执行通道。
            if ((workflow || backfillId != null) && writeGuard.checking(task)) {
                return null;
            }
            require(scheduled, busy ? "该任务正在执行、检测质量或等待核对" : "目标表正在写入、检测质量或等待核对");
            return null;
        }
        TaskRun run = new TaskRun();
        run.setTargetKey(targetKey);
        run.setTaskId(taskId);
        run.setTaskName(task.getName());
        run.setProjectId(task.getProjectId());
        run.setConfigVersion(versions.forRun(task));
        run.setQualitySnapshot(quality.snapshot(task));
        run.setPlannedTime(scheduled ? task.getNextRunTime() : null);
        run.setStartTime(now);
        run.setAttempt(1);
        run.setBackfillId(backfillId);
        run.setBusinessDate(date != null ? date : scheduled
                ? task.getNextRunTime().toLocalDate().minusDays(1) : SchedulingSql.yesterday());
        run.setTriggerType(workflow ? "WORKFLOW" : backfillId != null ? "BACKFILL" : scheduled ? "CRON" : "MANUAL");
        Dispatch result = prepare(task, run);
        require(runs.insert(run) == 1, "创建运行实例失败");
        if (result.plan() != null) {
            if (!result.plan().schemaChanges().isEmpty()) {
                alerts.raise(run.getProjectId(), "SCHEMA", "TASK", taskId, run.getId(), task.getName(),
                        String.join("，", result.plan().schemaChanges()));
            }
            reserveDelivery(run.getId());
        } else {
            alerts.taskFinished(run, null);
        }
        return result;
    }

    private Dispatch prepare(SyncTask task, TaskRun run) {
        task.setBusinessDate(run.getBusinessDate());
        task.setBackfill(run.getBackfillId() != null);
        task.setWindowUpper(run.getUpperBound());
        if (run.getLowerBound() != null && !task.getBackfill()) {
            if ("TIME".equals(task.getSyncMode())) {
                task.setWindowLower(run.getLowerBound());
            } else {
                task.setWatermark(run.getLowerBound());
            }
        }
        run.setStatus("QUEUED");
        run.setMessage("正在派发");
        run.setLog(Objects.toString(run.getRetryLog(), ""));
        if (run.getUpperBound() == null) {
            run.setUpperBound("");
        }
        run.setReadCount(0L);
        run.setWriteCount(0L);
        run.setErrorCount(0L);
        JobFactory.Plan plan = null;
        try {
            plan = jobs.build(task, false);
            run.setLowerBound(plan.lowerBound());
            run.setUpperBound(plan.upperBound());
        } catch (BusinessException ex) {
            run.setMessage(ex.getMessage());
            run.setLog(run.getLog() + ex.getMessage());
            run.setStatus("FAILED");
            run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
        }
        return new Dispatch(run, plan, task.getTimeoutSeconds());
    }

    private void reserveDelivery(long id) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    releaseDelivery(id);
                }
            }
        });
        deliveries.put(id, new Delivery());
    }

    // 首次派发与历史编号兼容，重试放入保留号段。旧响应不可覆盖新尝试。
    static long executionId(TaskRun run) {
        int attempt = run.getAttempt() == null ? 1 : run.getAttempt();
        return attempt == 1 ? run.getId() : RETRY_ID_BASE + run.getId() * ATTEMPTS_PER_RUN + attempt - 2;
    }

    private TaskRun lockRun(long id) {
        TaskRun run = runs.selectOne(lambdaQuery(TaskRun.class).eq(TaskRun::getId, id).last("FOR UPDATE"));
        require(run != null, "实例不存在");
        return run;
    }

    private TaskRun record(long id, Snapshot snapshot) {
        return transaction.execute(status -> {
            TaskRun run = lockRun(id);
            if (snapshot.id() != executionId(run) || !ACTIVE.contains(run.getStatus())
                    || ("RUNNING".equals(run.getStatus()) && "QUEUED".equals(snapshot.status()))) {
                return run;
            }
            String logText = Objects.toString(run.getRetryLog(), "") + snapshot.log();
            if (Objects.equals(run.getLog(), logText) && run.getStatus().equals(snapshot.status())
                    && Objects.equals(run.getMessage(), snapshot.message())
                    && Objects.equals(run.getReadCount(), snapshot.readCount())
                    && Objects.equals(run.getWriteCount(), snapshot.writeCount())
                    && Objects.equals(run.getErrorCount(), snapshot.errorCount())) {
                return run;
            }
            run.setStatus(snapshot.status());
            run.setLog(logText);
            run.setMessage(snapshot.message());
            run.setReadCount(snapshot.readCount());
            run.setWriteCount(snapshot.writeCount());
            run.setErrorCount(snapshot.errorCount());
            if (!ACTIVE.contains(run.getStatus())) {
                finishAttempt(run, snapshot);
            }
            require(runs.updateById(run) == 1, "更新运行实例失败");
            return run;
        });
    }

    private void finishAttempt(TaskRun run, Snapshot snapshot) {
        if (!scheduleRetry(run, snapshot)) {
            run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
            alerts.taskFinished(run, snapshot.errorCode());
            if ("SUCCEEDED".equals(run.getStatus())) {
                quality.schedule(run);
                if (run.getBackfillId() == null && !run.getUpperBound().isEmpty()) {
                    require(tasks.update(lambdaUpdate(SyncTask.class).eq(SyncTask::getId, run.getTaskId())
                            .set(SyncTask::getWatermark, run.getUpperBound())) == 1, "更新任务位点失败");
                }
            }
        }
        // 未受理的请求没有执行结果。已受理的尝试（包括转入重试等待）只在最外层事务提交后确认。
        if (switch (snapshot.errorCode()) {
            case "NOT_SUBMITTED", "QUEUE_FULL", "REJECTED", "WORKER_NOT_READY" -> true;
            case null, default -> false;
        }) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                worker.acknowledge(snapshot.id());
            }
        });
    }

    private boolean scheduleRetry(TaskRun run, Snapshot snapshot) {
        if (!snapshot.transientFailure()) {
            return false;
        }
        SyncTask task = tasks.selectById(run.getTaskId());
        if (task == null || task.getRetryCount() == null || run.getAttempt() > task.getRetryCount()
                || !"update".equals(task.getWriteMode())) {
            return false;
        }
        String reason = "[" + snapshot.errorCode() + "] " + snapshot.message();
        run.setStatus("RETRY_WAIT");
        run.setNextRetryTime(LocalDateTime.now(SchedulingSql.ZONE).plusSeconds(task.getRetryIntervalSeconds()));
        run.setRetryLog(Objects.toString(run.getRetryLog(), "") + "第 " + run.getAttempt() + " 次失败，" + reason + "\n");
        run.setMessage("等待第 " + run.getAttempt() + " 次重试，" + reason);
        return true;
    }

    void retry(long id) {
        Dispatch retry = transaction.execute(tx -> {
            TaskRun run = lockRun(id);
            if (!"RETRY_WAIT".equals(run.getStatus())
                    || run.getNextRetryTime().isAfter(LocalDateTime.now(SchedulingSql.ZONE))) {
                return null;
            }
            // 等待重试期间仍持有目标表的写入资格，继续使用原实例、业务日及窗口。
            SyncTask task = taskService.lock(run.getTaskId());
            run.setNextRetryTime(null);
            run.setAttempt(run.getAttempt() + 1);
            Dispatch next = prepare(task, run);
            require(runs.updateById(run) == 1, "保存重试失败");
            if (next.plan() != null) {
                reserveDelivery(id);
            } else {
                alerts.taskFinished(run, null);
            }
            return next;
        });
        dispatch(retry);
    }

    void reconcile(LocalDateTime now) {
        List<TaskRun> active = runs.selectList(lambdaQuery(TaskRun.class)
                .select(TaskRun::getId, TaskRun::getAttempt).in(TaskRun::getStatus, ACTIVE));
        if (!missingSince.isEmpty()) {
            missingSince.keySet().retainAll(active.stream().map(RunService::executionId).collect(Collectors.toSet()));
        }
        for (TaskRun run : active) {
            if (deliveries.containsKey(run.getId())) {
                continue;
            }
            try {
                reconcileOne(run, now);
            } catch (ResourceAccessException ex) {
                // 断连时暂停整轮查询，恢复后重新计算连续 404 的时间，保留原任务互斥。
                missingSince.clear();
                break;
            } catch (RuntimeException ex) {
                missingSince.remove(executionId(run));
                log.warn("更新实例 {} 失败，异常类型 {}", run.getId(), ex.getClass().getName());
            }
        }
    }

    private void reconcileOne(TaskRun run, LocalDateTime now) {
        long id = executionId(run);
        Snapshot snapshot;
        try {
            snapshot = worker.get(id);
        } catch (HttpClientErrorException.NotFound ex) {
            LocalDateTime since = missingSince.computeIfAbsent(id, key -> now);
            if (now.isBefore(since.plusSeconds(NOT_FOUND_GRACE_SECONDS))) {
                return;
            }
            markUnknown(run.getId(), id);
            missingSince.remove(id);
            return;
        }
        missingSince.remove(id);
        record(run.getId(), snapshot);
    }

    private void markUnknown(long id, long execution) {
        transaction.executeWithoutResult(tx -> {
            TaskRun run = lockRun(id);
            if (execution != executionId(run) || !ACTIVE.contains(run.getStatus())) {
                return;
            }
            // 404 不能证明进程已停止。保留最近一次计数和日志，等待人工确认后再释放目标表。
            run.setStatus("UNKNOWN");
            appendMessage(run, "执行器找不到该实例，结果待核对。请确认原进程已停止并核对目标数据");
            require(runs.updateById(run) == 1, "保存待核对状态失败");
            alerts.taskFinished(run, null);
        });
    }

    private static void appendMessage(TaskRun run, String message) {
        run.setMessage(message);
        String previous = Objects.toString(run.getLog(), "");
        run.setLog(previous.isEmpty() ? message : previous + "\n" + message);
    }
}
