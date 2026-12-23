package com.ndicsh.datax.api.dto;

import java.time.LocalDate;

/** 按启动日汇总，平均耗时只统计成功和失败的实例。 */
public record RunDay(LocalDate date, long total, long succeeded, long failed, long cancelled,
                     long running, double averageSeconds) {
    public static RunDay empty(LocalDate date) {
        return new RunDay(date, 0, 0, 0, 0, 0, 0);
    }
}
