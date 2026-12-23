package com.ndicsh.datax.worker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobValidatorTest {
    private ObjectNode root;
    private ObjectNode reader;
    private ObjectNode writer;

    @BeforeEach
    void setUp() throws Exception {
        root = TestJobs.mysqlJob();
        reader = (ObjectNode) root.at("/job/content/0/reader/parameter");
        writer = (ObjectNode) root.at("/job/content/0/writer/parameter");
    }

    @Test
    void acceptsFullLoadWithoutExposingPasswordInRequestLogs() {
        JobValidator.validate(root);
        assertThat(new RunRequest(1L, root, 120).toString()).doesNotContain("test-secret");
    }

    @Test
    void allowsPlainReaderSplitKeyOnMultipleChannelsWhileKeepingFilters() {
        reader.put("splitPk", "id");
        reader.put("where", "`valid` = 1 AND `id` > -1 AND `id` <= 20");
        JobValidator.validate(root);
        ((ObjectNode) root.at("/job/setting/speed")).put("channel", 1);
        assertInvalid();
        ((ObjectNode) root.at("/job/setting/speed")).put("channel", 9);
        assertInvalid();
    }

    @Test
    void forbidsQueryAndWriterSplits() {
        writer.put("splitPk", "id");
        assertInvalid();
        writer.remove("splitPk");
        useQuery("SELECT id FROM src");
        reader.put("splitPk", "id");
        assertInvalid();
    }

    @Test
    void acceptsOnlyLowercasePlainPostgresSplitNames() {
        ((ObjectNode) root.at("/job/content/0/reader")).put("name", "postgresqlreader");
        reader.put("driverVersion", JobValidator.POSTGRES_DRIVER_VERSION);
        reader.putArray("column").add("\"id\"");
        ObjectNode connection = (ObjectNode) reader.at("/connection/0");
        connection.putArray("jdbcUrl").add("jdbc:postgresql://localhost:5432/db?currentSchema=public&connectTimeout=5");
        connection.putArray("table").add("\"src\"");
        reader.put("splitPk", "id");
        reader.put("where", "\"valid\" IS TRUE");
        JobValidator.validate(root);
        reader.put("splitPk", "Id");
        assertInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1", "src.id", "`id`", "id,code", "id + 1", "id;select", "id()"})
    void rejectsExpressionsAndInvalidSplitKeys(String key) {
        reader.put("splitPk", key);
        assertInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "`valid` = 1", "`id` > -4 AND `id` <= 0", "`valid` = 1 AND `id` > 4 AND `id` <= 4",
            "`id` > 0 AND `id` <= 18446744073709551615"
    })
    void acceptsOnlySupportedWindows(String where) {
        reader.put("where", where);
        JobValidator.validate(root);
    }

    @Test
    void rejectsOtherPlugins() {
        ((ObjectNode) root.at("/job/content/0/reader")).put("name", "streamreader");
        assertInvalid();
    }

    @Test
    void rejectsMissingOrNonStringFieldsWithABadRequest() {
        reader.put("password", 123);
        assertInvalid();
        reader.put("password", "test-secret");
        writer.remove("writeMode");
        assertInvalid();
        writer.put("writeMode", "update");
        writer.putArray("column").addObject();
        assertInvalid();
    }

    @Test
    void rejectsAdditionalHandlersAndUserSql() {
        writer.putArray("preSql").add("select 1");
        assertInvalid();
        writer.remove("preSql");
        ((ObjectNode) root.at("/job/content/0")).putArray("transformer");
        assertInvalid();
    }

    @Test
    void rejectsUnknownJdbcProperties() {
        ((ObjectNode) writer.at("/connection/0")).put("jdbcUrl", "jdbc:mysql://localhost:3306/db?unknown=1");
        assertInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:mysql://localhost:0/db", "jdbc:mysql://localhost:65536/db",
            "jdbc:mysql://localhost:3306/db?useSSL=true&", "jdbc:mysql://localhost:3306/db?&"})
    void rejectsInvalidPortsAndEmptyOptions(String url) {
        ((ObjectNode) writer.at("/connection/0")).put("jdbcUrl", url);
        assertInvalid();
    }

    @Test
    void rejectsCaseOnlyDuplicatesForMysqlButKeepsQuotedPostgresFieldsDistinct() {
        reader.withArray("column").add("`other`");
        writer.withArray("column").add("`DEST_ID`");
        assertInvalid();
        usePostgres();
        writer.withArray("column").add("\"DEST_ID\"");
        JobValidator.validate(root);
    }

    @Test
    void rejectsMismatchedMapping() {
        writer.withArray("column").add("`extra`");
        assertInvalid();
    }

    @Test
    void acceptsPostgresInsertAndCompositePrimaryKeyUpsert() {
        usePostgres();
        assertThat(JobValidator.validate(root)).isEqualTo("postgresqlwriter");
        reader.withArray("column").add("`tenant`").add("`label`");
        writer.withArray("column").add("\"tenant\"").add("\"label\"");
        writer.put("writeMode", "upsert");
        writer.putArray("uniqueIndexColumn").add("\"dest_id\"").add("\"tenant\"");
        assertThat(JobValidator.validate(root)).isEqualTo("postgresqlwriter");
    }

    @Test
    void rejectsMissingUnknownOrDuplicateConflictColumns() {
        usePostgres();
        writer.put("writeMode", "upsert");
        assertInvalid();
        writer.putArray("uniqueIndexColumn").add("\"dest_id\"");
        assertInvalid();
        reader.withArray("column").add("`label`").add("`tenant`");
        writer.withArray("column").add("\"label\"").add("\"tenant\"");
        writer.putArray("uniqueIndexColumn").add("\"not_mapped\"");
        assertInvalid();
        writer.putArray("uniqueIndexColumn").add("\"dest_id\"").add("\"dest_id\"");
        assertInvalid();
    }

    @Test
    void rejectsCrossDialectModesAndUnapprovedOptions() {
        writer.put("writeMode", "upsert");
        assertInvalid();
        usePostgres();
        writer.put("writeMode", "update");
        assertInvalid();
        writer.put("writeMode", "insert");
        writer.putArray("uniqueIndexColumn").add("\"dest_id\"");
        assertInvalid();
        writer.remove("uniqueIndexColumn");
        writer.putArray("postSql").add("select 1");
        assertInvalid();
    }

    @Test
    void rejectsUnquotedPostgresFieldsOrWrongDriver() {
        usePostgres();
        writer.putArray("column").add("`dest_id`");
        assertInvalid();
        usePostgres();
        writer.put("driverVersion", JobValidator.MYSQL_DRIVER_VERSION);
        assertInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:mysql://localhost:3306/db",
            "jdbc:postgresql://localhost:65536/test?currentSchema=public&connectTimeout=5",
            "jdbc:postgresql://localhost:5432/test?currentSchema=public,other&connectTimeout=5",
            "jdbc:postgresql://localhost:5432/test?currentSchema=public&connectTimeout=5&other=1"})
    void rejectsUnapprovedPostgresUrls(String url) {
        usePostgres();
        ((ObjectNode) writer.at("/connection/0")).put("jdbcUrl", url);
        assertInvalid();
    }

    private void usePostgres() {
        ((ObjectNode) root.at("/job/content/0/writer")).put("name", "postgresqlwriter");
        writer.put("writeMode", "insert");
        writer.put("driverVersion", JobValidator.POSTGRES_DRIVER_VERSION);
        writer.putArray("column").add("\"dest_id\"");
        ObjectNode connection = (ObjectNode) writer.at("/connection/0");
        connection.put("jdbcUrl", "jdbc:postgresql://127.0.0.1:5432/test?currentSchema=public&connectTimeout=5");
        connection.putArray("table").add("\"dest\"");
    }

    @Test
    void rejectsUnboundedWhereAndMixedColumns() {
        reader.put("where", "`id` > 1");
        assertInvalid();
        reader.put("where", "`id` > 1 AND `other` <= 8");
        assertInvalid();
        reader.put("where", "`id` > 1 AND `id` <= 100000000000000000000");
        assertInvalid();
    }

    @Test
    void acceptsChineseAliasReferencesOnFilteredTables() {
        useQuery("SELECT CAST(`订单`.id AS SIGNED) AS `编号` FROM (SELECT * FROM `src` WHERE `valid` = 1) AS `订单`");
        JobValidator.validate(root);
        useQuery("SELECT `订单`.* FROM `src` AS `订单`");
        JobValidator.validate(root);
    }

    @Test
    void acceptsOnlyFilteredDerivedTablesForQueryReader() {
        useQuery("SELECT a.id FROM (SELECT * FROM `src` WHERE `valid` = 1) AS a "
                + "LEFT JOIN (SELECT * FROM `items` WHERE `valid` = 1) AS b ON b.id = a.id GROUP BY a.id");
        JobValidator.validate(root);
        usePostgres();
        JobValidator.validate(root);
        useQuery("SELECT * FROM `src`");
        JobValidator.validate(root);
    }

    @Test
    void rejectsMixedReaderModesAndRepeatedQueries() {
        useQuery("SELECT id FROM src");
        reader.put("where", "`valid` = 1");
        assertInvalid();
        reader.remove("where");
        reader.putArray("column").add("`id`");
        assertInvalid();
        reader.remove("column");
        ObjectNode connection = (ObjectNode) reader.at("/connection/0");
        connection.putArray("table").add("`src`");
        assertInvalid();
        connection.remove("table");
        connection.withArray("querySql").add("SELECT id FROM src");
        assertInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, extra FROM src", "UPDATE src SET valid=0", "SELECT id FROM other.src",
            "SELECT other.src.id FROM src", "SELECT other.src.* FROM src", "SELECT id FROM `订单`",
            "SELECT id FROM src; SELECT id FROM src", "SELECT id FROM src FOR UPDATE",
            "SELECT id FROM src INTO OUTFILE 'x'", "SELECT id FROM src WHERE x=load_file('x')",
            "SELECT id FROM src ORDER BY sleep(0)", "SELECT @v FROM src",
            "SELECT id FROM (SELECT * FROM `src` WHERE `valid` = 0) AS src",
            "SELECT id FROM (SELECT * FROM `src` WHERE `valid` = 1 OR id=2) AS src"
    })
    void rejectsUnapprovedQueryReaderSql(String sql) {
        useQuery(sql);
        assertInvalid();
    }

    private void useQuery(String sql) {
        reader.remove("column");
        ObjectNode connection = (ObjectNode) reader.at("/connection/0");
        connection.remove("table");
        connection.putArray("querySql").add(sql);
    }

    private void assertInvalid() {
        assertThatThrownBy(() -> JobValidator.validate(root))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageNotContaining("test-secret");
    }
}
