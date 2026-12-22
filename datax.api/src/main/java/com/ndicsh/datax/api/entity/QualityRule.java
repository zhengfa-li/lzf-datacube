package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 同步任务质量规则。 */
@Getter
@Setter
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
}
