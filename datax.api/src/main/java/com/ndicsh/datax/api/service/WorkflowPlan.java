package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.dto.WorkflowGraph.Edge;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 将画布的任意输入顺序规范为稳定的拓扑顺序。每个节点必须在开始到结束的路径上。 */
final class WorkflowPlan {
    private static final Set<String> BLOCKED_PARENT_STATES = Set.of("FAILED", "CANCELLED", "SKIPPED");

    private WorkflowPlan() {
    }

    static WorkflowGraph organize(List<Node> nodes, List<Edge> edges, Map<Long, String> taskNames) {
        Map<String, Node> byId = new LinkedHashMap<>(nodes.size());
        Map<String, List<String>> next = new HashMap<>(nodes.size());
        Map<String, Integer> incoming = new HashMap<>(nodes.size());
        Set<Long> used = new HashSet<>(nodes.size());
        int starts = 0;
        int ends = 0;
        for (Node node : nodes) {
            require(!byId.containsKey(node.id()), "节点编号重复");
            if ("TASK".equals(node.type())) {
                require(node.taskId() != null && taskNames.containsKey(node.taskId()), "同步任务不存在或不属于当前项目");
                require(used.add(node.taskId()), "同一工作流中不能重复使用同一同步任务");
                byId.put(node.id(), node.definition(taskNames.get(node.taskId())));
            } else {
                require(node.taskId() == null && node.external() == null, "开始和结束节点不能绑定任务");
                if ("START".equals(node.type())) {
                    starts++;
                } else {
                    require("END".equals(node.type()), "未知节点类型");
                    ends++;
                }
                byId.put(node.id(), node.definition(null));
            }
            incoming.put(node.id(), 0);
            next.put(node.id(), new ArrayList<>());
        }
        require(starts == 1 && ends == 1 && !used.isEmpty(), "需要一个开始、一个结束和至少一个同步任务");
        require(new HashSet<>(edges).size() == edges.size(), "存在重复连线");
        for (Edge edge : edges) {
            require(byId.containsKey(edge.source()) && byId.containsKey(edge.target()), "连线端点不存在");
            require(!edge.source().equals(edge.target()), "节点不能连接自身");
            next.get(edge.source()).add(edge.target());
            incoming.merge(edge.target(), 1, Integer::sum);
        }
        Queue<String> ready = new ArrayDeque<>();
        for (Node node : nodes) {
            WorkflowGraph.External external = node.external();
            if (external != null) {
                require(external.taskId() != null && taskNames.containsKey(external.taskId())
                        && !used.contains(external.taskId()), "外部上游必须是同项目、当前工作流之外的同步任务");
                require(external.block() != null, "请选择外部上游未就绪时的处理方式");
                require(external.waitMinutes() >= 0 && external.waitMinutes() <= 60, "外部上游等待时间须为 0 至 60 分钟");
                require(("SAME_DAY".equals(external.policy()) && external.hours() == null)
                        || ("RECENT".equals(external.policy()) && external.hours() != null
                        && external.hours() >= 1 && external.hours() <= 720), "请选择同业务日或最近 1 至 720 小时");
            }
            boolean start = "START".equals(node.type());
            require((incoming.get(node.id()) == 0) == start, "只有开始节点可以没有上游，且开始节点不能有入线");
            require(next.get(node.id()).isEmpty() == "END".equals(node.type()), "所有分支都要通往结束，且结束节点不能有出线");
            if (start) {
                ready.add(node.id());
            }
        }
        List<Node> ordered = new ArrayList<>(nodes.size());
        while (!ready.isEmpty()) {
            String id = ready.remove();
            ordered.add(byId.get(id));
            for (String child : next.get(id)) {
                if (incoming.merge(child, -1, Integer::sum) == 0) {
                    ready.add(child);
                }
            }
        }
        require(ordered.size() == nodes.size(), "工作流存在循环依赖");
        return new WorkflowGraph(ordered, edges);
    }

    /** 已有成功实例保留原编号，失败节点和依赖它的节点使用修正后的任务定义。 */
    static WorkflowGraph resume(WorkflowGraph snapshot, WorkflowGraph current) {
        return resume(snapshot, current, Set.of());
    }

    static WorkflowGraph resume(WorkflowGraph snapshot, WorkflowGraph current, Set<Long> rechecked) {
        String changed = "工作流节点或依赖已变化，请按当前定义重新运行";
        require(snapshot.nodes().size() == current.nodes().size()
                && new HashSet<>(snapshot.edges()).equals(new HashSet<>(current.edges())), changed);
        Map<String, Node> previous = new HashMap<>();
        snapshot.nodes().forEach(node -> previous.put(node.id(), node));
        List<Node> nodes = new ArrayList<>();
        boolean hasFailure = false;
        for (Node node : current.nodes()) {
            Node old = previous.get(node.id());
            require(old != null && node.type().equals(old.type())
                    && java.util.Objects.equals(node.taskId(), old.taskId())
                    && java.util.Objects.equals(node.external(), old.external()), changed);
            if ("START".equals(node.type())) {
                nodes.add(node.state(null, "SUCCEEDED", "开始续跑"));
            } else if ("TASK".equals(node.type()) && "SUCCEEDED".equals(old.status())) {
                require(old.runId() != null, "成功节点缺少原实例编号，无法续跑");
                nodes.add(node.definition(old.taskName()).state(old.runId(), "SUCCEEDED", "沿用原成功实例"));
            } else if (old.qualityBlocked()) {
                require(old.runId() != null && rechecked.contains(old.runId()),
                        "数据已写入，请使用重新校验并继续，避免重复同步");
                hasFailure = true;
                nodes.add(node.definition(old.taskName()).state(old.runId(), "SUCCEEDED", "强规则复检通过，沿用原同步实例"));
            } else {
                if ("TASK".equals(node.type())) {
                    require(BLOCKED_PARENT_STATES.contains(old.status()), "存在尚未结束的任务");
                    hasFailure |= !"SKIPPED".equals(old.status());
                }
                nodes.add(node.state(null, "WAITING", "等待上游"));
            }
        }
        require(hasFailure, "没有可续跑的失败节点");
        return new WorkflowGraph(nodes, current.edges());
    }

    /** 失败只阻断下游，其他独立分支继续执行。汇合点等待每条输入边。 */
    static Node evaluate(Node node, List<Node> parents, boolean cancelling) {
        if (!"WAITING".equals(node.status())) {
            return node;
        }
        if (cancelling) {
            return node.state(null, "SKIPPED", "工作流已取消");
        }
        if (parents.stream().anyMatch(p -> BLOCKED_PARENT_STATES.contains(p.status()))) {
            return node.state(null, "SKIPPED", "上游未成功");
        }
        if (parents.stream().anyMatch(p -> !"SUCCEEDED".equals(p.status()))) {
            return node;
        }
        return "TASK".equals(node.type()) ? node.state(null, "READY", "等待派发")
                : node.state(null, "SUCCEEDED", "已完成");
    }
}
