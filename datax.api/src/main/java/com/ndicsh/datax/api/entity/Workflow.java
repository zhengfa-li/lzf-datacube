package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;

/** 已保存的工作流定义与下次调度时间。 */
@Getter
@Setter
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
}
