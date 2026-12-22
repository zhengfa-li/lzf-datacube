package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;


/** 数据分层 */
@Getter
@Setter
@TableName("t_layer")
public class Layer extends BaseEntity {
    private Long projectId;
    private String name;
    private String code;
    private Integer sortOrder;
    private String description;
}
