package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 运行实例 */
@Getter
@Setter
@TableName("t_task_run")
public class TaskRun extends BaseEntity {
    private Long projectId;
    private Long taskId;
    private String taskName;
    private String status;
    private String triggerType;
    private Integer configVersion;
    private LocalDateTime plannedTime;
    private LocalDate businessDate;
    private Long backfillId;
    private Integer attempt;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime nextRetryTime;
    @JsonIgnore
    private String retryLog;
    @JsonIgnore
    private String qualitySnapshot;
    /** 普通实例的强规则状态按原检测与最近一次复检计算，不改写同步结果。 */
    @TableField(exist = false)
    private String qualityStatus;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Long readCount;
    private Long writeCount;
    private Long errorCount;
    private String message;
    private String log;
    private String lowerBound;
    private String upperBound;
}
