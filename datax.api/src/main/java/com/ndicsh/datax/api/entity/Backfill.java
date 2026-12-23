package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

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

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public Long getTaskId() {
        return taskId;
    }

    public void setTaskId(Long taskId) {
        this.taskId = taskId;
    }

    public Long getWorkflowId() {
        return workflowId;
    }

    public void setWorkflowId(Long workflowId) {
        this.workflowId = workflowId;
    }

    public String getTaskIds() {
        return taskIds;
    }

    public void setTaskIds(String taskIds) {
        this.taskIds = taskIds;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    public LocalDate getEndDate() {
        return endDate;
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
    }

    public LocalDate getCurrentDate() {
        return currentDate;
    }

    public void setCurrentDate(LocalDate currentDate) {
        this.currentDate = currentDate;
    }

    public Integer getCompletedDays() {
        return completedDays;
    }

    public void setCompletedDays(Integer completedDays) {
        this.completedDays = completedDays;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getCurrentRunId() {
        return currentRunId;
    }

    public void setCurrentRunId(Long currentRunId) {
        this.currentRunId = currentRunId;
    }

    public Long getResumeOfId() {
        return resumeOfId;
    }

    public void setResumeOfId(Long resumeOfId) {
        this.resumeOfId = resumeOfId;
    }

    public Long getContinuedById() {
        return continuedById;
    }

    public void setContinuedById(Long continuedById) {
        this.continuedById = continuedById;
    }

    public boolean isQualityBlocked() {
        return qualityBlocked;
    }

    public void setQualityBlocked(boolean qualityBlocked) {
        this.qualityBlocked = qualityBlocked;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
