package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 一次运行的节点状态和连线快照。 */
@Getter
@Setter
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
}
