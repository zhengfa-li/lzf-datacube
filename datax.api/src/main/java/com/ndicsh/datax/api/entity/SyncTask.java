package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.SqlIssue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 同步任务 */
@TableName("t_sync_task")
public class SyncTask extends BaseEntity {
    private Long projectId;
    @TableField(exist = false)
    private Integer configVersion;
    private String name;
    private Long sourceId;
    private String sourceTable;
    private Long targetId;
    private String targetTable;
    @JsonIgnore
    private String mappingJson;
    @JsonIgnore
    private String schemaJson;
    private Integer retryCount;
    private Integer retryIntervalSeconds;
    private Integer delayMinutes = 0;
    private Integer lookbackMinutes = 0;
    @JsonIgnore
    @TableField(exist = false)
    private LocalDate businessDate;
    @JsonIgnore
    @TableField(exist = false)
    private Boolean backfill;
    @JsonIgnore
    @TableField(exist = false)
    private String windowUpper;
    @JsonIgnore
    @TableField(exist = false)
    private String windowLower;
    private String syncMode;
    private String watermarkColumn;
    private String watermark;
    private String writeMode;
    private Integer channel;
    @TableField(exist = false)
    private String splitPk = "";
    private Integer timeoutSeconds;
    private String cron;
    private Boolean enabled;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime nextRunTime;
    private String description;
    @TableField(exist = false)
    private List<Mapping> mappings;
    @TableField(exist = false)
    private String mappingMode;
    @TableField(exist = false)
    private String querySql;
    @TableField(exist = false)
    private List<String> sourceTables;
    @TableField(exist = false)
    private List<String> warnings;
    @TableField(exist = false)
    private List<SqlIssue> issues;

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

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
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

    public String getMappingJson() {
        return mappingJson;
    }

    public void setMappingJson(String mappingJson) {
        this.mappingJson = mappingJson;
    }

    public String getSchemaJson() {
        return schemaJson;
    }

    public void setSchemaJson(String schemaJson) {
        this.schemaJson = schemaJson;
    }

    public Integer getRetryCount() {
        return retryCount;
    }

    public void setRetryCount(Integer retryCount) {
        this.retryCount = retryCount;
    }

    public Integer getRetryIntervalSeconds() {
        return retryIntervalSeconds;
    }

    public void setRetryIntervalSeconds(Integer retryIntervalSeconds) {
        this.retryIntervalSeconds = retryIntervalSeconds;
    }

    public Integer getDelayMinutes() {
        return delayMinutes;
    }

    public void setDelayMinutes(Integer delayMinutes) {
        this.delayMinutes = delayMinutes;
    }

    public Integer getLookbackMinutes() {
        return lookbackMinutes;
    }

    public void setLookbackMinutes(Integer lookbackMinutes) {
        this.lookbackMinutes = lookbackMinutes;
    }

    public LocalDate getBusinessDate() {
        return businessDate;
    }

    public void setBusinessDate(LocalDate businessDate) {
        this.businessDate = businessDate;
    }

    public Boolean getBackfill() {
        return backfill;
    }

    public void setBackfill(Boolean backfill) {
        this.backfill = backfill;
    }

    public String getWindowUpper() {
        return windowUpper;
    }

    public void setWindowUpper(String windowUpper) {
        this.windowUpper = windowUpper;
    }

    public String getWindowLower() {
        return windowLower;
    }

    public void setWindowLower(String windowLower) {
        this.windowLower = windowLower;
    }

    public String getSyncMode() {
        return syncMode;
    }

    public void setSyncMode(String syncMode) {
        this.syncMode = syncMode;
    }

    public String getWatermarkColumn() {
        return watermarkColumn;
    }

    public void setWatermarkColumn(String watermarkColumn) {
        this.watermarkColumn = watermarkColumn;
    }

    public String getWatermark() {
        return watermark;
    }

    public void setWatermark(String watermark) {
        this.watermark = watermark;
    }

    public String getWriteMode() {
        return writeMode;
    }

    public void setWriteMode(String writeMode) {
        this.writeMode = writeMode;
    }

    public Integer getChannel() {
        return channel;
    }

    public void setChannel(Integer channel) {
        this.channel = channel;
    }

    public String getSplitPk() {
        return splitPk;
    }

    public void setSplitPk(String splitPk) {
        this.splitPk = splitPk;
    }

    public Integer getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(Integer timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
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

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public List<Mapping> getMappings() {
        return mappings;
    }

    public void setMappings(List<Mapping> mappings) {
        this.mappings = mappings;
    }

    public String getMappingMode() {
        return mappingMode;
    }

    public void setMappingMode(String mappingMode) {
        this.mappingMode = mappingMode;
    }

    public String getQuerySql() {
        return querySql;
    }

    public void setQuerySql(String querySql) {
        this.querySql = querySql;
    }

    public List<String> getSourceTables() {
        return sourceTables;
    }

    public void setSourceTables(List<String> sourceTables) {
        this.sourceTables = sourceTables;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings;
    }

    public List<SqlIssue> getIssues() {
        return issues;
    }

    public void setIssues(List<SqlIssue> issues) {
        this.issues = issues;
    }
}
