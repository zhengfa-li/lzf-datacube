package com.ndicsh.datax.api.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

/** 封装执行服务 HTTP 契约。无效响应不得更新其他任务或提前提交位点。 */
@Component
public class WorkerClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorkerClient.class);
    private static final Set<String> STATUSES = Set.of("QUEUED", "RUNNING", "FAILED", "SUCCEEDED", "CANCELLED");
    private final RestClient client;

    public WorkerClient(@Value("${datax.worker}") String address) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().requestFactory(factory).baseUrl(address + "/internal").build();
    }

    public record Snapshot(long id, String status, String log, long readCount, long writeCount, long errorCount,
                           String message, String errorCode) {
        public Snapshot {
            // 兼容仅根据退出码判定成功的旧执行器，保留失败计数并禁止自动重试和位点推进。
            if ("SUCCEEDED".equals(status) && (errorCount > 0 || "DIRTY_DATA".equals(errorCode))) {
                status = "FAILED";
                errorCode = "DIRTY_DATA";
                writeCount = 0;
                message = "同步存在脏数据，请核对已写入的数据";
            }
        }

        static Snapshot failure(long id, String reason, String errorCode) {
            return new Snapshot(id, "FAILED", reason, 0, 0, 0, reason, errorCode);
        }

        // 旧执行器缺少错误码或新版本出现未识别的错误时，按不可自动重试处理。
        boolean transientFailure() {
            return "FAILED".equals(status) && errorCount == 0 && switch (errorCode) {
                case "TIMEOUT", "CONNECTION", "QUEUE_FULL" -> true;
                case null, default -> false;
            };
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
        try {
            return checked(id, client.post().uri("/runs")
                    .body(Map.of("id", id, "job", job, "timeoutSeconds", timeoutSeconds))
                    .retrieve().body(Snapshot.class));
        } catch (RestClientResponseException ex) {
            return rejection(id, ex);
        }
    }

    // 代理的 5xx 和请求超时无法证明执行器未受理。只处理已明确拒绝的派发。
    static Snapshot rejection(long id, RestClientResponseException ex) {
        return switch (ex.getStatusCode().value()) {
            case 429 -> Snapshot.failure(id, "执行队列已满，请稍后重试", "QUEUE_FULL");
            case 400, 401, 403, 404, 405, 422 -> Snapshot.failure(id, "执行服务拒绝派发，请检查任务配置", "REJECTED");
            case 503 -> {
                JsonNode body = ex.getResponseBodyAs(JsonNode.class);
                if (body == null || !"WORKER_NOT_READY".equals(body.path("errorCode").stringValue(""))) {
                    throw ex;
                }
                yield Snapshot.failure(id, "DataX 运行环境未就绪", "WORKER_NOT_READY");
            }
            default -> throw ex;
        };
    }

    Snapshot get(long id) {
        return checked(id, client.get().uri("/runs/{id}", id).retrieve().body(Snapshot.class));
    }

    Snapshot cancel(long id) {
        return checked(id, client.put().uri("/runs/{id}/cancellation", id).retrieve().body(Snapshot.class));
    }

    /** 仅在 API 已提交对应尝试的最终结果后调用。确认失败时由执行器按保留期清理。 */
    void acknowledge(long executionId) {
        try {
            client.put().uri("/runs/{id}/acknowledgment", executionId).retrieve().toBodilessEntity();
        } catch (RestClientException ex) {
            LOGGER.warn("执行结果 {} 确认失败，异常类型 {}", executionId, ex.getClass().getSimpleName());
        }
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
