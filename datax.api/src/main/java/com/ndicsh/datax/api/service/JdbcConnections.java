package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** 同步数据源的连接参数，与平台管理库的连接池独立。 */
final class JdbcConnections {
    private static final String OPTIONS = "?useUnicode=true&characterEncoding=UTF-8&useSSL=false"
            + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000";

    private JdbcConnections() {
    }

    static String url(Source source) {
        if (source.postgres()) {
            String schema = source.getSchemaName();
            // JDBC currentSchema 对应 PostgreSQL search_path，未加引号的模式名会折叠为小写。
            if (!schema.equals(schema.toLowerCase(Locale.ROOT))) {
                schema = "%22" + schema + "%22";
            }
            return "jdbc:postgresql://" + source.getHost() + ":" + source.getPort() + "/" + source.getDatabaseName()
                    + "?currentSchema=" + schema + "&connectTimeout=5";
        }
        return "jdbc:mysql://" + source.getHost() + ":" + source.getPort() + "/" + source.getDatabaseName() + OPTIONS;
    }

    /** 仅用于管理端 JDBC，DataX 作业仍使用原始连接参数。 */
    static String url(Source source, int timeoutSeconds) {
        long timeout = source.postgres() ? timeoutSeconds : TimeUnit.SECONDS.toMillis(timeoutSeconds);
        return url(source) + "&socketTimeout=" + timeout;
    }

    static Connection open(Source source, SecretStore secrets, int timeoutSeconds, String options) throws SQLException {
        return DriverManager.getConnection(url(source, timeoutSeconds) + options,
                source.getUsername(), secrets.open(source.getSecret()));
    }
}
