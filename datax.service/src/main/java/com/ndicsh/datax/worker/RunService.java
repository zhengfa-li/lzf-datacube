package com.ndicsh.datax.worker;

import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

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
    private static final int PARALLELISM = 2;
    private static final int QUEUE_CAPACITY = 16;
    private static final int HISTORY_CAPACITY = 256;
    private static final int STOP_TIMEOUT_SECONDS = 10;

    private final DataxEngine engine;
    private final Map<Long, RunState> runs = new LinkedHashMap<>(HISTORY_CAPACITY);
    private final Map<Long, RunState> validating = new HashMap<>(QUEUE_CAPACITY);
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(PARALLELISM, PARALLELISM,
            0L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            new CustomizableThreadFactory("datax-run-"), new ThreadPoolExecutor.AbortPolicy());

    public RunService(DataxEngine engine) {
        this.engine = engine;
    }

    public DataxEngine.Health health() {
        return engine.health("mysqlreader", "postgresqlreader", "mysqlwriter", "postgresqlwriter");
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
            if (workers.isShutdown()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "执行服务正在停止");
            }
            run = new RunState(id);
            validating.put(id, run);
        }
        // SQL 解析和磁盘检查期间仍允许查询、取消，拒绝提交时保留原有历史。
        try {
            String writer = JobValidator.validate(request.job());
            String reader = request.job().at("/job/content/0/reader/name").asText();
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
            workers.execute(new Task(engine, request, run));
        } catch (RejectedExecutionException ex) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "执行队列已满，请稍后重试", ex);
        }
        retain(request.id(), run);
        return run.snapshot();
    }

    public synchronized RunSnapshot get(long id) {
        return find(id).snapshot();
    }

    public synchronized RunSnapshot cancel(long id) {
        RunState run = find(id);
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

    private RunState find(long id) {
        RunState run = lookup(id);
        if (run == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "执行实例不存在或已过期");
        }
        return run;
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
