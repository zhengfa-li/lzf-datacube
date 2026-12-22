package com.ndicsh.datax.api.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 保留告警发生时的对象名称和实例号，供处理时追溯。 */
@Getter
@Setter
@TableName("t_alert")
public class Alert extends BaseEntity {
    private Long projectId;
    private String kind;
    private String objectType;
    private Long objectId;
    private Long runId;
    private String name;
    private String message;
    private LocalDate missedFrom;
    private LocalDate missedTo;
    private Boolean handled;
    private LocalDateTime handledTime;
}
