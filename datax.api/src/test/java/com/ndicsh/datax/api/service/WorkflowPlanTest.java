package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.dto.WorkflowGraph.Edge;
import com.ndicsh.datax.api.dto.WorkflowGraph.External;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowPlanTest {
    private final Node start = node("start", "START", null);
    private final Node end = node("end", "END", null);
    private final Node a = node("a", "TASK", 1L);
    private final Node b = node("b", "TASK", 2L);
    private final Node c = node("c", "TASK", 3L);
    private final List<Node> nodes = List.of(end, a, b, c, start);
    private final Map<Long, String> names = Map.of(1L, "任务一", 2L, "任务二", 3L, "汇合");
    private final List<Edge> edges = List.of(new Edge("start", "a"), new Edge("start", "b"),
            new Edge("a", "c"), new Edge("b", "c"), new Edge("c", "end"));

    private Node node(String id, String type, Long task) {
        return new Node(id, type, task, 20, 30, "客户端名称", 999L, "WAITING", "");
    }

    @Test
    void ordersParallelBranchesAndDiscardsClientState() {
        var graph = WorkflowPlan.organize(nodes, edges, names);
        assertEquals(List.of("start", "a", "b", "c", "end"), graph.nodes().stream().map(Node::id).toList());
        assertEquals("任务一", graph.nodes().get(1).taskName());
        assertTrue(graph.nodes().stream().allMatch(n -> n.runId() == null && n.status() == null));
    }

    @Test
    void waitsForEveryParentAndRunsOnce() {
        Node first = a.state(1L, "SUCCEEDED", "");
        Node second = b.state(2L, "RUNNING", "");
        assertEquals("WAITING", WorkflowPlan.evaluate(c, List.of(first, second), false).status());
        assertEquals("READY", WorkflowPlan.evaluate(c, List.of(first, b.state(2L, "SUCCEEDED", "")), false).status());
        assertSame(second, WorkflowPlan.evaluate(second, List.of(first), false));
    }

    @Test
    void externalRuleSurvivesDefinitionsVersionsAndRetryButCannotBeSilentlyRemoved() {
        External rule = new External(4L, "RECENT", 24, true, 60);
        Node task = new Node("a", "TASK", 1L, 20, 30, "客户端", 999L, "SUCCEEDED", "", false, rule)
                .waitingForExternal(1L, "客户端截止时间");
        var plan = WorkflowPlan.organize(List.of(start, task, b, c, end), edges,
                Map.of(1L, "任务一", 2L, "任务二", 3L, "汇合", 4L, "外部"));
        assertEquals(rule, plan.nodes().get(1).external());
        assertEquals(plan.nodes().get(1), VersionSnapshot.Node.from(task).restore().definition("任务一"));
        assertTrue(plan.nodes().stream().allMatch(n -> n.externalDeadline() == null));
        assertEquals(rule, VersionSnapshot.Node.from(task).restore().external());
        assertEquals(rule, task.blocked(45, "已写入").external());
        var failed = snapshot(task.state(null, "FAILED", "未就绪"), b.state(52L, "SUCCEEDED", ""));
        var retry = WorkflowPlan.resume(failed, plan);
        assertEquals(rule, retry.nodes().get(1).external());
        assertEquals("WAITING", retry.nodes().get(1).status());
        assertThrows(BusinessException.class, () -> WorkflowPlan.resume(failed, WorkflowPlan.organize(nodes, edges, names)));
    }

    @Test
    void oldExternalRulesDefaultToImmediateChecksAndFractionalMinutesAreRejected() throws JsonProcessingException {
        var json = new ObjectMapper();
        String legacy = "{\"taskId\":4,\"policy\":\"SAME_DAY\",\"block\":true}";
        assertEquals(new External(4L, "SAME_DAY", null, true, 0), json.readValue(legacy, External.class));
        String invalid = legacy.replace("}", ",\"waitMinutes\":0.5}");
        assertThrows(JsonProcessingException.class, () -> json.readValue(invalid, External.class));
    }

    @Test
    void externalRuleRejectsUnknownTasksMembersAndInvalidWindows() {
        var known = Map.of(1L, "任务一", 2L, "任务二", 3L, "汇合", 4L, "外部");
        for (var rule : List.of(new External(1L, "SAME_DAY", null, true), new External(2L, "SAME_DAY", null, true),
                new External(5L, "SAME_DAY", null, true), new External(4L, "SAME_DAY", 1, true),
                new External(4L, "SAME_DAY", null, false, -1), new External(4L, "RECENT", 2, true, 61),
                new External(4L, "RECENT", null, true), new External(4L, "RECENT", 721, false),
                new External(4L, "RECENT", 0, true), new External(4L, "OTHER", null, false))) {
            Node task = new Node("a", "TASK", 1L, 20, 30, null, null, null, null, false, rule);
            assertThrows(BusinessException.class, () -> WorkflowPlan.organize(List.of(start, task, b, c, end), edges, known));
        }
        Node invalid = new Node("start", "START", null, 0, 0, null, null, null, null, false,
                new External(4L, "SAME_DAY", null, true));
        assertThrows(BusinessException.class, () -> WorkflowPlan.organize(List.of(invalid, a, b, c, end), edges, known));
    }

    @Test
    void skipsOnFailureOrCancellation() {
        assertEquals("SKIPPED", WorkflowPlan.evaluate(c, List.of(a.state(1L, "FAILED", ""), b), false).status());
        assertEquals("SKIPPED", WorkflowPlan.evaluate(c, List.of(a, b), true).status());
    }

    private WorkflowGraph snapshot(Node first, Node second) {
        return new WorkflowGraph(List.of(start.state(null, "SUCCEEDED", ""), first, second,
                c.state(null, "SKIPPED", ""), end.state(null, "SKIPPED", "")), edges);
    }

    @Test
    void resumesFailedBranchesWithoutExecutingSuccessfulParents() {
        var before = snapshot(a.state(51L, "SUCCEEDED", ""), b.state(52L, "FAILED", ""));
        var resumed = WorkflowPlan.resume(before, WorkflowPlan.organize(nodes, edges, names));
        assertEquals(List.of("SUCCEEDED", "SUCCEEDED", "WAITING", "WAITING", "WAITING"),
                resumed.nodes().stream().map(Node::status).toList());
        assertEquals(51L, resumed.nodes().get(1).runId());
        assertTrue(resumed.nodes().subList(2, 5).stream().allMatch(n -> n.runId() == null));
        assertEquals("FAILED", before.nodes().get(2).status());
        assertEquals(52L, before.nodes().get(2).runId());
        assertEquals("WAITING", WorkflowPlan.evaluate(resumed.nodes().get(3),
                resumed.nodes().subList(1, 3), false).status());
    }

    @Test
    void recheckProtectsEveryCompletedWriteAndRetriesOnlyRealFailures() {
        var plan = WorkflowPlan.organize(nodes, edges, names);
        var blocked = a.blocked(51L, "已写入");
        var mixed = snapshot(blocked, b.state(52L, "FAILED", "连接失败"));
        assertThrows(BusinessException.class, () -> WorkflowPlan.resume(mixed, plan));
        var resumed = WorkflowPlan.resume(mixed, plan, Set.of(51L));
        assertEquals("SUCCEEDED", resumed.nodes().get(1).status());
        assertEquals(51L, resumed.nodes().get(1).runId());
        assertEquals("WAITING", resumed.nodes().get(2).status());
        var both = snapshot(blocked, b.blocked(52L, "已写入"));
        assertThrows(BusinessException.class, () -> WorkflowPlan.resume(both, plan, Set.of(51L)));
        var joined = WorkflowPlan.resume(both, plan, Set.of(51L, 52L));
        assertEquals(52L, joined.nodes().get(2).runId());
        assertEquals("READY", WorkflowPlan.evaluate(joined.nodes().get(3),
                joined.nodes().subList(1, 3), false).status());
        assertTrue(joined.nodes().stream().noneMatch(Node::qualityBlocked));
    }

    @Test
    void resumeRejectsGraphChangesAndUnfinishedBranches() {
        var before = snapshot(a.state(1L, "SUCCEEDED", ""), b.state(2L, "FAILED", ""));
        var chain = List.of(new Edge("start", "a"), new Edge("a", "b"), new Edge("b", "c"), new Edge("c", "end"));
        assertThrows(BusinessException.class, () -> WorkflowPlan.resume(before, WorkflowPlan.organize(nodes, chain, names)));
        var changed = List.of(start, node("b", "TASK", 1L), node("a", "TASK", 2L), c, end);
        assertThrows(BusinessException.class, () -> WorkflowPlan.resume(before, WorkflowPlan.organize(changed, edges, names)));
        var pending = snapshot(a.state(1L, "RUNNING", ""), b.state(2L, "FAILED", ""));
        assertThrows(BusinessException.class, () -> WorkflowPlan.resume(pending, WorkflowPlan.organize(nodes, edges, names)));
    }

    @Test
    void rejectsCyclesEvenWhenEveryNodeIsConnected() {
        var cycle = new java.util.ArrayList<>(edges);
        cycle.add(new Edge("c", "a"));
        assertThrows(BusinessException.class, () -> WorkflowPlan.organize(nodes, cycle, names));
    }

    @Test
    void rejectsIsolatedNodesDuplicateEdgesAndMissingTasks() {
        assertThrows(BusinessException.class, () -> WorkflowPlan.organize(nodes, edges.subList(1, 5), names));
        var duplicate = new java.util.ArrayList<>(edges);
        duplicate.add(edges.get(0));
        assertThrows(BusinessException.class, () -> WorkflowPlan.organize(nodes, duplicate, names));
        assertThrows(BusinessException.class, () -> WorkflowPlan.organize(nodes, edges, Map.of()));
    }
}
