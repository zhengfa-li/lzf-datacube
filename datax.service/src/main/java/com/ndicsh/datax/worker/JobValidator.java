package com.ndicsh.datax.worker;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.HashSet;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只接受标准表同步和只读查询同步配置。禁用自定义插件、脚本及任意 JDBC 参数。 */
final class JobValidator {
    private static final ResourceBundle DRIVERS = ResourceBundle.getBundle("datax-jdbc", Locale.ROOT);
    static final String MYSQL_DRIVER_VERSION = DRIVERS.getString("mysql");
    static final String POSTGRES_DRIVER_VERSION = DRIVERS.getString("postgresql");
    private static final int MAX_PORT = 65_535;
    private static final String MYSQL_NAME = "`[a-zA-Z0-9_]{1,64}`";
    private static final Pattern MYSQL_IDENTIFIER = Pattern.compile(MYSQL_NAME);
    private static final String PG_NAME = "\"[a-zA-Z0-9_]{1,63}\"";
    private static final Pattern PG_IDENTIFIER = Pattern.compile(PG_NAME);
    private static final Pattern MYSQL_SPLIT_KEY = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,63}");
    private static final Pattern PG_SPLIT_KEY = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    private static final String MYSQL_VALID = "`valid` = 1";
    private static final String PG_VALID = "\"(?i:valid)\" (?:= 1|IS TRUE)";
    private static final Pattern MYSQL_FILTER = Pattern.compile(MYSQL_VALID);
    private static final Pattern PG_FILTER = Pattern.compile(PG_VALID);
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private static final String DATETIME = "'(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})'";
    private static final Pattern MYSQL_BOUNDS = numericBounds(MYSQL_NAME, MYSQL_VALID);
    private static final Pattern PG_BOUNDS = numericBounds(PG_NAME, PG_VALID);
    private static final Pattern MYSQL_TIME = timeBounds(MYSQL_NAME, MYSQL_VALID);
    private static final Pattern PG_TIME = timeBounds(PG_NAME, PG_VALID);
    private static final Pattern MYSQL_URL = Pattern.compile(
            "jdbc:mysql://[A-Za-z0-9_.-]{1,253}:(\\d{1,5})/[A-Za-z0-9_]{1,64}");
    private static final Pattern MYSQL_OPTION = Pattern.compile(
            "useUnicode=true|characterEncoding=UTF-8|useSSL=(true|false)|allowPublicKeyRetrieval=true"
                    + "|serverTimezone=Asia(/|%2F)Shanghai|(connectTimeout|socketTimeout)=\\d{1,8}");
    private static final Pattern PG_URL = Pattern.compile(
            "jdbc:postgresql://[A-Za-z0-9_.-]{1,253}:(\\d{1,5})/[A-Za-z0-9_]{1,63}"
                    + "\\?currentSchema=(?:[A-Za-z0-9_]{1,63}|%22[A-Za-z0-9_]{1,63}%22)&connectTimeout=5");
    private static final int MAX_CHANNELS = 32;

    private JobValidator() {
    }

    static String validate(JsonNode root) {
        checkKeys(root, "job");
        JsonNode job = root.path("job");
        checkKeys(job, "setting", "content");
        JsonNode setting = job.path("setting");
        checkKeys(setting, "speed", "errorLimit");
        checkKeys(setting.path("speed"), "channel");
        checkKeys(setting.path("errorLimit"), "record");
        JsonNode channel = setting.at("/speed/channel");
        JsonNode limit = setting.at("/errorLimit/record");
        require(channel.isIntegralNumber() && channel.canConvertToInt()
                && channel.asInt() >= 1 && channel.asInt() <= MAX_CHANNELS);
        require(limit.isIntegralNumber() && limit.canConvertToLong() && limit.asLong() >= 0);
        JsonNode pair = one(job.path("content"));
        checkKeys(pair, "reader", "writer");
        int readers = checkReader(pair.path("reader"), channel.asInt());
        int writers = checkWriter(pair.path("writer"));
        require(readers == -1 || readers == writers);
        return pair.at("/writer/name").stringValue();
    }

    private static int checkReader(JsonNode plugin, int channels) {
        String name = plugin.path("name").stringValue("");
        boolean postgres = "postgresqlreader".equals(name);
        require(postgres || "mysqlreader".equals(name));
        JsonNode params = plugin.path("parameter");
        JsonNode connection = one(params.path("connection"));
        if (connection.has("querySql")) {
            checkCredentials(plugin, postgres);
            checkKeys(params, "username", "password", "driverVersion", "connection");
            checkKeys(connection, "jdbcUrl", "querySql");
            checkUrl(one(connection.path("jdbcUrl")).stringValue(""), postgres);
            JsonNode sql = one(connection.path("querySql"));
            require(sql.isString());
            return SqlSelect.columnCount(sql.stringValue(), postgres);
        }
        checkKeys(params, "username", "password", "column", "driverVersion", "connection", "where", "splitPk");
        if (params.has("splitPk")) {
            JsonNode split = params.path("splitPk");
            require(channels >= 2 && channels <= 8 && split.isString()
                    && (postgres ? PG_SPLIT_KEY : MYSQL_SPLIT_KEY).matcher(split.stringValue()).matches());
        }
        require(!params.has("where") || params.path("where").isString());
        checkWhere(params.path("where").stringValue(""), postgres);
        return checkConnection(plugin, true, postgres);
    }

    private static Pattern numericBounds(String name, String flag) {
        return Pattern.compile("(?:" + flag + " AND )?(" + name + ") > (-?\\d{1,20}) AND \\1 <= (-?\\d{1,20})");
    }

    private static Pattern timeBounds(String name, String flag) {
        return Pattern.compile("(?:" + flag + " AND )?(" + name + ") >= " + DATETIME + " AND \\1 < " + DATETIME);
    }

    private static void checkWhere(String filter, boolean postgres) {
        if (filter.isEmpty() || (postgres ? PG_FILTER : MYSQL_FILTER).matcher(filter).matches()) {
            return;
        }
        Matcher bounds = (postgres ? PG_BOUNDS : MYSQL_BOUNDS).matcher(filter);
        if (bounds.matches()) {
            require(new BigInteger(bounds.group(2)).compareTo(new BigInteger(bounds.group(3))) <= 0);
            return;
        }
        Matcher time = (postgres ? PG_TIME : MYSQL_TIME).matcher(filter);
        require(time.matches());
        try {
            LocalDateTime start = LocalDateTime.parse(time.group(2), TIME_FORMAT);
            LocalDateTime end = LocalDateTime.parse(time.group(3), TIME_FORMAT);
            require(!start.isAfter(end));
        } catch (DateTimeParseException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "时间增量的起止时间无效", ex);
        }
    }

    private static int checkWriter(JsonNode plugin) {
        String name = plugin.path("name").stringValue("");
        boolean postgres = "postgresqlwriter".equals(name);
        require(postgres || "mysqlwriter".equals(name));
        JsonNode params = plugin.path("parameter");
        String mode = params.path("writeMode").stringValue("");
        if (postgres && "upsert".equals(mode)) {
            checkKeys(params, "username", "password", "column", "driverVersion", "connection",
                    "writeMode", "uniqueIndexColumn");
        } else {
            checkKeys(params, "username", "password", "column", "driverVersion", "connection", "writeMode");
            require("insert".equals(mode) || (!postgres && "update".equals(mode)));
        }
        int count = checkConnection(plugin, false, postgres);
        Set<String> mapped = new HashSet<>(count);
        for (JsonNode column : params.path("column")) {
            String field = column.stringValue();
            require(mapped.add(postgres ? field : field.toLowerCase(Locale.ROOT)));
        }
        if ("upsert".equals(mode)) {
            // PostgreSQL 原生 ON CONFLICT 只允许使用已映射的非重复目标列。
            JsonNode keys = params.path("uniqueIndexColumn");
            require(keys.isArray() && !keys.isEmpty() && keys.size() < count);
            keys.forEach(key -> require(mapped.remove(key.stringValue(""))));
        }
        return count;
    }

    private static void checkCredentials(JsonNode plugin, boolean postgres) {
        checkKeys(plugin, "name", "parameter");
        JsonNode params = plugin.path("parameter");
        require(!params.path("username").stringValue("").isBlank());
        require(!params.path("password").stringValue("").isBlank());
        String driver = postgres ? POSTGRES_DRIVER_VERSION : MYSQL_DRIVER_VERSION;
        require(driver.equals(params.path("driverVersion").stringValue("")));
    }

    private static int checkConnection(JsonNode plugin, boolean reader, boolean postgres) {
        checkCredentials(plugin, postgres);
        JsonNode params = plugin.path("parameter");
        Pattern identifier = postgres ? PG_IDENTIFIER : MYSQL_IDENTIFIER;
        JsonNode columns = params.path("column");
        require(columns.isArray() && !columns.isEmpty());
        columns.forEach(item -> require(identifier.matcher(item.stringValue("")).matches()));
        JsonNode connection = one(params.path("connection"));
        checkKeys(connection, "jdbcUrl", "table");
        require(identifier.matcher(one(connection.path("table")).stringValue("")).matches());
        JsonNode url = connection.path("jdbcUrl");
        checkUrl((reader ? one(url) : url).stringValue(""), postgres);
        return columns.size();
    }

    private static void checkUrl(String url, boolean postgres) {
        if (postgres) {
            checkAddress(PG_URL, url);
            return;
        }
        String[] parts = url.split("\\?", 2);
        checkAddress(MYSQL_URL, parts[0]);
        if (parts.length == 2) {
            for (String option : parts[1].split("&", -1)) {
                require(MYSQL_OPTION.matcher(option).matches());
            }
        }
    }

    private static void checkAddress(Pattern pattern, String address) {
        Matcher matcher = pattern.matcher(address);
        require(matcher.matches());
        int port = Integer.parseInt(matcher.group(1));
        require(port > 0 && port <= MAX_PORT);
    }

    private static JsonNode one(JsonNode array) {
        require(array.isArray() && array.size() == 1);
        return array.get(0);
    }

    private static void checkKeys(JsonNode object, String... names) {
        require(object.isObject());
        Set<String> allowed = Set.of(names);
        require(allowed.containsAll(object.propertyNames()));
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查 MySQL 或 PostgreSQL 读写参数");
        }
    }
}
