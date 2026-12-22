package com.ndicsh.datax.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

/** 封装执行服务 HTTP 契约。无效响应不得更新其他任务或提前提交位点。 */
@Component
public class WorkerClient {
    private static final Set<String> STATUSES = Set.of("QUEUED", "RUNNING", "FAILED", "SUCCEEDED", "CANCELLED");
    private final RestClient client;

    public WorkerClient(@Value("${datax.worker}") String address) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().requestFactory(factory).baseUrl(address + "/internal").build();
    }

    public record Snapshot(long id, String status, String log, long readCount, long writeCount, long errorCount,
                           String message) {
        static Snapshot failure(long id, String reason) {
            return new Snapshot(id, "FAILED", reason, 0, 0, 0, reason);
        }
    }

    public Object health() {
        try {
            return client.get().uri("/health").retrieve().body(JsonNode.class);
        } catch (RestClientException e) {
            return Map.of("ready", false, "message", "无法连接 datax.service，请检查执行服务");
        }
    }

    Snapshot submit(long id, Map<String, Object> job, int timeoutSeconds) {
        return checked(id, client.post().uri("/runs")
                .body(Map.of("id", id, "job", job, "timeoutSeconds", timeoutSeconds))
                .retrieve().body(Snapshot.class));
    }

    Snapshot get(long id) {
        return checked(id, client.get().uri("/runs/{id}", id).retrieve().body(Snapshot.class));
    }

    Snapshot cancel(long id) {
        return checked(id, client.put().uri("/runs/{id}/cancellation", id).retrieve().body(Snapshot.class));
    }

    private static Snapshot checked(long id, Snapshot snapshot) {
        if (snapshot == null || snapshot.id() != id || snapshot.status() == null
                || !STATUSES.contains(snapshot.status()) || snapshot.message() == null || snapshot.log() == null
                || snapshot.readCount() < 0 || snapshot.errorCount() < 0 || snapshot.writeCount() < 0) {
            throw new RestClientException("执行服务返回了无效实例状态");
        }
        return snapshot;
    }
}
