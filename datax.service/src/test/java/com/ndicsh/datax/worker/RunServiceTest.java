package com.ndicsh.datax.worker;

import com.ndicsh.datax.worker.RunSnapshot.Status;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunServiceTest {
    @TempDir
    private Path directory;
    private RunResultStore results;

    @BeforeEach
    void setup() throws IOException {
        results = new RunResultStore(new JsonMapper(), directory.toString());
    }

    @Test
    void cancellationDuringValidationIsVisibleAndPreventsExecution() throws Exception {
        CountDownLatch checking = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicBoolean executed = new AtomicBoolean();
        DataxEngine engine = new DataxEngine(new JsonMapper(), ".", "") {
            @Override
            Health health(String... writers) {
                checking.countDown();
                try {
                    return new Health(resume.await(5, TimeUnit.SECONDS), "timeout");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return new Health(false, "interrupted");
                }
            }

            @Override
            void execute(RunRequest request, RunState run) {
                executed.set(true);
            }
        };
        RunService service = new RunService(engine, results, 2, 16);
        RunRequest request = new RunRequest(1, TestJobs.mysqlJob(), 30);
        var client = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1),
                new CustomizableThreadFactory("test-submit-"));
        try {
            var first = client.submit(() -> service.submit(request));
            assertThat(checking.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(service.get(1).status()).isEqualTo(Status.QUEUED);
            assertThatThrownBy(() -> service.acknowledge(1)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            assertThat(service.submit(request).status()).isEqualTo(Status.QUEUED);
            assertThat(service.cancel(1).status()).isEqualTo(Status.CANCELLED);
            resume.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).status()).isEqualTo(Status.CANCELLED);
            assertThat(service.submit(request).status()).isEqualTo(Status.CANCELLED);
        } finally {
            resume.countDown();
            client.shutdownNow();
            service.stop();
        }
        assertThat(executed).isFalse();
    }

    @Test
    void rejectsOverflowWithoutEvictingAnExistingRun() throws Exception {
        BusyEngine engine = new BusyEngine();
        RunService service = new RunService(engine, results, 2, 16);
        JsonNode job = TestJobs.mysqlJob();
        try {
            service.submit(new RunRequest(1, job, 30));
            service.submit(new RunRequest(2, job, 30));
            assertThat(engine.started.await(5, TimeUnit.SECONDS)).isTrue();
            // 两个工作线程被占用。先积累已取消的历史，再填满 16 个排队名额。
            for (int id = 3; id <= 256; id++) {
                service.submit(new RunRequest(id, job, 30));
                if (id <= 240) {
                    assertThat(service.cancel(id).status()).isEqualTo(Status.CANCELLED);
                }
            }
            assertThat(service.health()).isEqualTo(new RunService.Health(true, "ready", 2, 16, 2, 16));
            RunRequest next = new RunRequest(257, job, 30);
            assertThatThrownBy(() -> service.submit(next)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
            assertThatThrownBy(() -> service.get(next.id())).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
            assertThat(service.submit(new RunRequest(3, job, 30)).status()).isEqualTo(Status.CANCELLED);
            service.cancel(241);
            assertThat(service.health().queued()).isEqualTo(15);
            assertThat(service.submit(next).status()).isEqualTo(Status.QUEUED);
            // 3 已被内存淘汰，仍可从未确认的磁盘终态查询和去重。
            assertThat(service.get(3).status()).isEqualTo(Status.CANCELLED);
            assertThat(service.submit(new RunRequest(3, job, 30))).isEqualTo(service.get(3));
            assertThat(service.get(1).status()).isEqualTo(Status.QUEUED);
        } finally {
            engine.release.countDown();
            service.stop();
        }
    }

    @Test
    void usesConfiguredParallelismAndQueueCapacity() {
        BusyEngine engine = new BusyEngine();
        RunService service = new RunService(engine, results, 1, 1);
        try {
            assertThat(service.health()).isEqualTo(new RunService.Health(true, "ready", 0, 0, 1, 1));
            service.submit(new RunRequest(1, TestJobs.mysqlJob(), 30));
            service.submit(new RunRequest(2, TestJobs.mysqlJob(), 30));
            assertThatThrownBy(() -> service.submit(new RunRequest(3, TestJobs.mysqlJob(), 30)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        } finally {
            engine.release.countDown();
            service.stop();
        }
    }

    @Test
    void restoresUnconfirmedAttemptAndDoesNotExecuteAgainAfterAcknowledgment() throws Exception {
        long id = (1L << 60) + 8;
        var request = new RunRequest(id, TestJobs.mysqlJob(), 30);
        var finished = new CountDownLatch(1);
        DataxEngine engine = new DataxEngine(new JsonMapper(), ".", "") {
            @Override
            Health health(String... plugins) {
                return new Health(true, "ready");
            }

            @Override
            void execute(RunRequest job, RunState run) {
                run.accept("password=test-secret");
                run.accept("Total records read: 42");
                run.complete(0);
                finished.countDown();
            }
        };
        RunService service = new RunService(engine, results, 1, 1);
        RunSnapshot expected;
        try {
            service.submit(request);
            assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
            expected = service.get(id);
            assertThat(expected.writeCount()).isEqualTo(42);
        } finally {
            service.stop();
        }

        Path file = directory.resolve("datax-run-" + id + ".result");
        assertThat(Files.readString(file)).doesNotContain("password", "test-secret", "jdbc:");
        var restored = new RunService(new BusyEngine(), new RunResultStore(new JsonMapper(), directory.toString()), 1, 1);
        try {
            assertThat(restored.get(id)).isEqualTo(expected);
            assertThat(restored.cancel(id)).isEqualTo(expected);
            assertThat(restored.submit(request)).isEqualTo(expected);
            restored.acknowledge(id + 1);
            assertThat(restored.get(id)).isEqualTo(expected);
            restored.acknowledge(id);
            restored.acknowledge(id);
            assertThat(Files.size(file)).isZero();
            assertThatThrownBy(() -> restored.get(id)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
            assertThatThrownBy(() -> restored.submit(request)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            assertThat(restored.health().running()).isZero();
        } finally {
            restored.stop();
        }
    }

    @Test
    void interruptedAttemptRemainsUnknownAndCannotBeDispatchedAgainAfterRestart() throws IOException {
        assertThat(results.reserve(1)).isTrue();
        var restored = new RunResultStore(new JsonMapper(), directory.toString());
        assertThat(restored.reserve(1)).isFalse();
        RunService service = new RunService(new BusyEngine(), restored, 1, 1);
        try {
            assertThatThrownBy(() -> service.get(1)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
            assertThatThrownBy(() -> service.submit(new RunRequest(1, TestJobs.mysqlJob(), 30)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            assertThat(service.health().running()).isZero();
        } finally {
            service.stop();
        }
    }

    @Test
    void damagedResultsNeverEnableAnotherExecutionOfTheSameAttempt() throws IOException {
        Files.writeString(directory.resolve("datax-run-1.result"), "{broken");
        RunService service = new RunService(new BusyEngine(), results, 1, 1);
        try {
            assertThatThrownBy(() -> service.get(1)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
            assertThatThrownBy(() -> service.submit(new RunRequest(1, TestJobs.mysqlJob(), 30)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            assertThat(service.health().running()).isZero();
        } finally {
            service.stop();
        }
    }

    @Test
    void missingResultDirectoryMakesHealthAndAdmissionConsistentlyUnavailable() throws IOException {
        Path spool = directory.resolve("results");
        RunService service = new RunService(new BusyEngine(), new RunResultStore(new JsonMapper(), spool.toString()),
                1, 1);
        try {
            Files.delete(spool);
            assertThat(service.health().ready()).isFalse();
            assertThat(service.health().message()).contains("DATAX_RESULT_DIR");
            assertThatThrownBy(() -> service.submit(new RunRequest(5, TestJobs.mysqlJob(), 30)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
            Files.createDirectory(spool);
            assertThat(service.health().ready()).isTrue();
        } finally {
            service.stop();
        }
    }

    @Test
    void acceptsApiTimeoutBoundariesAndRejectsZeroAndOverflow() throws Exception {
        JsonNode job = TestJobs.mysqlJob();
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(new RunRequest(1, job, 30))).isEmpty();
            assertThat(validator.validate(new RunRequest(1, job, 86_400))).isEmpty();
            assertThat(validator.validate(new RunRequest(1, job, 0))).hasSize(1);
            assertThat(validator.validate(new RunRequest(1, job, 86_401))).hasSize(1);
        }
    }

    private static final class BusyEngine extends DataxEngine {
        private final CountDownLatch started = new CountDownLatch(2);
        private final CountDownLatch release = new CountDownLatch(1);

        BusyEngine() {
            super(new JsonMapper(), ".", "");
        }

        @Override
        Health health(String... writers) {
            return new Health(true, "ready");
        }

        @Override
        void execute(RunRequest request, RunState run) {
            started.countDown();
            try {
                release.await();
                run.complete(0);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                run.complete(-1);
            }
        }
    }
}
