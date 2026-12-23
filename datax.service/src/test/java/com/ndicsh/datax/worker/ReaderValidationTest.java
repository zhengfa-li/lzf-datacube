package com.ndicsh.datax.worker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReaderValidationTest {
    private ObjectNode job;
    private ObjectNode reader;
    private ObjectNode connection;

    @BeforeEach
    void setUp() throws Exception {
        job = TestJobs.mysqlJob();
        reader = (ObjectNode) job.at("/job/content/0/reader/parameter");
        connection = (ObjectNode) reader.at("/connection/0");
    }

    private void postgresReader() {
        ((ObjectNode) job.at("/job/content/0/reader")).put("name", "postgresqlreader");
        reader.put("driverVersion", JobValidator.POSTGRES_DRIVER_VERSION);
        reader.putArray("column").add("\"Id\"");
        connection.putArray("table").add("\"Orders\"");
        connection.putArray("jdbcUrl").add("jdbc:postgresql://127.0.0.1:5432/test?currentSchema=public&connectTimeout=5");
    }

    private void query(String sql) {
        reader.remove("column");
        connection.remove("table");
        connection.putArray("querySql").add(sql);
    }

    @Test
    void forcesReadOnlyPostgresSessionWithoutChangingRequestOrWriter() {
        assertThat(DataxEngine.executionJob(job)).isEqualTo(job);
        postgresReader();
        query("SELECT id FROM orders");
        JobValidator.validate(job);
        var runtime = DataxEngine.executionJob(job);
        String url = "/job/content/0/reader/parameter/connection/0/jdbcUrl/0";
        assertThat(job.at(url).stringValue()).endsWith("&connectTimeout=5");
        assertThat(runtime.at(url).stringValue()).isEqualTo(job.at(url).stringValue() + "&readOnly=true&readOnlyMode=always");
        assertThat(runtime.at("/job/content/0/writer")).isEqualTo(job.at("/job/content/0/writer"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"valid\" = 1", "\"Valid\" IS TRUE", "\"Id\" > -2 AND \"Id\" <= 1",
            "\"VALID\" IS TRUE AND \"Id\" > 1 AND \"Id\" <= 2",
            "\"Created\" >= '2026-10-01 00:00:00' AND \"Created\" < '2026-10-02 00:00:00'",
            "\"Valid\" IS TRUE AND \"dt\" >= '2026-01-01 00:00:00' AND \"dt\" < '2026-01-02 00:00:00'"})
    void supportsPostgresReaderWindows(String filter) {
        postgresReader();
        reader.put("where", filter);
        assertThat(JobValidator.validate(job)).isEqualTo("mysqlwriter");
    }

    @Test
    void supportsMySqlTimeWindowWithAndWithoutFlag() {
        String window = "`added_time` >= '2026-12-01 00:00:00' AND `added_time` < '2026-12-02 00:00:00'";
        reader.put("where", window);
        JobValidator.validate(job);
        reader.put("where", "`valid` = 1 AND " + window);
        JobValidator.validate(job);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "`valid` = 1", "\"valid\" = 0", "\"Valid\" IS TRUE OR 1=1", "\"Id\" > 7 AND \"Id\" <= 2",
            "\"id\" > 1 AND \"Id\" <= 2",
            "\"ts\" >= '2025-02-29 00:00:00' AND \"ts\" < '2026-01-01 00:00:00'",
            "\"ts\" >= '2026-02-01 00:00:00' AND \"ts\" < '2026-01-01 00:00:00'",
            "\"ts\" >= '2026-01-01 00:00:00' AND \"ts\" <= '2026-02-01 00:00:00'",
            "\"ts\" >= '2026-01-01 00:00:00' AND \"end\" < '2026-02-01 00:00:00'"
    })
    void rejectsMalformedOrReversedPostgresWindows(String filter) {
        postgresReader();
        reader.put("where", filter);
        assertInvalid();
    }

    @Test
    void checksReaderDriverAndConnectionShape() {
        postgresReader();
        reader.put("driverVersion", JobValidator.MYSQL_DRIVER_VERSION);
        assertInvalid();
        postgresReader();
        connection.put("jdbcUrl", "jdbc:postgresql://localhost:5432/test?currentSchema=public&connectTimeout=5");
        assertInvalid();
        connection.putArray("jdbcUrl").add("jdbc:mysql://localhost:3306/demo");
        assertInvalid();
    }

    @Test
    void acceptsValidatedPostgresSqlAndQuotedAliases() {
        postgresReader();
        query("SELECT o.\"Id\" FROM (SELECT * FROM \"Orders\" WHERE \"Valid\" IS TRUE) AS o "
                + "LEFT JOIN (SELECT * FROM \"users\" WHERE \"valid\" = 1) AS u ON u.id = o.user_id");
        JobValidator.validate(job);
        query("SELECT DATE_TRUNC('day', \"CreatedAt\") AS \"日期\" FROM \"Orders\"");
        JobValidator.validate(job);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT pg_sleep(1) FROM t", "SELECT nextval('seq') FROM t",
            "SELECT t.id FROM t WHERE set_config('a','b', false) IS NULL",
            "SELECT id FROM t ORDER BY pg_advisory_lock(1)", "SELECT * FROM t FOR SHARE",
            "SELECT id INTO another_table FROM t", "SELECT id FROM other.t", "SELECT `id` FROM t",
            "SELECT id FROM t; SELECT * FROM s", "SELECT id FROM t /* test */",
            "SELECT id FROM (SELECT * FROM \"Orders\" WHERE \"Valid\" IS FALSE) AS o"
    })
    void rejectsUnapprovedPostgresSql(String sql) {
        postgresReader();
        query(sql);
        assertInvalid();
    }

    private void assertInvalid() {
        assertThatThrownBy(() -> JobValidator.validate(job)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400").hasMessageNotContaining("test-secret");
    }
}
