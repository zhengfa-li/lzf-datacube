package com.ndicsh.datax.worker;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 管理有界执行队列和按提交顺序保留的实例历史。 */
@Service
public class RunService {
    private static final int HISTORY_CAPACITY = 256;
    private static final int STOP_TIMEOUT_SECONDS = 10;

    private final DataxEngine engine;
    private final RunResultStore results;
    private final Map<Long, RunState> runs = new LinkedHashMap<>(HISTORY_CAPACITY);
    private final Map<Long, RunState> validating = new HashMap<>();
    private final ThreadPoolExecutor workers;
    private final int queueCapacity;

    public RunService(DataxEngine engine, RunResultStore results, @Value("${datax.parallelism}") int parallelism,
                      @Value("${datax.queue-capacity}") int queueCapacity) {
        this.engine = engine;
        this.results = results;
        this.queueCapacity = queueCapacity;
        workers = new ThreadPoolExecutor(parallelism, parallelism, 0L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), new CustomizableThreadFactory("datax-run-"),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public record Health(boolean ready, String message, int running, int queued, int parallelism, int queueCapacity) {
    }

    public Health health() {
        var health = results.available()
                ? engine.health("mysqlreader", "postgresqlreader", "mysqlwriter", "postgresqlwriter")
                : new DataxEngine.Health(false, "请检查 DATAX_RESULT_DIR 目录及读写权限");
        return new Health(health.ready(), health.message(), workers.getActiveCount(), workers.getQueue().size(),
                workers.getMaximumPoolSize(), queueCapacity);
    }

    /** 同一实例的重复派发只返回原状态，重跑由 API 创建新的实例编号。 */
    public RunSnapshot submit(RunRequest request) {
        long id = request.id();
        RunState run;
        synchronized (this) {
            RunState existing = lookup(id);
            if (existing != null) {
                return existing.snapshot();
            }
            if (!results.unused(id)) {
                RunSnapshot saved = results.read(id);
                if (saved != null) {
                    return saved;
                }
                // 已确认、损坏或不可读的结果都不能作为重新执行的依据。
                throw new ResponseStatusException(HttpStatus.CONFLICT, "原执行结果待定、已确认或无法读取，禁止重复派发");
            }
            if (workers.isShutdown()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "执行服务正在停止");
            }
            run = new RunState(id, results::save);
            validating.put(id, run);
        }
        // SQL 解析和磁盘检查期间仍允许查询、取消，拒绝提交时保留原有历史。
        try {
            String writer = JobValidator.validate(request.job());
            String reader = request.job().at("/job/content/0/reader/name").stringValue();
            return enqueue(request, run, engine.health(reader, writer));
        } finally {
            synchronized (this) {
                validating.remove(id, run);
            }
        }
    }

    private synchronized RunSnapshot enqueue(RunRequest request, RunState run, DataxEngine.Health health) {
        if (run.finished()) {
            return run.snapshot();
        }
        if (!health.ready()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, health.message());
        }
        try {
            if (!results.reserve(request.id())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该执行编号已使用，禁止重复派发");
            }
            workers.execute(new Task(engine, request, run));
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法写入执行结果目录", ex);
        } catch (RejectedExecutionException ex) {
            results.releaseRejected(request.id());
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "执行队列已满，请稍后重试", ex);
        }
        retain(request.id(), run);
        return run.snapshot();
    }

    public synchronized RunSnapshot get(long id) {
        RunState run = lookup(id);
        RunSnapshot result = run == null ? results.read(id) : run.snapshot();
        if (result == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "执行实例不存在或已过期");
        }
        return result;
    }

    public synchronized RunSnapshot cancel(long id) {
        RunState run = lookup(id);
        if (run == null) {
            return get(id);
        }
        run.cancel();
        if (validating.containsKey(id)) {
            retain(id, run);
        } else {
            workers.getQueue().removeIf(runnable -> runnable instanceof Task task && task.runState() == run);
        }
        return run.snapshot();
    }

    private RunState lookup(long id) {
        return runs.getOrDefault(id, validating.get(id));
    }

    public synchronized void acknowledge(long id) {
        RunState run = lookup(id);
        if (run != null && !run.finished()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "运行中的实例不能确认终态");
        }
        results.acknowledge(id);
    }

    /** 成功入队或明确取消后才占用历史名额，避免队列满时重试导致旧实例丢失。 */
    private void retain(long id, RunState run) {
        validating.remove(id);
        if (runs.size() >= HISTORY_CAPACITY) {
            var entries = runs.entrySet().iterator();
            while (entries.hasNext()) {
                if (entries.next().getValue().finished()) {
                    entries.remove();
                    break;
                }
            }
        }
        runs.put(id, run);
    }

    @PreDestroy
    synchronized void stop() {
        validating.values().forEach(RunState::cancel);
        runs.values().forEach(RunState::cancel);
        workers.shutdown();
        try {
            if (!workers.awaitTermination(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException ex) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private record Task(DataxEngine engine, RunRequest request, RunState runState) implements Runnable {
        @Override
        public void run() {
            engine.execute(request, runState);
        }
    }
}
