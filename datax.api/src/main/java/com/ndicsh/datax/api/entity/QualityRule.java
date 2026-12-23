package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;

/** 同步任务质量规则。 */
@TableName("t_quality_rule")
public class QualityRule extends BaseEntity {
    private Long projectId;
    private Long taskId;
    private String metric;
    private String columnName;
    private String dateColumn;
    private String sourceTable;
    private String sourceColumn;
    private String sourceDateColumn;
    private Boolean windowed;
    private Boolean strongRule;
    private String comparison;
    private String threshold;
    private Boolean enabled;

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

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }
}
