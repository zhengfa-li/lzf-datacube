package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;

/** 项目 */
@TableName("t_project")
public class Project extends BaseEntity {
    private String name;
    private String description;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }
}
