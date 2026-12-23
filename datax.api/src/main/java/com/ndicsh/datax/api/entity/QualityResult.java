package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDate;

/** 质量检测结果与当时的规则及目标表快照。 */
@TableName("t_quality_result")
public class QualityResult extends BaseEntity {
    private Long projectId;
    private Long taskId;
    private String metric;
    private String columnName;
    private String dateColumn;
    private Long sourceId;
    private String sourceTable;
    private String sourceColumn;
    private String sourceDateColumn;
    private Boolean windowed;
    private String sourceWindowColumn;
    private String windowColumn;
    private String lowerBound;
    private String upperBound;
    private String sourceValue;
    private LocalDate businessDate;
    private Boolean strongRule;
    private String comparison;
    private String threshold;
    private Long ruleId;
    private Long runId;
    private Long recheckOfRunId;
    private Long targetId;
    private String targetTable;
    private String actualValue;
    private String status;
    private String message;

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

    public String getMetric() {
        return metric;
    }

    public void setMetric(String metric) {
        this.metric = metric;
    }

    public String getColumnName() {
        return columnName;
    }

    public void setColumnName(String columnName) {
        this.columnName = columnName;
    }

    public String getDateColumn() {
        return dateColumn;
    }

    public void setDateColumn(String dateColumn) {
        this.dateColumn = dateColumn;
    }

    public Long getSourceId() {
        return sourceId;
    }

    public void setSourceId(Long sourceId) {
        this.sourceId = sourceId;
    }

    public String getSourceTable() {
        return sourceTable;
    }

    public void setSourceTable(String sourceTable) {
        this.sourceTable = sourceTable;
    }

    public String getSourceColumn() {
        return sourceColumn;
    }

    public void setSourceColumn(String sourceColumn) {
        this.sourceColumn = sourceColumn;
    }

    public String getSourceDateColumn() {
        return sourceDateColumn;
    }

    public void setSourceDateColumn(String sourceDateColumn) {
        this.sourceDateColumn = sourceDateColumn;
    }

    public Boolean getWindowed() {
        return windowed;
    }

    public void setWindowed(Boolean windowed) {
        this.windowed = windowed;
    }

    public String getSourceWindowColumn() {
        return sourceWindowColumn;
    }

    public void setSourceWindowColumn(String sourceWindowColumn) {
        this.sourceWindowColumn = sourceWindowColumn;
    }

    public String getWindowColumn() {
        return windowColumn;
    }

    public void setWindowColumn(String windowColumn) {
        this.windowColumn = windowColumn;
    }

    public String getLowerBound() {
        return lowerBound;
    }

    public void setLowerBound(String lowerBound) {
        this.lowerBound = lowerBound;
    }

    public String getUpperBound() {
        return upperBound;
    }

    public void setUpperBound(String upperBound) {
        this.upperBound = upperBound;
    }

    public String getSourceValue() {
        return sourceValue;
    }

    public void setSourceValue(String sourceValue) {
        this.sourceValue = sourceValue;
    }

    public LocalDate getBusinessDate() {
        return businessDate;
    }

    public void setBusinessDate(LocalDate businessDate) {
        this.businessDate = businessDate;
    }

    public Boolean getStrongRule() {
        return strongRule;
    }

    public void setStrongRule(Boolean strongRule) {
        this.strongRule = strongRule;
    }

    public String getComparison() {
        return comparison;
    }

    public void setComparison(String comparison) {
        this.comparison = comparison;
    }

    public String getThreshold() {
        return threshold;
    }

    public void setThreshold(String threshold) {
        this.threshold = threshold;
    }

    public Long getRuleId() {
        return ruleId;
    }

    public void setRuleId(Long ruleId) {
        this.ruleId = ruleId;
    }

    public Long getRunId() {
        return runId;
    }

    public void setRunId(Long runId) {
        this.runId = runId;
    }

    public Long getRecheckOfRunId() {
        return recheckOfRunId;
    }

    public void setRecheckOfRunId(Long recheckOfRunId) {
        this.recheckOfRunId = recheckOfRunId;
    }

    public Long getTargetId() {
        return targetId;
    }

    public void setTargetId(Long targetId) {
        this.targetId = targetId;
    }

    public String getTargetTable() {
        return targetTable;
    }

    public void setTargetTable(String targetTable) {
        this.targetTable = targetTable;
    }

    public String getActualValue() {
        return actualValue;
    }

    public void setActualValue(String actualValue) {
        this.actualValue = actualValue;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
