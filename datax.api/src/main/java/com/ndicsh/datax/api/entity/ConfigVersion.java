package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;

/** 仅保存可编辑的任务或工作流定义。 */
@Getter
@Setter
@TableName("t_config_version")
public class ConfigVersion extends BaseEntity {
    private Long projectId;
    private String resourceType;
    private Long resourceId;
    private Integer versionNo;
    private Integer restoredFrom;
    @JsonIgnore
    private String configJson;
}
