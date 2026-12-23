package com.ndicsh.datax.worker;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunJsonTest {
    @Test
    void serializesFailureCodeWithoutRawDiagnostics() {
        RunState run = new RunState(7L);
        run.accept("Communications link failure: sensitive");
        run.complete(1);
        var json = new JsonMapper().writeValueAsString(run.snapshot());
        assertThat(json).contains("\"errorCode\":\"CONNECTION\"").doesNotContain("sensitive");
    }

    @Test
    void acceptsApiJobButRejectsUnknownRequestProperties() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .run(context -> {
                    var json = context.getBean(JsonMapper.class);
                    var request = new RunRequest(7L, TestJobs.mysqlJob(), 120);
                    var body = json.createObjectNode().put("id", 7).put("timeoutSeconds", 120)
                            .set("job", request.job());
                    assertThat(json.readValue(body.toString(), RunRequest.class)).isEqualTo(request);
                    body.put("extra", "not allowed");
                    assertThatThrownBy(() -> json.readValue(body.toString(), RunRequest.class))
                            .isInstanceOf(UnrecognizedPropertyException.class);
                });
    }
}
