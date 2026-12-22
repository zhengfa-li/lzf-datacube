package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ndicsh.datax.api.entity.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 使用只读连接查询元数据、样本和位点。自定义查询先经 SqlSelect 校验和改写。 */
@Service
@RequiredArgsConstructor
public class MetadataService {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z0-9_]{1,64}");
    private static final Pattern MYSQL_SPLIT_KEY = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,63}");
    private static final Pattern PG_SPLIT_KEY = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    private static final Set<String> INTERNAL = Set.of("t_project", "t_source", "t_layer", "t_asset", "t_sync_task", "t_task_run",
            "t_workflow", "t_workflow_run", "t_backfill", "t_alert", "t_quality_rule", "t_quality_result", "t_config_version");
    private static final String OPTIONS = "?useUnicode=true&characterEncoding=UTF-8&useSSL=false"
            + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000";
    private static final int MAX_PREVIEW_LENGTH = 512;
    private static final int PREVIEW_ROWS = 100;
    private static final int QUERY_TIMEOUT_SECONDS = 10;
    private static final int MAX_RESULT_COLUMNS = 1024;
    private static final String POSTGRES_COLUMNS = """
            SELECT a.attname, pg_catalog.format_type(a.atttypid, a.atttypmod),
                   NOT a.attnotnull, i.indisprimary, d.description,
                   a.atthasdef OR a.attidentity <> '' OR a.attgenerated <> ''
              FROM pg_catalog.pg_attribute a
              JOIN pg_catalog.pg_class c ON a.attrelid = c.oid
              JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
              LEFT JOIN pg_catalog.pg_index i ON i.indrelid = c.oid AND i.indisprimary AND a.attnum = ANY(i.indkey)
              LEFT JOIN pg_catalog.pg_description d ON d.objoid = c.oid AND d.objsubid = a.attnum
                   AND d.classoid = 'pg_class'::regclass
             WHERE n.nspname = ? AND c.relname = ? AND a.attnum > 0 AND NOT a.attisdropped
                   AND c.relkind IN ('r','p') AND pg_catalog.has_table_privilege(c.oid, 'SELECT')
             ORDER BY a.attnum
            """;
    private final SecretStore secrets;

    public record Column(String name, String type, boolean nullable, boolean primaryKey, String comment,
                         boolean hasDefault, @JsonIgnore boolean nullableKnown) {
        public Column(String name, String type, boolean nullable, boolean primaryKey, String comment,
                      boolean hasDefault) {
            this(name, type, nullable, primaryKey, comment, hasDefault, true);
        }

        public Column(String name, String type, boolean nullable, boolean primaryKey, String comment) {
            this(name, type, nullable, primaryKey, comment, false);
        }
    }

    @FunctionalInterface
    private interface Query<T> {
        T execute(Connection connection) throws SQLException;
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

    static boolean isIdentifier(String name) {
        return name != null && IDENTIFIER.matcher(name).matches();
    }

    static String quote(String name) {
        require(isIdentifier(name), "表名与字段名仅支持英文、数字、下划线");
        return "`" + name + "`";
    }

    static String quote(Source source, String name) {
        String checked = quote(name);
        if (!source.postgres()) {
            return checked;
        }
        require(name.length() <= 63, "PostgreSQL 标识符最长 63 字节");
        return "\"" + name + "\"";
    }

    private static String schema(Source source) {
        return source.postgres() ? source.getSchemaName() : source.getDatabaseName();
    }

    static boolean visible(Source source, String table) {
        if (source.postgres()) {
            return table.length() <= 63;
        }
        return !"datax".equalsIgnoreCase(source.getDatabaseName()) || !INTERNAL.contains(table.toLowerCase(Locale.ROOT));
    }

    private <T> T query(Source source, Query<T> query) {
        String address = url(source) + (source.postgres() ? "&socketTimeout=15" : "&socketTimeout=15000");
        try (Connection connection = DriverManager.getConnection(address,
                source.getUsername(), secrets.open(source.getSecret()))) {
            connection.setReadOnly(true);
            return query.execute(connection);
        } catch (SQLException ex) {
            throw new BusinessException("访问 " + source.getDbType() + " 失败，请检查地址、账号权限和表结构（SQLState "
                    + ex.getSQLState() + "）", ex);
        }
    }

    public String test(Source source) {
        return query(source, connection -> {
            require(connection.isValid(5), "连接测试失败");
            if (source.postgres()) {
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery("SELECT current_schema")) {
                    require(rs.next() && schema(source).equals(rs.getString(1)), "模式不存在或没有使用权限");
                }
            }
            return "连接成功，" + connection.getMetaData().getDatabaseProductName() + " "
                    + connection.getMetaData().getDatabaseProductVersion();
        });
    }

    public List<String> tables(Source source) {
        String sql = "SELECT table_name FROM information_schema.tables WHERE table_schema = ? "
                + "AND table_type = 'BASE TABLE' ORDER BY table_name";
        return query(source, connection -> {
            List<String> tables = new ArrayList<>();
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                stmt.setString(1, schema(source));
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        String table = rs.getString(1);
                        if (visible(source, table) && isIdentifier(table)) {
                            tables.add(table);
                        }
                    }
                }
            }
            return tables;
        });
    }

    public List<Column> columns(Source source, String table) {
        quote(table);
        require(visible(source, table), "管理表不允许作为同步对象");
        String sql = source.postgres() ? POSTGRES_COLUMNS
                : "SELECT column_name, column_type, is_nullable, column_key, column_comment, "
                + "(column_default IS NOT NULL OR extra LIKE '%auto_increment%' OR generation_expression <> '') "
                + "FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position";
        return query(source, connection -> {
            List<Column> result = new ArrayList<>();
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                stmt.setString(1, schema(source));
                stmt.setString(2, table);
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        boolean nullable = source.postgres() ? rs.getBoolean(3) : "YES".equals(rs.getString(3));
                        boolean primary = source.postgres() ? rs.getBoolean(4) : "PRI".equals(rs.getString(4));
                        result.add(new Column(rs.getString(1), rs.getString(2), nullable, primary,
                                Objects.toString(rs.getString(5), ""), rs.getBoolean(6)));
                    }
                }
            }
            require(!result.isEmpty(), "数据表不存在或没有访问权限");
            return result;
        });
    }

    public record SqlPreview(List<Column> columns, List<List<String>> rows, boolean truncated, long elapsedMs) {
    }

    @FunctionalInterface
    private interface ReadOnlyStatement<T> {
        T apply(PreparedStatement statement) throws SQLException;
    }

    /** 预编译取得字段顺序和别名。预检不执行查询。 */
    List<Column> resultColumns(Source source, String preparedSql) {
        return readOnlySql(source, preparedSql, stmt -> describe(stmt.getMetaData(), true));
    }

    /** DataX 校验并直接拼接无引号的 splitPk。预编译确认其能解析为该列，避免保留字和大小写歧义。 */
    void checkSplitKey(Source source, String table, String name) {
        require((source.postgres() ? PG_SPLIT_KEY : MYSQL_SPLIT_KEY).matcher(name).matches(),
                "分片键必须是可直接引用的列名，PostgreSQL 仅支持小写列名");
        String sql = "SELECT " + name + " FROM " + quote(source, table) + " WHERE 1=0";
        try {
            readOnlySql(source, sql, stmt -> {
                ResultSetMetaData meta = stmt.getMetaData();
                require(meta != null && name.equals(meta.getColumnName(1))
                                && !Objects.toString(meta.getTableName(1), "").isBlank(),
                        "分片键未解析为来源表字段");
                return null;
            });
        } catch (BusinessException ex) {
            throw new BusinessException("分片键无法直接引用，请检查主键或关闭分片。" + ex.getMessage(), ex);
        }
    }

    /** 调用方须通过 SqlMappingService.prepare 校验 SQL、物理表和有效标记。 */
    SqlPreview sqlPreview(Source source, String preparedSql) {
        long started = System.nanoTime();
        return readOnlySql(source, preparedSql, stmt -> {
            stmt.setMaxRows(PREVIEW_ROWS + 1);
            try (ResultSet rows = stmt.executeQuery()) {
                return readPreview(rows, started);
            }
        });
    }

    static SqlPreview readPreview(ResultSet result, long started) throws SQLException {
        List<Column> columns = describe(result.getMetaData(), false);
        List<List<String>> rows = new ArrayList<>(PREVIEW_ROWS);
        while (rows.size() < PREVIEW_ROWS && result.next()) {
            // 按真实列序返回，保留 SQL NULL 和同名列，避免 Map 覆盖重复标签。
            List<String> row = new ArrayList<>(columns.size());
            for (int i = 1; i <= columns.size(); i++) {
                String value = result.getString(i);
                if (value != null && value.length() > MAX_PREVIEW_LENGTH) {
                    value = value.substring(0, MAX_PREVIEW_LENGTH - 1) + "…";
                }
                row.add(value);
            }
            rows.add(row);
        }
        boolean more = rows.size() == PREVIEW_ROWS && result.next();
        return new SqlPreview(columns, rows, more, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    static List<Column> describe(ResultSetMetaData meta, boolean inspection) throws SQLException {
        require(meta != null && meta.getColumnCount() > 0, "未取得查询结果字段");
        require(meta.getColumnCount() <= MAX_RESULT_COLUMNS, "结果字段数量不能超过 " + MAX_RESULT_COLUMNS);
        List<Column> columns = new ArrayList<>(meta.getColumnCount());
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            String name = meta.getColumnLabel(i);
            require(name != null && !name.isBlank() && name.length() <= 256, "请为过长的表达式指定简短别名");
            // 聚合和计算列的驱动精度通常只是推算上限，仅对能识别来源表的结果列检查长度、精度和可空性。
            boolean direct = inspection && !Objects.toString(meta.getTableName(i), "").isBlank();
            String type = direct ? resultType(meta, i) : meta.getColumnTypeName(i);
            int nullable = meta.isNullable(i);
            columns.add(new Column(name, type, nullable != ResultSetMetaData.columnNoNulls, false, "", false,
                    direct && nullable != ResultSetMetaData.columnNullableUnknown));
        }
        return columns;
    }

    private static String resultType(ResultSetMetaData meta, int index) throws SQLException {
        String type = meta.getColumnTypeName(index);
        int length = meta.getPrecision(index);
        int scale = meta.getScale(index);
        return switch (meta.getColumnType(index)) {
            case Types.CHAR, Types.VARCHAR -> length > 0 && length <= 10_485_760
                    && ("char".equalsIgnoreCase(type) || "varchar".equalsIgnoreCase(type))
                    ? type + "(" + length + ")" : type;
            case Types.NUMERIC, Types.DECIMAL -> length > 0 ? type + "(" + length + "," + scale + ")" : type;
            case Types.TIMESTAMP, Types.TIME -> scale >= 0 && scale <= 6 ? type + "(" + scale + ")" : type;
            default -> type;
        };
    }

    private <T> T readOnlySql(Source source, String sql, ReadOnlyStatement<T> action) {
        String options = source.postgres() ? "&socketTimeout=15"
                : "&useServerPrepStmts=true&emulateUnsupportedPstmts=false&socketTimeout=15000";
        try (Connection connection = DriverManager.getConnection(url(source) + options,
                source.getUsername(), secrets.open(source.getSecret()))) {
            // PostgreSQL 驱动在显式事务内才将 setReadOnly 转为服务端只读事务。
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                return action.apply(statement);
            } finally {
                connection.rollback();
            }
        } catch (SQLException ex) {
            if (ex instanceof SQLTimeoutException || "57014".equals(ex.getSQLState())) {
                throw new BusinessException("查询超时，请缩小数据范围后重试", ex);
            }
            String reason = switch (Objects.toString(ex.getSQLState(), "")) {
                case "42702", "23000" -> "查询字段有歧义，请使用表别名限定";
                case "42703", "42S22" -> "查询引用了不存在的字段，请检查字段名和表别名";
                case "42601" -> "SQL 语法错误，请检查查询";
                case "42803" -> "请检查分组字段与聚合表达式";
                default -> switch (ex.getErrorCode()) {
                    case 1052 -> "查询字段有歧义，请使用表别名限定";
                    case 1054 -> "查询引用了不存在的字段，请检查字段名和表别名";
                    case 1064 -> "MySQL 语法错误，请检查查询";
                    case 1055 -> "请检查分组字段与聚合表达式";
                    default -> "查询失败，请检查表权限和 SQL 语法";
                };
            };
            throw new BusinessException(reason + "（" + source.getDbType() + " SQLState " + ex.getSQLState() + "）", ex);
        }
    }

    static Optional<Column> validColumn(List<Column> columns) {
        List<Column> flags = columns.stream().filter(c -> "valid".equalsIgnoreCase(c.name())).toList();
        require(flags.size() <= 1, "存在多个大小写不同的 valid 字段，无法判断有效记录");
        return flags.stream().findFirst();
    }

    static String validFilter(List<Column> columns) {
        return validColumn(columns).isPresent() ? "`valid` = 1" : "";
    }

    static String validFilter(Source source, List<Column> columns) {
        if (!source.postgres()) {
            return validFilter(columns);
        }
        return validColumn(columns).map(flag -> quote(source, flag.name())
                + ("boolean".equalsIgnoreCase(flag.type()) ? " IS TRUE" : " = 1")).orElse("");
    }

    private static String from(Source source, String table, List<Column> columns) {
        String relation = (source.postgres() ? quote(source, schema(source)) + "." : "") + quote(source, table);
        String filter = validFilter(source, columns);
        return " FROM " + relation + (filter.isEmpty() ? "" : " WHERE " + filter);
    }

    public BigInteger maximum(Source source, String table, String field, List<Column> columns, BigInteger lower) {
        String sql = "SELECT MAX(" + quote(source, field) + ")" + from(source, table, columns);
        return query(source, connection -> {
            try (Statement stmt = connection.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                if (!rs.next() || rs.getString(1) == null) {
                    return lower;
                }
                return lower.max(new BigInteger(rs.getString(1)));
            }
        });
    }

    public List<Map<String, String>> preview(Source source, String table) {
        List<Column> columns = columns(source, table);
        StringJoiner projection = new StringJoiner(", ");
        for (Column column : columns) {
            String type = source.postgres() ? "TEXT" : "CHAR";
            projection.add("LEFT(CAST(" + quote(source, column.name()) + " AS " + type + "), " + MAX_PREVIEW_LENGTH + ")");
        }
        String relation = from(source, table, columns);
        String sql = "SELECT " + projection + relation + " LIMIT 20";
        return query(source, connection -> {
            List<Map<String, String>> rows = new ArrayList<>();
            try (Statement stmt = connection.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 0; i < columns.size(); i++) {
                        row.put(columns.get(i).name(), rs.getString(i + 1));
                    }
                    rows.add(row);
                }
            }
            return rows;
        });
    }
}
