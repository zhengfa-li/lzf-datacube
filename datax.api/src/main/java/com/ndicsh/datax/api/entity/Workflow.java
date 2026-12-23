package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ndicsh.datax.api.dto.WorkflowGraph;

import java.time.LocalDateTime;
import java.util.List;

/** 已保存的工作流定义与下次调度时间。 */
@TableName("t_workflow")
public class Workflow extends BaseEntity {
    private Long projectId;
    @TableField(exist = false)
    private Integer configVersion;
    @JsonIgnore
    private String graphJson;
    @TableField(exist = false)
    private List<WorkflowGraph.Node> nodes;
    @TableField(exist = false)
    private List<WorkflowGraph.Edge> edges;
    private String name;
    private String description;
    private String cron;
    private Boolean enabled;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime nextRunTime;

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public Integer getConfigVersion() {
        return configVersion;
    }

    public void setConfigVersion(Integer configVersion) {
        this.configVersion = configVersion;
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

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getCron() {
        return cron;
    }

    public void setCron(String cron) {
        this.cron = cron;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public LocalDateTime getNextRunTime() {
        return nextRunTime;
    }

    public void setNextRunTime(LocalDateTime nextRunTime) {
        this.nextRunTime = nextRunTime;
    }
}
