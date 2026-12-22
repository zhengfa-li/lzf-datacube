package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

@Getter
@Setter
@TableName("t_backfill")
public class Backfill extends BaseEntity {
    private Long projectId;
    private Long taskId;
    private Long workflowId;
    @JsonIgnore
    private String taskIds;
    private String name;
    private LocalDate startDate;
    private LocalDate endDate;
    @TableField("day_cursor")
    private LocalDate currentDate;
    private Integer completedDays;
    private String status;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long currentRunId;
    private Long resumeOfId;
    @TableField(exist = false)
    private Long continuedById;
    @TableField(exist = false)
    private boolean qualityBlocked;
    private String message;

    public int getTotalDays() {
        return (int) ChronoUnit.DAYS.between(startDate, endDate) + 1;
    }
}
