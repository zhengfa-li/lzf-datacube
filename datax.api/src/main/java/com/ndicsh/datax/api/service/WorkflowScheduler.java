package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import com.ndicsh.datax.api.service.RunService.Dispatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 保留工作流实例快照，服务重启后按已关联的子实例继续推进。 */
@Component
class WorkflowScheduler {
    private static final Logger log = LoggerFactory.getLogger(WorkflowScheduler.class);
    private static final long TICK_INTERVAL_MILLIS = 1_000L;
    private static final Set<String> EXECUTING = TargetWriteGuard.OCCUPIED;
    private static final DateTimeFormatter DEADLINE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(SchedulingSql.ZONE);
    private final WorkflowService service;
    private final WorkflowStore store;
    private final WorkflowMapper workflows;
    private final WorkflowRunMapper instances;
    private final RunService runs;
    private final TaskRunMapper taskRuns;
    private final TransactionTemplate transaction;
    private final AlertService alerts;
    private final QualityService quality;
    private final WorkflowUpstream upstream;
    private final int parallelism;

    public WorkflowScheduler(WorkflowService service, WorkflowStore store, WorkflowMapper workflows,
                             WorkflowRunMapper instances, RunService runs, TaskRunMapper taskRuns,
                             TransactionTemplate transaction, AlertService alerts, QualityService quality,
                             WorkflowUpstream upstream, @Value("${datax.parallelism}") int parallelism) {
        if (parallelism < 1) {
            throw new IllegalArgumentException("datax.parallelism 必须大于 0");
        }
        this.service = service;
        this.store = store;
        this.workflows = workflows;
        this.instances = instances;
        this.runs = runs;
        this.taskRuns = taskRuns;
        this.transaction = transaction;
        this.alerts = alerts;
        this.quality = quality;
        this.upstream = upstream;
        this.parallelism = parallelism;
    }

    @Scheduled(fixedDelay = TICK_INTERVAL_MILLIS)
    public void tick() {
        var due = workflows.selectList(lambdaQuery(Workflow.class).select(Workflow::getId)
                .eq(Workflow::getEnabled, true).le(Workflow::getNextRunTime, LocalDateTime.now(SchedulingSql.ZONE))
                .orderByAsc(Workflow::getNextRunTime).last("LIMIT 32"));
        for (Workflow flow : due) {
            try {
                service.start(flow.getId(), true);
            } catch (RuntimeException e) {
                log.warn("工作流 {} 定时调度异常 {}", flow.getId(), e.getClass().getSimpleName());
            }
        }
        var active = instances.selectList(lambdaQuery(WorkflowRun.class).select(WorkflowRun::getId)
                .in(WorkflowRun::getStatus, WorkflowStore.ACTIVE).orderByAsc(WorkflowRun::getId));
        for (WorkflowRun instance : active) {
            try {
                advance(instance.getId());
            } catch (RuntimeException e) {
                log.warn("工作流实例 {} 推进异常 {}，下轮继续", instance.getId(), e.getClass().getSimpleName());
            }
        }
    }

    private void advance(long id) {
        // 子实例编号和节点快照在同一事务中提交。网络调用放在提交之后。
        List<Dispatch> submissions = new ArrayList<>();
        List<Long> cancellations = new ArrayList<>();
        transaction.executeWithoutResult(tx -> step(id, submissions, cancellations));
        for (Dispatch dispatch : submissions) {
            try {
                // 前一分支的 HTTP 调用期间用户可能已取消，未发出的任务直接在本地结束。
                if (instances.exists(lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getId, id)
                        .eq(WorkflowRun::getStatus, WorkflowStore.RUNNING))) {
                    runs.dispatch(dispatch);
                } else {
                    runs.cancelBeforeDispatch(dispatch);
                }
            } catch (RuntimeException e) {
                runs.abandonDispatch(dispatch);
                log.warn("子实例 {} 派发结果待对账，异常类型 {}", dispatch.run().getId(), e.getClass().getName());
            }
        }
        for (Long runId : cancellations) {
            try {
                runs.cancel(runId);
            } catch (RuntimeException e) {
                log.warn("子实例 {} 取消尚未确认，异常类型 {}", runId, e.getClass().getName());
            }
        }
    }

    private Map<Long, TaskRun> executingRuns(WorkflowGraph graph) {
        List<Long> ids = graph.nodes().stream().filter(n -> EXECUTING.contains(n.status()))
                .map(Node::runId).toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return taskRuns.selectList(lambdaQuery(TaskRun.class)
                .select(TaskRun::getId, TaskRun::getStatus, TaskRun::getMessage, TaskRun::getEndTime,
                        TaskRun::getQualitySnapshot, TaskRun::getQualityDeadline, TaskRun::getTargetKey)
                .in(TaskRun::getId, ids))
                .stream().collect(Collectors.toMap(TaskRun::getId, Function.identity()));
    }

    // 同步结果先提交，再异步推进工作流。强规则已完成前不得把成功状态传给子节点。
    private Node completedNode(Node node, TaskRun task) {
        QualityService.Gate gate = quality.gate(task, node.taskId());
        if (gate == QualityService.Gate.BLOCKED) {
            return node.blocked(task.getId(), "同步已写入，数据质量强规则未通过，已阻止下游执行");
        }
        if (gate == QualityService.Gate.PENDING) {
            if (gate.waiting(task)) {
                return node.state(task.getId(), "RUNNING", "已写入，等待数据质量强规则检测");
            }
            return node.blocked(task.getId(), "同步已写入，强规则检测结果缺失，已阻止下游执行");
        }
        return node.state(task.getId(), task.getStatus(), task.getMessage());
    }

    private void step(long id, List<Dispatch> submissions, List<Long> cancellations) {
        WorkflowRun run = store.lockRun(id);
        if (!WorkflowStore.ACTIVE.contains(run.getStatus())) {
            return;
        }
        boolean cancelling = WorkflowStore.CANCELLING.equals(run.getStatus());
        WorkflowGraph graph = store.decode(run.getGraphJson());
        Map<Long, TaskRun> states = executingRuns(graph);
        int slots = parallelism - taskRuns.selectCount(lambdaQuery(TaskRun.class)
                .in(TaskRun::getStatus, "QUEUED", "RUNNING")).intValue();
        Map<String, Node> updated = new LinkedHashMap<>(graph.nodes().size());
        for (Node previous : graph.nodes()) {
            Node node = previous;
            if (EXECUTING.contains(previous.status())) {
                TaskRun current = states.get(previous.runId());
                node = current == null ? previous.state(previous.runId(), "FAILED", "子实例不存在")
                        : previous.state(current.getId(), current.getStatus(), current.getMessage());
                if (!cancelling && current != null && "SUCCEEDED".equals(current.getStatus())) {
                    node = completedNode(previous, current);
                }
                // 结果待核对时保留工作流和写入占用，重复发取消请求无法确认原进程是否已结束。
                if (cancelling && EXECUTING.contains(node.status()) && !"UNKNOWN".equals(node.status())) {
                    cancellations.add(node.runId());
                }
            } else if ("WAITING".equals(previous.status())) {
                List<Node> parents = graph.edges().stream().filter(e -> e.target().equals(previous.id()))
                        .map(e -> updated.get(e.source())).toList();
                node = WorkflowPlan.evaluate(previous, parents, cancelling);
                if ("READY".equals(node.status())) {
                    node = checkUpstream(previous, run, slots > 0);
                }
            }
            // 超时告警与 READY 状态在同一事务提交。通道满时保留放行决定，避免重复告警。
            if ("READY".equals(node.status())) {
                if (cancelling) {
                    node = node.state(null, "SKIPPED", "工作流已取消");
                } else if (slots > 0) {
                    node = reserve(node, submissions, run);
                    if (EXECUTING.contains(node.status())) {
                        slots--;
                    }
                }
            }
            updated.put(node.id(), node);
        }
        List<Node> nodes = List.copyOf(updated.values());
        boolean changed = !nodes.equals(graph.nodes());
        if (changed) {
            run.setGraphJson(store.encode(new WorkflowGraph(nodes, graph.edges())));
        }
        boolean finished = nodes.stream()
                .noneMatch(n -> EXECUTING.contains(n.status()) || "WAITING".equals(n.status())
                        || "READY".equals(n.status()));
        if (finished) {
            finish(run, nodes, cancelling);
            alerts.workflowFinished(run);
        }
        if (finished || changed) {
            require(instances.updateById(run) == 1, "保存工作流进度失败");
        }
    }

    private static void finish(WorkflowRun run, List<Node> nodes, boolean cancelling) {
        if (cancelling) {
            run.setStatus("CANCELLED");
            run.setMessage("工作流已取消");
        } else if (nodes.stream().allMatch(n -> "SUCCEEDED".equals(n.status()))) {
            run.setStatus("SUCCEEDED");
            run.setMessage("所有节点执行成功");
        } else {
            run.setStatus("FAILED");
            run.setMessage(nodes.stream().filter(n -> n.external() != null && n.runId() == null
                            && "FAILED".equals(n.status())).map(Node::message).findFirst()
                    .orElse("有节点未成功，依赖该节点的分支已跳过"));
        }
        run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
    }

    /** 内部依赖完成后才开始等外部产出。等待期间不预留子实例，重启后按原截止时间继续判断。 */
    private Node checkUpstream(Node node, WorkflowRun parent, boolean hasSlot) {
        boolean canWait = node.external() != null && node.external().waitMinutes() > 0
                && parent.getBackfillId() == null && parent.getResumeOfId() == null
                && ("MANUAL".equals(parent.getTriggerType()) || "CRON".equals(parent.getTriggerType()));
        if (!hasSlot && !canWait) {
            return node.state(null, "WAITING", "等待执行通道");
        }
        String issue = node.external() == null ? null
                : upstream.issue(node, parent.getProjectId(), parent.getBusinessDate());
        if (issue == null) {
            return hasSlot ? node.state(null, "READY", "等待派发") : node.state(null, "WAITING", "等待执行通道");
        }
        String reason = "节点「" + node.taskName() + "」" + issue;
        if (canWait) {
            long now = System.currentTimeMillis();
            if (node.externalDeadline() == null) {
                long deadline = now + TimeUnit.MINUTES.toMillis(node.external().waitMinutes());
                String deadlineText = DEADLINE_TIME.format(Instant.ofEpochMilli(deadline));
                return node.waitingForExternal(deadline, issue + "，等待至 " + deadlineText);
            }
            if (now < node.externalDeadline()) {
                return node;
            }
            reason += "，等待超时";
        }
        if (node.external().block()) {
            return node.state(null, "FAILED", reason + "，已阻止派发");
        }
        alerts.raise(parent.getProjectId(), "DEPENDENCY", "WORKFLOW", parent.getWorkflowId(),
                parent.getId(), parent.getWorkflowName(), reason + "，按配置继续执行");
        return node.state(null, "READY", "外部上游未就绪，已告警，等待执行通道");
    }

    private Node reserve(Node node, List<Dispatch> submissions, WorkflowRun parent) {
        try {
            Dispatch dispatch = parent.getBusinessDate() == null ? runs.reserve(node.taskId(), false, true)
                    : runs.reserve(node.taskId(), false, true, parent.getBusinessDate(), parent.getBackfillId());
            if (dispatch == null) {
                return node.state(null, "READY", "等待目标表完成质量检测");
            }
            TaskRun run = dispatch.run();
            if (dispatch.plan() != null) {
                submissions.add(dispatch);
            }
            return node.state(run.getId(), run.getStatus(), run.getMessage());
        } catch (BusinessException e) {
            return node.state(null, "FAILED", e.getMessage());
        }
    }
}
