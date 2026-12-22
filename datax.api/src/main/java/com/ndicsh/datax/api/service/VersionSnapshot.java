package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;

import java.util.List;
import java.util.Objects;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 只允许保存定义字段。连接信息、运行结果和增量位点不进入版本。 */
final class VersionSnapshot {
    private VersionSnapshot() {
    }

    record Task(String name, String description, Long sourceId, String sourceTable, Long targetId,
                String targetTable, String mappingMode, String querySql, List<Mapping> mappings,
                String syncMode, String watermarkColumn, String writeMode, Integer channel,
                Integer timeoutSeconds, Integer retryCount, Integer retryIntervalSeconds,
                String cron, Boolean enabled, Integer delayMinutes, Integer lookbackMinutes, String splitPk) {
        Task {
            // 兼容早期任务版本，保留原窗口和单路读取行为。
            delayMinutes = Objects.requireNonNullElse(delayMinutes, 0);
            lookbackMinutes = Objects.requireNonNullElse(lookbackMinutes, 0);
            splitPk = Objects.requireNonNullElse(splitPk, "");
        }

        static Task from(SyncTask task) {
            return new Task(task.getName(), task.getDescription(), task.getSourceId(), task.getSourceTable(),
                    task.getTargetId(), task.getTargetTable(), task.getMappingMode(), task.getQuerySql(),
                    task.getMappings(), task.getSyncMode(), task.getWatermarkColumn(), task.getWriteMode(),
                    task.getChannel(), task.getTimeoutSeconds(), task.getRetryCount(), task.getRetryIntervalSeconds(),
                    task.getCron(), task.getEnabled(), task.getDelayMinutes(), task.getLookbackMinutes(),
                    task.getSplitPk());
        }

        TaskInput restore(SyncTask current, VersionService.Rollback request) {
            require(Objects.equals(syncMode, current.getSyncMode()),
                    "同步模式已变化，请先编辑任务并核对增量位点");
            boolean changed = !"FULL".equals(syncMode) && !TaskService.sameRange(current, sourceId, sourceTable,
                    targetId, targetTable, watermarkColumn);
            String action = changed ? request.watermarkAction() : null;
            require(!changed || action != null, "增量范围已变化，请核对增量位点并选择保留或重新指定起点");
            String cursor = current.getWatermark();
            return new TaskInput(current.getProjectId(), name, sourceId, sourceTable, targetId, targetTable,
                    mappingMode, querySql, mappings, syncMode, watermarkColumn,
                    "RESET".equals(action) ? request.watermark() : cursor,
                    changed ? request.expectedWatermark() : cursor,
                    writeMode, channel, timeoutSeconds, cron, enabled, description, retryCount, retryIntervalSeconds,
                    delayMinutes, lookbackMinutes, action, splitPk, request.expectedVersion());
        }
    }

    record Node(String id, String type, Long taskId, Integer x, Integer y, WorkflowGraph.External external) {
        static Node from(WorkflowGraph.Node node) {
            return new Node(node.id(), node.type(), node.taskId(), node.x(), node.y(), node.external());
        }

        WorkflowGraph.Node restore() {
            return new WorkflowGraph.Node(id, type, taskId, x, y, null, null, null, null, false, external);
        }
    }

    record Flow(String name, String description, List<Node> nodes, List<WorkflowGraph.Edge> edges,
                String cron, Boolean enabled) {
        static Flow from(Workflow flow) {
            return new Flow(flow.getName(), flow.getDescription(), flow.getNodes().stream().map(Node::from).toList(),
                    flow.getEdges(), flow.getCron(), flow.getEnabled());
        }

        WorkflowGraph.Input restore(long projectId, int currentVersion) {
            return new WorkflowGraph.Input(projectId, name, description, cron, enabled,
                    nodes.stream().map(Node::restore).toList(), edges, currentVersion);
        }
    }
}
