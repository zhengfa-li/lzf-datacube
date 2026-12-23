package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ndicsh.datax.api.dto.WorkflowGraph;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 一次运行的节点状态和连线快照。 */
@TableName("t_workflow_run")
public class WorkflowRun extends BaseEntity {
    private Long projectId;
    @JsonIgnore
    private String graphJson;
    @TableField(exist = false)
    private List<WorkflowGraph.Node> nodes;
    @TableField(exist = false)
    private List<WorkflowGraph.Edge> edges;
    private Long workflowId;
    private Long resumeOfId;
    private String workflowName;
    private String status;
    private String triggerType;
    private Integer configVersion;
    private LocalDateTime plannedTime;
    private LocalDate businessDate;
    private Long backfillId;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private String message;

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public String getGraphJson() {
        return graphJson;
    }

    public void setGraphJson(String graphJson) {
        this.graphJson = graphJson;
    }

    public List<WorkflowGraph.Node> getNodes() {
        return nodes;
    }

    public void setNodes(List<WorkflowGraph.Node> nodes) {
        this.nodes = nodes;
    }

    public List<WorkflowGraph.Edge> getEdges() {
        return edges;
    }

    public void setEdges(List<WorkflowGraph.Edge> edges) {
        this.edges = edges;
    }

    public Long getWorkflowId() {
        return workflowId;
    }

    public void setWorkflowId(Long workflowId) {
        this.workflowId = workflowId;
    }

    public Long getResumeOfId() {
        return resumeOfId;
    }

    public void setResumeOfId(Long resumeOfId) {
        this.resumeOfId = resumeOfId;
    }

    public String getWorkflowName() {
        return workflowName;
    }

    public void setWorkflowName(String workflowName) {
        this.workflowName = workflowName;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getTriggerType() {
        return triggerType;
    }

    public void setTriggerType(String triggerType) {
        this.triggerType = triggerType;
    }

    public Integer getConfigVersion() {
        return configVersion;
    }

    public void setConfigVersion(Integer configVersion) {
        this.configVersion = configVersion;
    }

    public LocalDateTime getPlannedTime() {
        return plannedTime;
    }

    public void setPlannedTime(LocalDateTime plannedTime) {
        this.plannedTime = plannedTime;
    }

    public LocalDate getBusinessDate() {
        return businessDate;
    }

    public void setBusinessDate(LocalDate businessDate) {
        this.businessDate = businessDate;
    }

    public Long getBackfillId() {
        return backfillId;
    }

    public void setBackfillId(Long backfillId) {
        this.backfillId = backfillId;
    }

    public LocalDateTime getStartTime() {
        return startTime;
    }

    public void setStartTime(LocalDateTime startTime) {
        this.startTime = startTime;
    }

    public LocalDateTime getEndTime() {
        return endTime;
    }

    public void setEndTime(LocalDateTime endTime) {
        this.endTime = endTime;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
