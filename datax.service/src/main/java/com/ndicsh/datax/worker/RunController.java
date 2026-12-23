package com.ndicsh.datax.worker;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** 供本机 API 提交、查询和取消执行实例。 */
@RestController
@RequestMapping("/internal")
public class RunController {

    private final RunService service;

    public RunController(RunService service) {
        this.service = service;
    }

    @GetMapping("/health")
    public RunService.Health health() {
        return service.health();
    }

    @PostMapping("/runs")
    public RunSnapshot submit(@Valid @RequestBody RunRequest request) {
        return service.submit(request);
    }

    @GetMapping("/runs/{id}")
    public RunSnapshot get(@PathVariable long id) {
        return service.get(id);
    }

    @PutMapping("/runs/{id}/cancellation")
    public RunSnapshot cancel(@PathVariable long id) {
        return service.cancel(id);
    }

    @PutMapping("/runs/{id}/acknowledgment")
    public void acknowledge(@PathVariable long id) {
        service.acknowledge(id);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> error(ResponseStatusException ex) {
        String code = switch (ex.getStatusCode().value()) {
            case 404 -> "NOT_FOUND";
            case 429 -> "QUEUE_FULL";
            case 503 -> "WORKER_NOT_READY";
            default -> "REJECTED";
        };
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("errorCode", code, "message", ex.getReason()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Map<String, String>> invalidRequest() {
        return ResponseEntity.badRequest().body(Map.of("errorCode", "REJECTED", "message", "请检查实例编号、任务配置和超时时间"));
    }
}
