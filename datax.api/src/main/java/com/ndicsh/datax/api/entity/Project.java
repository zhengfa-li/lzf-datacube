package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;


/** 项目 */
@Getter
@Setter
@TableName("t_project")
public class Project extends BaseEntity {
    private String name;
    private String description;
}
