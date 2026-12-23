package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 对已保存定义逐节点做只读检查，不占用执行通道或写入实例。 */
@Service
public class WorkflowPreflight {
    private static final Logger log = LoggerFactory.getLogger(WorkflowPreflight.class);
    private final WorkflowService workflows;
    private final WorkflowStore store;
    private final BackfillGuard backfills;
    private final TaskService tasks;
    private final JobFactory jobs;
    private final WorkflowUpstream upstream;
    private final SchemaCheckService schemas;
    private final QualityService quality;

    public WorkflowPreflight(WorkflowService workflows, WorkflowStore store, BackfillGuard backfills,
                             TaskService tasks, JobFactory jobs, WorkflowUpstream upstream,
                             SchemaCheckService schemas, QualityService quality) {
        this.workflows = workflows;
        this.store = store;
        this.backfills = backfills;
        this.tasks = tasks;
        this.jobs = jobs;
        this.upstream = upstream;
        this.schemas = schemas;
        this.quality = quality;
    }

    public record Report(LocalDate businessDate, List<String> errors, List<NodeCheck> nodes) {
    }

    public record NodeCheck(long taskId, String taskName, List<String> errors, List<String> warnings) {
    }

    public Report check(long id) {
        Workflow flow = workflows.find(id);
        LocalDate day = SchedulingSql.yesterday();
        List<String> errors = new ArrayList<>();
        if (store.busy(id) || backfills.usesWorkflow(id)) {
            errors.add("工作流正在执行或补数据，暂不能启动");
        }
        Map<Long, String> names = workflows.names(flow.getProjectId());
        List<Node> nodes = flow.getNodes();
        try {
            nodes = WorkflowPlan.organize(nodes, flow.getEdges(), names).nodes();
        } catch (BusinessException ex) {
            // 拓扑异常时仍检查其余可识别的任务。
            errors.add(ex.getMessage());
        }
        return new Report(day, errors, nodes.stream().filter(node -> node.taskId() != null)
                .map(node -> inspect(node, flow.getProjectId(), names, day)).toList());
    }

    private NodeCheck inspect(Node node, long projectId, Map<Long, String> names, LocalDate day) {
        long id = node.taskId();
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        try {
            require(names.containsKey(id), "同步任务不存在或不属于当前项目");
            SyncTask task = tasks.find(id);
            require(task.getProjectId() == projectId, "同步任务不属于当前项目");
            if (tasks.busy(id)) {
                errors.add("任务正在执行、等待重试、质量检测、补数据或结果待核对");
            }
            if (node.external() != null && names.containsKey(node.external().taskId())) {
                String issue = upstream.issue(node, projectId, day);
                if (issue != null) {
                    int minutes = node.external().waitMinutes();
                    if (minutes > 0) {
                        warnings.add(issue + "，运行时最多等待 " + minutes + " 分钟，超时后"
                                + (node.external().block() ? "阻断此分支" : "告警并继续"));
                    } else {
                        (node.external().block() ? errors : warnings).add(issue);
                    }
                }
            }
            task.setBusinessDate(day);
            task.setBackfill(false);
            if (task.getSchemaJson() == null || task.getSchemaJson().isBlank()) {
                warnings.add("尚未记录表结构基线，无法对比结构变化");
            }
            var watch = schemas.watch(task);
            JobFactory.Plan plan = jobs.build(task, true, watch);
            warnings.addAll(plan.schemaChanges());
            warnings.addAll(plan.mappingRisks());
            for (var rule : quality.enabled(id)) {
                try {
                    QualityCheck.validateScope(task, rule, watch.target(), watch::source);
                } catch (BusinessException ex) {
                    boolean strong = Boolean.TRUE.equals(rule.getStrongRule());
                    (strong ? errors : warnings).add("质量" + (strong ? "强" : "弱") + "规则 #"
                            + rule.getId() + "，" + ex.getMessage());
                }
            }
        } catch (BusinessException ex) {
            errors.add(ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("工作流预检任务 {} 异常 {}", id, ex.getClass().getSimpleName());
            errors.add("节点检查异常，请检查任务配置和数据源连接");
        }
        return new NodeCheck(id, names.getOrDefault(id, node.taskName()), errors, warnings);
    }
}
