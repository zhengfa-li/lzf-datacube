package com.ndicsh.datax.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ndicsh.datax.worker.RunSnapshot.Status;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunServiceTest {

    @Test
    void cancellationDuringValidationIsVisibleAndPreventsExecution() throws Exception {
        CountDownLatch checking = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicBoolean executed = new AtomicBoolean();
        DataxEngine engine = new DataxEngine(new ObjectMapper(), ".", "") {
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
        RunService service = new RunService(engine);
        RunRequest request = new RunRequest(1, TestJobs.mysqlJob(), 30);
        var client = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1),
                new CustomizableThreadFactory("test-submit-"));
        try {
            var first = client.submit(() -> service.submit(request));
            assertThat(checking.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(service.get(1).status()).isEqualTo(Status.QUEUED);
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
        RunService service = new RunService(engine);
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
            RunRequest next = new RunRequest(257, job, 30);
            assertThatThrownBy(() -> service.submit(next)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
            assertThatThrownBy(() -> service.get(next.id())).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
            assertThat(service.submit(new RunRequest(3, job, 30)).status()).isEqualTo(Status.CANCELLED);
            service.cancel(241);
            assertThat(service.submit(next).status()).isEqualTo(Status.QUEUED);
            assertThatThrownBy(() -> service.get(3)).isInstanceOfSatisfying(ResponseStatusException.class,
                    ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
            assertThat(service.get(1).status()).isEqualTo(Status.QUEUED);
        } finally {
            engine.release.countDown();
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
            super(new ObjectMapper(), ".", "");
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
