package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 保留告警发生时的对象名称和实例号，供处理时追溯。 */
@TableName("t_alert")
public class Alert extends BaseEntity {
    private Long projectId;
    private String kind;
    private String objectType;
    private Long objectId;
    private Long runId;
    private String name;
    private String message;
    private LocalDate missedFrom;
    private LocalDate missedTo;
    private Boolean handled;
    private LocalDateTime handledTime;

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public String getObjectType() {
        return objectType;
    }

    public void setObjectType(String objectType) {
        this.objectType = objectType;
    }

    public Long getObjectId() {
        return objectId;
    }

    public void setObjectId(Long objectId) {
        this.objectId = objectId;
    }

    public Long getRunId() {
        return runId;
    }

    public void setRunId(Long runId) {
        this.runId = runId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public LocalDate getMissedFrom() {
        return missedFrom;
    }

    public void setMissedFrom(LocalDate missedFrom) {
        this.missedFrom = missedFrom;
    }

    public LocalDate getMissedTo() {
        return missedTo;
    }

    public void setMissedTo(LocalDate missedTo) {
        this.missedTo = missedTo;
    }

    public Boolean getHandled() {
        return handled;
    }

    public void setHandled(Boolean handled) {
        this.handled = handled;
    }

    public LocalDateTime getHandledTime() {
        return handledTime;
    }

    public void setHandledTime(LocalDateTime handledTime) {
        this.handledTime = handledTime;
    }
}
