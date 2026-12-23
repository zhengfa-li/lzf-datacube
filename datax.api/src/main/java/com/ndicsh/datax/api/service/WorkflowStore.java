package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.WorkflowMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;
import static com.ndicsh.datax.api.service.BusinessException.require;

/** 序列化工作流快照，提供事务内的互斥和引用检查。 */
@Component
class WorkflowStore {
    static final String RUNNING = "RUNNING";
    static final String CANCELLING = "CANCELLING";
    static final Set<String> ACTIVE = Set.of(RUNNING, CANCELLING);
    private final ObjectMapper json;
    private final WorkflowMapper workflows;
    private final WorkflowRunMapper instances;

    public WorkflowStore(ObjectMapper json, WorkflowMapper workflows, WorkflowRunMapper instances) {
        this.json = json;
        this.workflows = workflows;
        this.instances = instances;
    }

    String encode(WorkflowGraph graph) {
        try {
            return json.writeValueAsString(graph);
        } catch (JacksonException e) {
            throw new BusinessException("工作流序列化失败", e);
        }
    }

    WorkflowGraph decode(String value) {
        try {
            return json.readValue(value, WorkflowGraph.class);
        } catch (JacksonException e) {
            throw new BusinessException("工作流数据损坏", e);
        }
    }

    Workflow expand(Workflow item) {
        WorkflowGraph graph = decode(item.getGraphJson());
        item.setNodes(graph.nodes());
        item.setEdges(graph.edges());
        return item;
    }

    WorkflowRun expand(WorkflowRun item) {
        WorkflowGraph graph = decode(item.getGraphJson());
        item.setNodes(graph.nodes());
        item.setEdges(graph.edges());
        return item;
    }

    Workflow lock(long id) {
        Workflow current = workflows.selectOne(lambdaQuery(Workflow.class)
                .eq(Workflow::getId, id).last("FOR UPDATE"));
        require(current != null, "工作流不存在或已删除");
        return current;
    }

    WorkflowRun lockRun(long id) {
        WorkflowRun current = instances.selectOne(lambdaQuery(WorkflowRun.class)
                .eq(WorkflowRun::getId, id).last("FOR UPDATE"));
        require(current != null, "工作流实例不存在");
        return current;
    }

    boolean busy(long workflowId) {
        return instances.exists(lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getWorkflowId, workflowId)
                .in(WorkflowRun::getStatus, ACTIVE));
    }

    List<WorkflowGraph.Node> scheduledReferences(long projectId, Long taskId) {
        return workflows.selectList(lambdaQuery(Workflow.class).eq(Workflow::getProjectId, projectId)
                        .eq(Workflow::getEnabled, true).select(Workflow::getGraphJson))
                .stream().map(row -> decode(row.getGraphJson())).flatMap(graph -> graph.nodes().stream())
                .filter(node -> taskId.equals(node.taskId())
                        || node.external() != null && taskId.equals(node.external().taskId())).toList();
    }

    void checkTask(long projectId, Long taskId, boolean deleting) {
        List<String> graphs = deleting
                ? workflows.selectList(lambdaQuery(Workflow.class).eq(Workflow::getProjectId, projectId)
                        .select(Workflow::getGraphJson)).stream().map(Workflow::getGraphJson).toList()
                : instances.selectList(lambdaQuery(WorkflowRun.class).eq(WorkflowRun::getProjectId, projectId)
                        .in(WorkflowRun::getStatus, ACTIVE).select(WorkflowRun::getGraphJson))
                        .stream().map(WorkflowRun::getGraphJson).toList();
        require(graphs.stream().map(this::decode).flatMap(g -> g.nodes().stream())
                .noneMatch(n -> taskId.equals(n.taskId()) || n.external() != null && taskId.equals(n.external().taskId())),
                deleting ? "该任务仍被工作流引用，请先移除对应节点或外部上游" : "使用此任务的工作流正在运行，暂时不能修改任务");
    }
}
