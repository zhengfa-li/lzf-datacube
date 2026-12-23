package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.mapper.BackfillMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.service.RunService.Dispatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 单批次按业务日串行，各日仍按工作流原拓扑并行。游标和当日实例在同一事务内提交。 */
@Service
public class BackfillService {
    private static final Logger log = LoggerFactory.getLogger(BackfillService.class);
    private static final Set<String> RUNNING = Set.of("QUEUED", "RUNNING", "CANCELLING", "RETRY_WAIT");
    private final BackfillMapper batches;
    private final TaskService tasks;
    private final RunService runs;
    private final WorkflowService flows;
    private final WorkflowStore store;
    private final CatalogService catalog;
    private final TransactionTemplate transactions;
    private final QualityService quality;
    private final WorkflowRecheck rechecks;
    private final TaskRunMapper taskRuns;

    public BackfillService(BackfillMapper batches, TaskService tasks, RunService runs,
                           WorkflowService flows, WorkflowStore store, CatalogService catalog,
                           TransactionTemplate transactions, QualityService quality, WorkflowRecheck rechecks,
                           TaskRunMapper taskRuns) {
        this.batches = batches;
        this.tasks = tasks;
        this.runs = runs;
        this.flows = flows;
        this.store = store;
        this.catalog = catalog;
        this.transactions = transactions;
        this.quality = quality;
        this.rechecks = rechecks;
        this.taskRuns = taskRuns;
    }

    public List<Backfill> list(long project, Long task, Long workflow) {
        List<Backfill> rows = batches.selectList(lambdaQuery(Backfill.class).eq(Backfill::getProjectId, project)
                .eq(task != null, Backfill::getTaskId, task).eq(workflow != null, Backfill::getWorkflowId, workflow)
                .orderByDesc(Backfill::getId).last("LIMIT 100"));
        var failed = rows.stream().filter(b -> "FAILED".equals(b.getStatus()))
                .collect(Collectors.toMap(Backfill::getId, b -> b));
        if (!failed.isEmpty()) {
            batches.selectList(lambdaQuery(Backfill.class).select(Backfill::getId, Backfill::getResumeOfId)
                    .eq(Backfill::getProjectId, project).in(Backfill::getResumeOfId, failed.keySet()))
                    .forEach(next -> failed.get(next.getResumeOfId()).setContinuedById(next.getId()));
            // 失败的单任务批次中，当日同步已经成功意味着被强规则拦截。一次查齐，避免解析进度文案。
            var ids = failed.values().stream().filter(b -> b.getTaskId() != null)
                    .map(Backfill::getCurrentRunId).filter(Objects::nonNull).toList();
            if (!ids.isEmpty()) {
                taskRuns.selectList(lambdaQuery(TaskRun.class).select(TaskRun::getId, TaskRun::getBackfillId)
                        .eq(TaskRun::getProjectId, project).eq(TaskRun::getTriggerType, "BACKFILL")
                        .eq(TaskRun::getStatus, "SUCCEEDED").in(TaskRun::getId, ids)).forEach(run -> {
                            Backfill batch = failed.get(run.getBackfillId());
                            if (batch != null && run.getId().equals(batch.getCurrentRunId())) {
                                batch.setQualityBlocked(true);
                            }
                        });
            }
        }
        return rows;
    }

    private Backfill lockFailed(long id) {
        Backfill old = lock(id);
        require("FAILED".equals(old.getStatus()), "仅失败批次可以继续补数据");
        catalog.lockProject(old.getProjectId());
        require(batches.selectOne(lambdaQuery(Backfill.class).select(Backfill::getId)
                .eq(Backfill::getResumeOfId, id).last("LIMIT 1 FOR UPDATE")) == null,
                "该批次已经续跑，请查看新的补数据记录");
        return old;
    }

    @Transactional(rollbackFor = Exception.class)
    public Backfill resume(long id) {
        Backfill old = lockFailed(id);
        boolean workflow = old.getWorkflowId() != null;
        if (!workflow && old.getCurrentRunId() != null) {
            require(!"SUCCEEDED".equals(runs.find(old.getCurrentRunId()).getStatus()),
                    "当日数据已写入，请先重新校验并继续，避免重复写入");
        }
        boolean recovered = workflow && flows.dayRecovered(id, old.getCurrentDate());
        if (workflow && !recovered) {
            flows.checkBackfillRetry(id, old.getCurrentDate());
        }
        LocalDate from = resumeDate(old, recovered);
        return submit(workflow ? old.getWorkflowId() : old.getTaskId(), workflow, from, old.getEndDate(), old);
    }

    /** 复检远端聚合不占批次锁。归档与续补共用事务，同一失败批次最多产生一个续批。 */
    public Backfill recheck(long id) {
        Backfill failed = CatalogService.get(batches, id);
        TaskRun run = writtenDay(failed);
        var checked = rechecks.evaluate(tasks.find(failed.getTaskId()), run, failed.getCurrentDate());
        Backfill next = transactions.execute(status -> {
            Backfill old = lockFailed(id);
            TaskRun original = writtenDay(old);
            require(run.getId().equals(original.getId()), "当日实例已改变，请刷新批次");
            SyncTask task = tasks.lock(old.getTaskId());
            if (!rechecks.archive(task, original, old.getCurrentDate(), checked)) {
                return null;
            }
            if (old.getCurrentDate().equals(old.getEndDate())) {
                return completedDay(old);
            }
            return submit(task.getId(), false, resumeDate(old, true), old.getEndDate(), old);
        });
        require(next != null, "强规则复检未通过，未派发任务，请查看数据质量中的复检记录");
        return next;
    }

    private TaskRun writtenDay(Backfill batch) {
        require("FAILED".equals(batch.getStatus()) && batch.getTaskId() != null && batch.getCurrentRunId() != null,
                "仅单任务补数据中被质量阻断的批次可复检");
        TaskRun run = runs.find(batch.getCurrentRunId());
        require("SUCCEEDED".equals(run.getStatus()) && "BACKFILL".equals(run.getTriggerType())
                && batch.getId().equals(run.getBackfillId()) && batch.getTaskId().equals(run.getTaskId())
                && batch.getProjectId().equals(run.getProjectId())
                && batch.getCurrentDate().equals(run.getBusinessDate()),
                "无法确认补数据当日实例已成功写入或业务日期不一致");
        return run;
    }

    private Backfill completedDay(Backfill old) {
        // 末日已完成，无下一天可派发。只归档复检成功的续批，原失败记录和同步实例保持不变。
        Backfill done = new Backfill();
        done.setProjectId(old.getProjectId());
        done.setTaskId(old.getTaskId());
        done.setTaskIds(old.getTaskIds());
        done.setName(old.getName());
        done.setResumeOfId(old.getId());
        done.setStartDate(old.getCurrentDate());
        done.setEndDate(old.getEndDate());
        done.setCurrentDate(old.getCurrentDate());
        done.setCurrentRunId(old.getCurrentRunId());
        done.setCompletedDays(1);
        done.setStatus("SUCCEEDED");
        done.setMessage("最后一天强规则复检通过，沿用原同步实例，全部业务日已完成");
        return CatalogService.save(batches, done);
    }

    static LocalDate resumeDate(Backfill old, boolean recovered) {
        LocalDate from = recovered ? old.getCurrentDate().plusDays(1) : old.getCurrentDate();
        require(!from.isBefore(old.getStartDate()) && !from.isAfter(old.getEndDate()),
                "该批次最后一天已经单独续跑成功，无需继续补数据");
        return from;
    }

    @Transactional(rollbackFor = Exception.class)
    public Backfill submit(long id, boolean workflow, LocalDate start, LocalDate end) {
        return submit(id, workflow, start, end, null);
    }

    private Backfill submit(long id, boolean workflow, LocalDate start, LocalDate end, Backfill prior) {
        require(!start.isAfter(end) && start.getYear() >= 1000 && !end.isAfter(SchedulingSql.yesterday())
                && end.isBefore(start.plusDays(31)), "请选择截至昨天、连续 1 至 31 天的业务日期");
        long project = workflow ? flows.find(id).getProjectId() : tasks.find(id).getProjectId();
        catalog.lockProject(project);
        Backfill batch = new Backfill();
        batch.setProjectId(project);
        if (prior != null) {
            CatalogService.checkProject(prior.getProjectId(), project);
            batch.setResumeOfId(prior.getId());
        }
        List<Long> ids;
        if (workflow) {
            Workflow flow = store.expand(store.lock(id));
            require(!store.busy(id), "工作流正在运行");
            flows.checkDependencies(flow.getNodes());
            batch.setWorkflowId(id);
            batch.setName(flow.getName());
            ids = flow.getNodes().stream().map(Node::taskId).filter(Objects::nonNull).distinct().sorted().toList();
        } else {
            batch.setTaskId(id);
            ids = List.of(id);
        }
        require(!ids.isEmpty(), "没有可补数据的任务");
        for (long taskId : ids) {
            SyncTask task = tasks.lock(taskId);
            CatalogService.checkProject(project, task.getProjectId());
            require(!tasks.busy(taskId), task.getName() + " 正在执行或补数据");
            store.checkTask(project, taskId, false);
            require("update".equals(task.getWriteMode()) && ("TIME".equals(task.getSyncMode())
                    || ("SQL".equals(task.getMappingMode()) && SchedulingSql.usesDate(task.getQuerySql()))),
                    task.getName() + " 需要使用按主键更新，且配置时间增量或含业务日期变量的 SQL");
            // 首日写入前，按补数据窗口检查全部节点的映射、目标主键和强规则。
            task.setBusinessDate(start);
            task.setBackfill(true);
            tasks.requireRunnable(task);
            if (!workflow) {
                batch.setName(task.getName());
            }
        }
        batch.setTaskIds(ids.stream().map(String::valueOf).collect(Collectors.joining(",", ",", ",")));
        batch.setStartDate(start);
        batch.setEndDate(end);
        batch.setCurrentDate(start);
        batch.setCompletedDays(0);
        batch.setStatus("QUEUED");
        batch.setMessage("等待补数据");
        return CatalogService.save(batches, batch);
    }

    private Backfill lock(long id) {
        Backfill batch = batches.selectOne(lambdaQuery(Backfill.class).eq(Backfill::getId, id).last("FOR UPDATE"));
        require(batch != null, "补数据批次不存在");
        return batch;
    }

    private void update(Backfill batch, String state, String message) {
        batch.setStatus(state);
        batch.setMessage(message);
        require(batches.updateById(batch) == 1, "保存补数据进度失败");
    }

    @Transactional(rollbackFor = Exception.class)
    public Backfill cancel(long id) {
        Backfill batch = lock(id);
        if (BackfillGuard.ACTIVE.contains(batch.getStatus())) {
            if (batch.getCurrentRunId() == null) {
                update(batch, "CANCELLED", "已取消");
            } else {
                update(batch, "CANCELLING", "正在取消当日实例");
            }
        }
        return batch;
    }

    private record Step(Dispatch dispatch, Long cancelTask, Long cancelFlow) {
    }

    @Scheduled(fixedDelay = 1500)
    public void advance() {
        var active = batches.selectList(lambdaQuery(Backfill.class).select(Backfill::getId)
                .in(Backfill::getStatus, BackfillGuard.ACTIVE).orderByAsc(Backfill::getId));
        for (Backfill item : active) {
            try {
                Step step = transactions.execute(tx -> step(lock(item.getId())));
                if (step == null) {
                    continue;
                }
                if (step.cancelTask() != null) {
                    runs.cancel(step.cancelTask());
                } else if (step.cancelFlow() != null) {
                    flows.cancel(step.cancelFlow());
                } else {
                    runs.dispatch(step.dispatch());
                }
            } catch (RuntimeException ex) {
                log.warn("推进补数据批次 {} 暂未完成，异常类型 {}", item.getId(), ex.getClass().getSimpleName());
            }
        }
    }

    private Step step(Backfill batch) {
        if (!BackfillGuard.ACTIVE.contains(batch.getStatus())) {
            return null;
        }
        boolean workflow = batch.getWorkflowId() != null;
        Long current = batch.getCurrentRunId();
        return current == null ? startDay(batch, workflow) : finishDay(batch, workflow, current);
    }

    private Step finishDay(Backfill batch, boolean workflow, long current) {
        TaskRun task = workflow ? null : runs.find(current);
        String status = workflow ? flows.instance(current).getStatus() : task.getStatus();
        if ("UNKNOWN".equals(status)) {
            String message = "请在运行记录核对实例 #" + current + " 是否已停止";
            if (!message.equals(batch.getMessage())) {
                update(batch, batch.getStatus(), message);
            }
            return null;
        }
        if ("CANCELLING".equals(batch.getStatus())) {
            if (RUNNING.contains(status)) {
                return new Step(null, workflow ? null : current, workflow ? current : null);
            }
            update(batch, "CANCELLED", "已停止补数据");
            return null;
        }
        if (RUNNING.contains(status)) {
            return null;
        }
        if (!"SUCCEEDED".equals(status)) {
            update(batch, "CANCELLED".equals(status) ? "CANCELLED" : "FAILED",
                    batch.getCurrentDate() + " 未成功，已停止后续日期，请查看实例 " + current);
            return null;
        }
        if (task != null && !qualityPassed(batch, task)) {
            return null;
        }
        batch.setCompletedDays(batch.getCompletedDays() + 1);
        if (batch.getCurrentDate().equals(batch.getEndDate())) {
            update(batch, "SUCCEEDED", "全部业务日已完成");
            return null;
        }
        batch.setCurrentDate(batch.getCurrentDate().plusDays(1));
        batch.setCurrentRunId(null);
        update(batch, "QUEUED", "等待下一业务日");
        return null;
    }

    private Step startDay(Backfill batch, boolean workflow) {
        Dispatch dispatch = null;
        try {
            if (workflow) {
                batch.setCurrentRunId(flows.start(batch.getWorkflowId(), false,
                        batch.getCurrentDate(), batch.getId()).getId());
            } else {
                dispatch = runs.reserve(batch.getTaskId(), false, false, batch.getCurrentDate(), batch.getId());
                if (dispatch == null) {
                    return null;
                }
                batch.setCurrentRunId(dispatch.run().getId());
            }
        } catch (BusinessException ex) {
            update(batch, "FAILED", ex.getMessage());
            return null;
        }
        update(batch, "RUNNING", "正在补 " + batch.getCurrentDate());
        return workflow ? null : new Step(dispatch, null, null);
    }

    private boolean qualityPassed(Backfill batch, TaskRun run) {
        var gate = quality.gate(run, batch.getTaskId());
        if (gate == QualityService.Gate.PASSED) {
            return true;
        }
        String progress = batch.getCurrentDate() + " 已写入，";
        if (gate.waiting(run)) {
            String waiting = progress + "等待数据质量强规则检测";
            if (!waiting.equals(batch.getMessage())) {
                update(batch, "RUNNING", waiting);
            }
        } else {
            String reason = gate == QualityService.Gate.BLOCKED ? "强规则未通过" : "强规则检测结果缺失";
            update(batch, "FAILED", progress + reason + "，已停止补数据，请重新校验并继续");
        }
        return false;
    }
}
