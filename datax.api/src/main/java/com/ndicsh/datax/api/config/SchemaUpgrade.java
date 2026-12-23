package com.ndicsh.datax.api.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** 仅补齐旧库缺失的列和普通索引。表名和定义均为代码常量。 */
@Component
@DependsOnDatabaseInitialization
public class SchemaUpgrade implements InitializingBean {
    private final JdbcTemplate jdbc;

    public SchemaUpgrade(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void afterPropertiesSet() {
        upgrade("t_sync_task",
                "schema_json JSON NULL COMMENT '最近确认的结构'",
                "retry_count INT NOT NULL DEFAULT 0 COMMENT '最多重试次数'",
                "retry_interval_seconds INT NOT NULL DEFAULT 60 COMMENT '重试间隔秒数'",
                "delay_minutes INT NOT NULL DEFAULT 0 COMMENT '时间增量延迟分钟数'",
                "lookback_minutes INT NOT NULL DEFAULT 0 COMMENT '时间增量回看分钟数'");
        upgrade("t_task_run",
                "config_version INT NULL COMMENT '运行时配置版本'",
                "planned_time DATETIME(3) NULL COMMENT '定时调度计划时间'",
                "lower_bound VARCHAR(32) NULL COMMENT '本次增量下界'",
                "business_date DATE NULL COMMENT '业务日期'",
                "backfill_id BIGINT NULL COMMENT '补数据批次'",
                "attempt INT NOT NULL DEFAULT 1 COMMENT '第几次执行'",
                "next_retry_time DATETIME(3) NULL COMMENT '下次重试'",
                "retry_log TEXT NULL COMMENT '重试记录'",
                "quality_snapshot JSON NULL COMMENT '派发时启用的质量规则'",
                "target_key CHAR(64) NULL COMMENT '派发时物理目标表摘要'",
                "quality_deadline DATETIME(3) NULL COMMENT '自动检测待处理截止时间，完成后清空'");
        upgradeRunIndexes();
        upgrade("t_backfill",
                "resume_of_id BIGINT NULL COMMENT '从失败批次继续补数据'");
        upgrade("t_alert",
                "missed_from DATE NULL COMMENT '漏调起始业务日期'",
                "missed_to DATE NULL COMMENT '漏调结束业务日期'");
        upgrade("t_quality_rule",
                "source_table VARCHAR(64) NOT NULL DEFAULT '' COMMENT '对账来源表'",
                "source_column VARCHAR(64) NOT NULL DEFAULT '' COMMENT '对账来源求和字段，留空统计行数'",
                "source_date_column VARCHAR(64) NOT NULL DEFAULT '' COMMENT '对账来源业务日期字段'",
                "date_column VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务日期字段，留空检测全表'",
                "strong_rule TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否阻断工作流下游'",
                "windowed TINYINT(1) NOT NULL DEFAULT 0 COMMENT '按同步窗口对账'");
        upgrade("t_quality_result",
                "source_table VARCHAR(64) NOT NULL DEFAULT '' COMMENT '对账来源表'",
                "source_column VARCHAR(64) NOT NULL DEFAULT '' COMMENT '对账来源求和字段，留空统计行数'",
                "source_date_column VARCHAR(64) NOT NULL DEFAULT '' COMMENT '对账来源业务日期字段'",
                "source_id BIGINT NULL COMMENT '对账来源数据源'",
                "source_value VARCHAR(512) NULL COMMENT '来源聚合值'",
                "recheck_of_run_id BIGINT NULL COMMENT '复检对应的原同步实例'",
                "date_column VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务日期字段，留空检测全表'",
                "strong_rule TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否阻断工作流下游'",
                "windowed TINYINT(1) NOT NULL DEFAULT 0 COMMENT '按同步窗口对账'",
                "source_window_column VARCHAR(64) NULL COMMENT '来源增量字段'",
                "window_column VARCHAR(64) NULL COMMENT '目标增量字段'",
                "lower_bound VARCHAR(32) NULL COMMENT '对账窗口下界'",
                "upper_bound VARCHAR(32) NULL COMMENT '对账窗口上界'",
                "business_date DATE NULL COMMENT '按日检测的业务日期'");
        upgrade("t_workflow_run",
                "config_version INT NULL COMMENT '运行时配置版本'",
                "planned_time DATETIME(3) NULL COMMENT '定时调度计划时间'",
                "resume_of_id BIGINT NULL COMMENT '续跑来源工作流实例'",
                "business_date DATE NULL COMMENT '业务日期'",
                "backfill_id BIGINT NULL COMMENT '补数据批次'");
    }

    private void upgradeRunIndexes() {
        List<String> names = jdbc.queryForList("SELECT DISTINCT index_name FROM information_schema.statistics "
                + "WHERE table_schema = DATABASE() AND table_name = 't_task_run'", String.class);
        if (!names.contains("idx_run_quality_deadline")) {
            jdbc.execute("CREATE INDEX idx_run_quality_deadline ON t_task_run (quality_deadline)");
        }
        if (!names.contains("idx_run_status_retry")) {
            jdbc.execute("CREATE INDEX idx_run_status_retry ON t_task_run (status, next_retry_time)");
        }
    }

    private void upgrade(String table, String... definitions) {
        List<String> names = jdbc.queryForList("SELECT column_name FROM information_schema.columns "
                + "WHERE table_schema = DATABASE() AND table_name = ?", String.class, table);
        for (String definition : definitions) {
            if (!names.contains(definition.substring(0, definition.indexOf(' ')))) {
                jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + definition);
            }
        }
    }
}
