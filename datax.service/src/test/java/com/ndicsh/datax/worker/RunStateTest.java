package com.ndicsh.datax.worker;

import com.ndicsh.datax.worker.RunSnapshot.Status;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class RunStateTest {
    private final RunState run = new RunState(1L);

    @Test
    void extractsOnlyAggregatesFromDataxOutput() {
        run.accept("password=sensitive");
        run.accept("Total 7 records, 80 bytes | Speed 50B/s, 7 records/s | Error 2 records, 10 bytes");
        assertThat(run.snapshot().readCount()).isEqualTo(7);
        assertThat(run.snapshot().errorCount()).isEqualTo(2);
        run.accept("读出记录总数                 :                  12");
        run.accept("读写失败总数                 :                   2");
        run.complete(0);
        run.cancel();
        RunSnapshot result = run.snapshot();
        assertThat(result.status()).isEqualTo(Status.SUCCEEDED);
        assertThat(result.log()).doesNotContain("password", "sensitive");
        assertThat(result.readCount()).isEqualTo(12);
        assertThat(result.errorCount()).isEqualTo(2);
        assertThat(result.writeCount()).isEqualTo(10);
    }

    @Test
    void doesNotClaimCommittedRowsOnFailure() {
        run.accept("Total records read: 20");
        run.accept("Duplicate entry 'sensitive' for key 'PRIMARY'");
        run.complete(1);
        RunSnapshot result = run.snapshot();
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.log()).contains("重复键").doesNotContain("sensitive");
        assertThat(result.writeCount()).isZero();
    }

    @Test
    void reportsPostgresAuthenticationFailureWithoutLeakingCredentials() {
        run.accept("FATAL: password authentication failed for user \"sensitive-user\"");
        run.complete(1);
        RunSnapshot result = run.snapshot();
        assertThat(result.message()).contains("PostgreSQL").doesNotContain("sensitive-user");
        assertThat(result.log()).doesNotContain("sensitive-user");
    }

    @Test
    void queuedCancellationPreventsLaunch() throws Exception {
        run.cancel();
        assertThat(run.start(new ProcessBuilder("unused"))).isNull();
        run.complete(-1);
        assertThat(run.snapshot().status()).isEqualTo(Status.CANCELLED);
    }

    @Test
    void timeoutStopsChildAndCannotBeOverwrittenByCancellation() throws Exception {
        Process child = child();
        try {
            run.timeout();
            run.cancel();
            assertThat(child.waitFor(5, TimeUnit.SECONDS)).isTrue();
            run.complete(child.exitValue());
            assertThat(run.snapshot().status()).isEqualTo(Status.FAILED);
            assertThat(run.snapshot().message()).contains("超时");
        } finally {
            child.destroyForcibly();
        }
    }

    @Test
    void cancellationStopsChildAndCannotBeOverwrittenByTimeout() throws Exception {
        Process child = child();
        try {
            run.cancel();
            run.timeout();
            assertThat(child.waitFor(5, TimeUnit.SECONDS)).isTrue();
            run.complete(child.exitValue());
            assertThat(run.snapshot().status()).isEqualTo(Status.CANCELLED);
        } finally {
            child.destroyForcibly();
        }
    }

    private Process child() throws Exception {
        String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String javaPath = Path.of(System.getProperty("java.home"), "bin", binary).toString();
        String classes = Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        return run.start(new ProcessBuilder(javaPath, "-cp", classes, Sleeper.class.getName()));
    }

    public static class Sleeper {
        public static void main(String[] args) throws InterruptedException {
            Thread.sleep(30_000);
        }
    }
}
