package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;

/** 仅保存可编辑的任务或工作流定义。 */
@TableName("t_config_version")
public class ConfigVersion extends BaseEntity {
    private Long projectId;
    private String resourceType;
    private Long resourceId;
    private Integer versionNo;
    private Integer restoredFrom;
    @JsonIgnore
    private String configJson;

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public String getResourceType() {
        return resourceType;
    }

    public void setResourceType(String resourceType) {
        this.resourceType = resourceType;
    }

    public Long getResourceId() {
        return resourceId;
    }

    public void setResourceId(Long resourceId) {
        this.resourceId = resourceId;
    }

    public Integer getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(Integer versionNo) {
        this.versionNo = versionNo;
    }

    public Integer getRestoredFrom() {
        return restoredFrom;
    }

    public void setRestoredFrom(Integer restoredFrom) {
        this.restoredFrom = restoredFrom;
    }

    public String getConfigJson() {
        return configJson;
    }

    public void setConfigJson(String configJson) {
        this.configJson = configJson;
    }
}
