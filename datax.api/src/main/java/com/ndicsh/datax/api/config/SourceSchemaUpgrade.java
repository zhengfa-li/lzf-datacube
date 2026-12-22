package com.ndicsh.datax.api.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 兼容只支持 MySQL 的旧数据源表。保留原有记录及其密文。 */
@Component
@DependsOnDatabaseInitialization
public class SourceSchemaUpgrade implements InitializingBean {
    private final JdbcTemplate jdbc;

    public SourceSchemaUpgrade(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void afterPropertiesSet() {
        if (missing("db_type")) {
            jdbc.execute("ALTER TABLE t_source ADD COLUMN db_type VARCHAR(16) "
                    + "NOT NULL DEFAULT 'MYSQL' COMMENT '数据库类型'");
        }
        if (missing("schema_name")) {
            jdbc.execute("ALTER TABLE t_source ADD COLUMN schema_name VARCHAR(63) "
                    + "NOT NULL DEFAULT '' COMMENT 'PostgreSQL 模式'");
        }
    }

    private boolean missing(String column) {
        String sql = "SELECT COUNT(*) FROM information_schema.columns "
                + "WHERE table_schema = DATABASE() AND table_name = 't_source' AND column_name = ?";
        return Integer.valueOf(0).equals(jdbc.queryForObject(sql, Integer.class, column));
    }
}
