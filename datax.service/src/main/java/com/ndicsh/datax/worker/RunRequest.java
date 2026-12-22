package com.ndicsh.datax.worker;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** job 为完整的 DataX 配置，禁止在异常或日志中序列化请求。 */
public record RunRequest(@Positive long id, @NotNull JsonNode job,
                         @Positive @Max(86400) int timeoutSeconds) {
    @Override
    public String toString() {
        return "RunRequest[id=" + id + ", timeoutSeconds=" + timeoutSeconds + "]";
    }
}
