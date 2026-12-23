package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.dto.WorkflowGraph.Input;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.dto.WorkflowRunSummary;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaUpdate;
import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.checkProject;
import static com.ndicsh.datax.api.service.CatalogService.get;
import static com.ndicsh.datax.api.service.CatalogService.save;
import static com.ndicsh.datax.api.service.CatalogService.text;

/** 工作流定义、调度触发与运行控制。 */
@Service
public class WorkflowService {
    private final WorkflowStore store;
    private final WorkflowMapper workflows;
    private final WorkflowRunMapper runs;
    private final SyncTaskMapper tasks;
    private final CatalogService catalog;
    private final BackfillGuard backfills;
    private final VersionStore versions;
    private final ResourceRecords records;
    private final AlertService alerts;
    private final WorkflowRecheck rechecks;
    private final TransactionTemplate transactions;
    private final TaskService taskService;

    public WorkflowService(WorkflowStore store, WorkflowMapper workflows, WorkflowRunMapper runs,
                           SyncTaskMapper tasks, CatalogService catalog, BackfillGuard backfills,
                           VersionStore versions, ResourceRecords records, AlertService alerts,
                           WorkflowRecheck rechecks, TransactionTemplate transactions, TaskService taskService) {
        this.store = store;
        this.workflows = workflows;
        this.runs = runs;
        this.tasks = tasks;
        this.catalog = catalog;
        this.backfills = backfills;
        this.versions = versions;
        this.records = records;
        this.alerts = alerts;
        this.rechecks = rechecks;
        this.transactions = transactions;
        this.taskService = taskService;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Workflow> list(long projectId) {
        var rows = workflows.selectList(lambdaQuery(Workflow.class).eq(Workflow::getProjectId, projectId)
                .orderByDesc(Workflow::getId)).stream().map(store::expand).toList();
        var current = versions.currentVersions(projectId, "WORKFLOW");
        rows.forEach(row -> row.setConfigVersion(current.getOrDefault(row.getId(), 1)));
        return rows;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Workflow find(long id) {
        Workflow item = store.expand(get(workflows, id));
        int version = versions.latest(new VersionStore.Key(item.getProjectId(), "WORKFLOW", id));
        item.setConfigVersion(Math.max(1, version));
        return item;
    }

    Map<Long, String> names(long projectId) {
        return tasks.selectList(lambdaQuery(SyncTask.class).select(SyncTask::getId, SyncTask::getName)
                .eq(SyncTask::getProjectId, projectId)).stream()
                .collect(Collectors.toMap(SyncTask::getId, SyncTask::getName));
    }

    /** 来源含 SQL 联表。运行时还要核对实际产出版本，避免上游改过目标表后沿用旧结果。 */
    boolean matchesUpstream(Node node, Integer outputVersion) {
        SyncTask consumer = taskService.find(node.taskId());
        SyncTask producer = taskService.find(node.external().taskId());
        if (!taskService.matchesUpstream(consumer, producer)) {
            return false;
        }
        if (outputVersion == null) {
            return true;
        }
        var key = new VersionStore.Key(producer.getProjectId(), "TASK", producer.getId());
        var output = (VersionSnapshot.Task) versions.read(key, outputVersion);
        return producer.getTargetId().equals(output.targetId()) && producer.getTargetTable().equals(output.targetTable());
    }

    public Workflow saveDefinition(Long id, Input input) {
        boolean enabled = Boolean.TRUE.equals(input.enabled());
        String cron = text(input.cron());
        require(!enabled || !cron.isEmpty(), "启用调度需要填写 Cron");
        if (enabled) {
            TaskService.nextTime(cron, LocalDateTime.now(SchedulingSql.ZONE));
        }
        Map<Long, Integer> checked = enabled ? checkNodes(input.projectId(),
                WorkflowPlan.organize(input.nodes(), input.edges(), names(input.projectId())), false) : Map.of();
        return transactions.execute(status -> saveDefinition(id, input, checked));
    }

    /** 外部元数据访问放在项目锁之前，持锁后再次核对各节点版本。 */
    private Map<Long, Integer> checkNodes(long projectId, WorkflowGraph graph, boolean manual) {
        var current = versions.currentVersions(projectId, "TASK");
        Map<Long, Integer> checked = new HashMap<>();
        for (Node node : graph.nodes()) {
            if (node.taskId() == null) {
                continue;
            }
            long id = node.taskId();
            try {
                if (manual) {
                    taskService.checkManualRun(id);
                } else {
                    taskService.requireRunnable(taskService.find(id));
                }
                checked.put(id, current.getOrDefault(id, 1));
            } catch (BusinessException ex) {
                throw new BusinessException("节点「" + node.taskName() + "」" + ex.getMessage(), ex);
            }
        }
        return checked;
    }

    private void checkVersions(long projectId, Map<Long, Integer> checked) {
        if (!checked.isEmpty()) {
            var current = versions.currentVersions(projectId, "TASK");
            checked.forEach((id, version) -> require(version.equals(current.getOrDefault(id, 1)),
                    "校验期间任务 #" + id + " 已更新，请刷新后重试"));
        }
    }

    void checkDependencies(List<Node> nodes) {
        for (Node node : nodes) {
            require(node.external() == null || matchesUpstream(node, null),
                    "节点「" + node.taskName() + "」的外部上游必须写入该节点的来源表");
        }
    }

    private Workflow saveDefinition(Long id, Input input, Map<Long, Integer> checked) {
        catalog.lockProject(input.projectId());
        checkVersions(input.projectId(), checked);
        Workflow before = null;
        int version = 0;
        if (id != null) {
            before = store.expand(store.lock(id));
            checkProject(input.projectId(), before.getProjectId());
            version = versions.checkEdit(new VersionStore.Key(input.projectId(), "WORKFLOW", id), input.configVersion());
            require(!store.busy(id) && !backfills.usesWorkflow(id), "运行或补数据中的工作流不可修改");
        }
        require(!workflows.exists(lambdaQuery(Workflow.class).eq(Workflow::getProjectId, input.projectId())
                .eq(Workflow::getName, text(input.name())).ne(id != null, Workflow::getId, id)), "工作流名称已存在");
        WorkflowGraph graph = WorkflowPlan.organize(input.nodes(), input.edges(), names(input.projectId()));
        checkDependencies(graph.nodes());
        Workflow flow = new Workflow();
        flow.setId(id);
        flow.setProjectId(input.projectId());
        flow.setName(text(input.name()));
        flow.setDescription(text(input.description()));
        flow.setGraphJson(store.encode(graph));
        flow.setCron(text(input.cron()));
        flow.setEnabled(Boolean.TRUE.equals(input.enabled()));
        if (!flow.getCron().isEmpty()) {
            LocalDateTime next = TaskService.nextTime(flow.getCron(), LocalDateTime.now(SchedulingSql.ZONE));
            flow.setNextRunTime(flow.getEnabled() ? next : null);
        }
        Workflow saved = store.expand(save(workflows, flow));
        versions.recordWorkflow(before, saved, version);
        return saved;
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(long id) {
        catalog.lockProject(get(workflows, id).getProjectId());
        Workflow current = store.lock(id);
        require(!store.busy(id) && !backfills.usesWorkflow(id), "请先停止工作流和补数据");
        records.remove(current.getProjectId(), "WORKFLOW", id);
        require(workflows.deleteById(id) == 1, "删除工作流失败");
    }

    public List<WorkflowRun> history(long projectId, Long workflowId) {
        return runs.selectList(lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getProjectId, projectId)
                .eq(workflowId != null, WorkflowRun::getWorkflowId, workflowId)
                .orderByDesc(WorkflowRun::getId).last("LIMIT 100")).stream().map(store::expand).toList();
    }

    public WorkflowRun instance(long id) {
        return store.expand(get(runs, id));
    }

    public List<WorkflowRunSummary> latest(long projectId) {
        return runs.selectLatestByProject(projectId);
    }

    public WorkflowRun start(long id, boolean scheduled) {
        if (scheduled) {
            return transactions.execute(status -> start(id, true, null, null));
        }
        Workflow flow = transactions.execute(status -> find(id));
        var checked = checkNodes(flow.getProjectId(), currentGraph(flow), true);
        return transactions.execute(status -> {
            catalog.lockProject(flow.getProjectId());
            versions.checkEdit(new VersionStore.Key(flow.getProjectId(), "WORKFLOW", id), flow.getConfigVersion());
            checkVersions(flow.getProjectId(), checked);
            return start(id, false, null, null);
        });
    }

    WorkflowRun start(long id, boolean scheduled, LocalDate date, Long backfillId) {
        catalog.lockProject(get(workflows, id).getProjectId());
        Workflow flow = store.lock(id);
        LocalDateTime now = LocalDateTime.now(SchedulingSql.ZONE);
        if (scheduled) {
            if (!flow.getEnabled() || flow.getNextRunTime() == null || flow.getNextRunTime().isAfter(now)) {
                return null;
            }
            int updated = workflows.update(lambdaUpdate(Workflow.class).eq(Workflow::getId, id)
                    .set(Workflow::getNextRunTime, TaskService.nextTime(flow.getCron(), now)));
            require(updated == 1, "更新工作流调度时间失败");
        }
        if (store.busy(id) || (backfillId == null && backfills.usesWorkflow(id))) {
            require(scheduled, "此工作流已有运行实例");
            alerts.checkSchedule(flow, now, "工作流运行中或正在补数据");
            return null;
        }
        WorkflowGraph plan = currentGraph(flow);
        if (!scheduled) {
            checkDependencies(plan.nodes());
        }
        if (plan.nodes().stream().anyMatch(n -> n.taskId() != null && backfills.usesTask(n.taskId(), backfillId))) {
            require(scheduled, "工作流任务正在补数据");
            alerts.checkSchedule(flow, now, "工作流内任务正在补数据");
            return null;
        }
        if (scheduled) {
            alerts.checkSchedule(flow, now, null);
        }
        List<Node> nodes = plan.nodes().stream().map(n -> "START".equals(n.type())
                ? n.state(null, "SUCCEEDED", "已开始") : n.state(null, "WAITING", "等待上游")).toList();
        WorkflowRun run = newRun(flow, new WorkflowGraph(nodes, plan.edges()), now);
        run.setTriggerType(backfillId != null ? "BACKFILL" : scheduled ? "CRON" : "MANUAL");
        run.setBackfillId(backfillId);
        run.setBusinessDate(date != null ? date : scheduled
                ? flow.getNextRunTime().toLocalDate().minusDays(1) : SchedulingSql.yesterday());
        run.setPlannedTime(scheduled ? flow.getNextRunTime() : null);
        run.setMessage("工作流执行中");
        return store.expand(save(runs, run));
    }

    private WorkflowGraph currentGraph(Workflow flow) {
        store.expand(flow);
        return WorkflowPlan.organize(flow.getNodes(), flow.getEdges(), names(flow.getProjectId()));
    }

    private WorkflowRun newRun(Workflow flow, WorkflowGraph graph, LocalDateTime now) {
        WorkflowRun run = new WorkflowRun();
        run.setWorkflowId(flow.getId());
        run.setProjectId(flow.getProjectId());
        run.setWorkflowName(flow.getName());
        run.setGraphJson(store.encode(graph));
        run.setConfigVersion(versions.forRun(flow));
        run.setStartTime(now);
        run.setStatus(WorkflowStore.RUNNING);
        return run;
    }

    boolean dayRecovered(long batchId, LocalDate date) {
        return runs.exists(lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getBackfillId, batchId)
                .eq(WorkflowRun::getBusinessDate, date).eq(WorkflowRun::getStatus, "SUCCEEDED"));
    }

    /** 补数按整天重跑，先处理该日最近一次失败实例中已写入的质量阻断节点。 */
    void checkBackfillRetry(long batchId, LocalDate date) {
        WorkflowRun failed = runs.selectOne(lambdaQuery(WorkflowRun.class)
                .select(WorkflowRun::getId, WorkflowRun::getGraphJson)
                .eq(WorkflowRun::getBackfillId, batchId).eq(WorkflowRun::getBusinessDate, date)
                .eq(WorkflowRun::getStatus, "FAILED").orderByDesc(WorkflowRun::getId).last("LIMIT 1"));
        if (failed != null && store.decode(failed.getGraphJson()).nodes().stream().anyMatch(Node::qualityBlocked)) {
            throw new BusinessException(date + " 已写入但质量检测阻断，请先对工作流实例 #"
                    + failed.getId() + " 重新校验并继续，成功后再继续补数据");
        }
    }

    /** 续跑创建独立实例，保留原日期与补数据语义，不修改原历史或补数游标。 */
    @Transactional(rollbackFor = Exception.class)
    public WorkflowRun resume(long instanceId) {
        return resume(get(runs, instanceId), Map.of());
    }

    /** 远端只读查询放在项目锁外。未通过时只提交检测结果，不消费原失败实例。 */
    public WorkflowRun recheck(long instanceId) {
        WorkflowRun failed = instance(instanceId);
        require("FAILED".equals(failed.getStatus()), "仅失败的工作流实例可以复检");
        checkProject(failed.getProjectId(), get(workflows, failed.getWorkflowId()).getProjectId());
        Map<Long, List<QualityResult>> checked = rechecks.evaluate(failed);
        WorkflowRun next = transactions.execute(status -> resume(failed, checked));
        require(next != null, "强规则复检未通过，未派发任务，请查看数据质量中的复检记录");
        return next;
    }

    private WorkflowRun resume(WorkflowRun failed, Map<Long, List<QualityResult>> checked) {
        long instanceId = failed.getId();
        require("FAILED".equals(failed.getStatus()), "仅失败的工作流实例可以续跑");
        catalog.lockProject(failed.getProjectId());
        Workflow flow = store.lock(failed.getWorkflowId());
        require(failed.getBackfillId() == null || !backfills.continued(failed.getBackfillId()),
                "该补数据批次已从断点继续，请查看新批次");
        checkProject(failed.getProjectId(), flow.getProjectId());
        require(!store.busy(flow.getId()) && !backfills.usesWorkflow(flow.getId()), "该工作流正在运行或补数据");
        // 锁定读取，防止并发续跑重复消费同一份历史。
        require(runs.selectOne(lambdaQuery(WorkflowRun.class).select(WorkflowRun::getId)
                .eq(WorkflowRun::getResumeOfId, instanceId).ne(WorkflowRun::getStatus, "CANCELLED")
                .last("LIMIT 1 FOR UPDATE")) == null, "该实例已经续跑，请查看新的运行历史");
        WorkflowGraph plan = WorkflowPlan.resume(store.decode(failed.getGraphJson()), currentGraph(flow), checked.keySet());
        for (Node node : plan.nodes()) {
            if (node.taskId() != null && "WAITING".equals(node.status())) {
                require(!backfills.usesTask(node.taskId(), null), "待续跑的任务正在补数据");
            } else if (node.runId() != null && "SUCCEEDED".equals(node.status())
                    && !checked.containsKey(node.runId())) {
                rechecks.verifyReuse(failed, node);
            }
        }
        if (!checked.isEmpty() && !rechecks.archive(failed, checked)) {
            return null;
        }
        WorkflowRun next = newRun(flow, plan, LocalDateTime.now(SchedulingSql.ZONE));
        next.setTriggerType(checked.isEmpty() ? "RESUME" : "RECHECK");
        next.setResumeOfId(instanceId);
        next.setBackfillId(failed.getBackfillId());
        next.setBusinessDate(failed.getBusinessDate() == null
                ? failed.getStartTime().toLocalDate().minusDays(1) : failed.getBusinessDate());
        next.setMessage((checked.isEmpty() ? "" : "强规则复检通过，") + "从实例 #" + instanceId + " 续跑");
        return store.expand(save(runs, next));
    }

    @Transactional(rollbackFor = Exception.class)
    public WorkflowRun cancel(long id) {
        WorkflowRun run = store.lockRun(id);
        if (WorkflowStore.RUNNING.equals(run.getStatus())) {
            run.setStatus(WorkflowStore.CANCELLING);
            run.setMessage("正在停止各分支");
            require(runs.updateById(run) == 1, "提交工作流取消请求失败");
        }
        return store.expand(run);
    }
}
