package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;

/** 数据源 */
@Getter
@Setter
@TableName("t_source")
public class Source extends BaseEntity {
    private Long projectId;
    private String name;
    private String host;
    private Integer port;
    private String databaseName;
    private String dbType;
    private String schemaName;
    private String username;
    @JsonIgnore
    private String secret;
    private String description;

    public boolean postgres() {
        return "POSTGRESQL".equals(dbType);
    }
}
