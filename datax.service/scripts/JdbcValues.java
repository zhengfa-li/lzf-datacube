package com.alibaba.datax.common.element;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

/** 编译进 DataX 核心包，供独立加载的读写插件共享。 */
public final class JdbcValues {
    private JdbcValues() {
    }

    // 标明来自无时区 TIME 列，普通字符串仍按 DataX 原来的规则转换。
    private static final class SqlTime extends StringColumn {
        SqlTime(String value) {
            super(value);
        }
    }

    public static Column readTime(ResultSet rows, int index, String type, boolean mysql) throws SQLException {
        if (!"time".equalsIgnoreCase(type)) {
            return new DateColumn(rows.getTime(index));
        }
        // java.sql.Time 会丢失微秒，也无法表示 MySQL 的负时长和超过一天的时长。
        if (mysql) {
            // mysqlreader 以文本协议流式读取。旧版驱动 getString 会丢失 -00:xx:xx 的负号。
            byte[] text = rows.getBytes(index);
            return new SqlTime(text == null ? null : new String(text, StandardCharsets.US_ASCII));
        }
        return new SqlTime(rows.getString(index));
    }

    public static Column readBoolean(ResultSet rows, int index) throws SQLException {
        boolean value = rows.getBoolean(index);
        return new BoolColumn(rows.wasNull() ? null : value);
    }

    public static boolean bind(PreparedStatement statement, int index, int sqlType, String type, Column column)
            throws SQLException {
        if (sqlType == Types.TIME && "time".equalsIgnoreCase(type) && column instanceof SqlTime) {
            // PostgreSQL 写插件已按目标列类型显式转换参数，MySQL 直接接收时间文本。
            statement.setString(index, column.asString());
            return true;
        }
        if ((sqlType == Types.BIT || sqlType == Types.BOOLEAN) && column.getRawData() == null) {
            statement.setNull(index, sqlType);
            return true;
        }
        return false;
    }
}
