package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.TaskRun;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = JacksonAutoConfiguration.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JsonCompatibilityTest {
    @Autowired
    private JsonMapper json;

    @Test
    void readsHistoricalGraphAndRoundTripsOmittedDefaultFlags() {
        var graph = json.readValue("""
                {"nodes":[
                  {"id":"a","type":"TASK","external":{"taskId":4,"policy":"SAME_DAY","block":true}},
                  {"id":"b","type":"TASK","runId":7,"status":"FAILED",
                   "message":"同步已写入，数据质量强规则未通过，已阻止下游执行"}
                ],"edges":[{"source":"a","target":"b"}]}
                """, WorkflowGraph.class);
        assertThat(graph.nodes().getFirst().qualityBlocked()).isFalse();
        assertThat(graph.nodes().getFirst().external().waitMinutes()).isZero();
        assertThat(graph.nodes().getLast().qualityBlocked()).isTrue();
        String saved = json.writeValueAsString(graph);
        assertThat(saved).doesNotContain("waitMinutes", "\"qualityBlocked\":false");
        assertThat(json.readValue(saved, WorkflowGraph.class)).isEqualTo(graph);
    }

    @Test
    void sourceCredentialsStayPrivate() {
        Source source = new Source();
        source.setSecret("private");
        assertThat(json.writeValueAsString(Result.ok(source))).doesNotContain("secret", "private");
    }

    @Test
    void apiKeepsIsoDatesNumericCountersAndPrivateSnapshots() {
        var run = new TaskRun();
        run.setBusinessDate(LocalDate.of(2026, 12, 12));
        run.setStartTime(LocalDateTime.of(2026, 12, 13, 1, 2, 3));
        run.setReadCount(4_000_000_000L);
        run.setUpperBound("18446744073709551615");
        run.setQualitySnapshot("private");
        run.setTargetKey("private");
        run.setQualityDeadline(run.getStartTime().plusMinutes(1));
        run.setRetryLog("private");
        var data = json.readTree(json.writeValueAsString(Result.ok(run))).path("data");
        assertThat(data.path("businessDate").stringValue()).isEqualTo("2026-12-12");
        assertThat(data.path("startTime").stringValue()).isEqualTo("2026-12-13T01:02:03");
        assertThat(data.path("readCount").longValue()).isEqualTo(4_000_000_000L);
        assertThat(data.path("upperBound").stringValue()).isEqualTo("18446744073709551615");
        assertThat(data.has("qualitySnapshot")).isFalse();
        assertThat(data.has("targetKey")).isFalse();
        assertThat(data.has("qualityDeadline")).isFalse();
        assertThat(data.path("qualityPending").booleanValue()).isTrue();
        run.setQualityDeadline(null);
        assertThat(json.valueToTree(run).path("qualityPending").booleanValue()).isFalse();
        assertThat(data.has("retryLog")).isFalse();
    }
}
