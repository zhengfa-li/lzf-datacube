package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.SqlIssue;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 同步任务 */
@Getter
@Setter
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
}
