package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

/** 质量检测结果与当时的规则及目标表快照。 */
@Getter
@Setter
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
}
