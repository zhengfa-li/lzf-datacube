package com.ndicsh.datax.api.dto;

import com.ndicsh.datax.api.entity.Source;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** 不同项目、连接或账号可以指向同一张表。PostgreSQL 保留带引号标识符的大小写。 */
public record PhysicalTable(String dbType, String host, int port, String databaseName, String schemaName,
                            String tableName) {
    public PhysicalTable {
        host = normalizeHost(host);
        if ("MYSQL".equals(dbType)) {
            databaseName = databaseName.toLowerCase(Locale.ROOT);
            schemaName = "";
            tableName = tableName.toLowerCase(Locale.ROOT);
        }
    }

    public static PhysicalTable of(Source source, String table) {
        return new PhysicalTable(source.getDbType(), source.getHost(), source.getPort(), source.getDatabaseName(),
                source.getSchemaName(), table);
    }

    /** 血缘要求库、模式和表名精确匹配。仅写入互斥对 MySQL 采用更保守的大小写规则。 */
    public static String endpointKey(Source source) {
        return digest(source.getDbType(), normalizeHost(source.getHost()), source.getPort().toString(),
                source.getDatabaseName(), source.postgres() ? source.getSchemaName() : "");
    }

    public String writeKey() {
        return digest(dbType, host, Integer.toString(port), databaseName, schemaName, tableName);
    }

    private static String normalizeHost(String host) {
        return "localhost".equalsIgnoreCase(host) ? "127.0.0.1" : host.toLowerCase(Locale.ROOT);
    }

    private static String digest(String... fields) {
        try {
            byte[] bytes = String.join("\0", fields).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("无法生成物理表标识", ex);
        }
    }
}
