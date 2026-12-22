package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;


/** 分层表资产 */
@Getter
@Setter
@TableName("t_asset")
public class Asset extends BaseEntity {
    private Long projectId;
    private String name;
    private Long sourceId;
    private Long layerId;
    private String tableName;
    private String description;
}
