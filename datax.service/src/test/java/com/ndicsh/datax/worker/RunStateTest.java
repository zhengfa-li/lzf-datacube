package com.ndicsh.datax.worker;

import com.ndicsh.datax.worker.RunSnapshot.ErrorCode;
import com.ndicsh.datax.worker.RunSnapshot.Status;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class RunStateTest {
    private final RunState run = new RunState(1L);

    @Test
    void failsOnDirtyRowsEvenWithExitCodeZeroAndHidesRawOutput() {
        run.accept("password=sensitive");
        run.accept("Total 7 records, 80 bytes | Speed 50B/s, 7 records/s | Error 2 records, 10 bytes");
        assertThat(run.snapshot().readCount()).isEqualTo(7);
        assertThat(run.snapshot().errorCount()).isEqualTo(2);
        run.accept("读出记录总数                 :                  12");
        run.accept("读写失败总数                 :                   2");
        // 即使最后一条摘要倒退，也不能抹掉进度日志中已经出现的失败记录。
        run.accept("Total records failed: 0");
        run.complete(0);
        run.cancel();
        RunSnapshot result = run.snapshot();
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.errorCode()).isEqualTo(ErrorCode.DIRTY_DATA);
        assertThat(result.log()).doesNotContain("password", "sensitive");
        assertThat(result.readCount()).isEqualTo(12);
        assertThat(result.errorCount()).isEqualTo(2);
        assertThat(result.writeCount()).isZero();
    }

    @Test
    void dirtyLimitDiagnosticWinsEvenWhenFinalCountersAreMissing() {
        run.accept("脏数据条数检查不通过");
        run.complete(0);
        assertThat(run.snapshot().status()).isEqualTo(Status.FAILED);
        assertThat(run.snapshot().errorCode()).isEqualTo(ErrorCode.DIRTY_DATA);
    }

    @Test
    void dirtyLimitWinsOverEarlierConstraintDiagnosticsAndCleanupErrors() {
        run.accept("Duplicate entry 'private' for key 'PRIMARY'");
        run.accept("脏数据条数检查不通过，限制是[0]条，但实际上捕获了[3]条.");
        run.accept("Communications link failure");
        run.complete(0);
        assertThat(run.snapshot().status()).isEqualTo(Status.FAILED);
        assertThat(run.snapshot().errorCode()).isEqualTo(ErrorCode.DIRTY_DATA);
        assertThat(run.snapshot().errorCount()).isEqualTo(3L);
        assertThat(run.snapshot().log()).doesNotContain("private");
    }

    @Test
    void dirtyPercentageDoesNotBecomeRetryableWhenAConnectionFailureAppearsOnTheSameLine() {
        run.accept("脏数据百分比检查不通过，Connection refused");
        run.complete(1);
        assertThat(run.snapshot().errorCode()).isEqualTo(ErrorCode.DIRTY_DATA);
    }

    @Test
    void countsSuccessfulRecordsOnlyWithoutDirtyRows() {
        run.accept("Total records read: 12");
        run.accept("Total records failed: 0");
        run.complete(0);
        assertThat(run.snapshot().status()).isEqualTo(Status.SUCCEEDED);
        assertThat(run.snapshot().writeCount()).isEqualTo(12);
        assertThat(run.snapshot().errorCode()).isNull();
    }

    @Test
    void doesNotClaimCommittedRowsOnFailure() {
        run.accept("Total records read: 20");
        run.accept("Duplicate entry 'sensitive' for key 'PRIMARY'");
        run.accept("Communications link failure");
        run.complete(1);
        RunSnapshot result = run.snapshot();
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.errorCode()).isEqualTo(ErrorCode.CONSTRAINT);
        assertThat(result.log()).contains("重复键").doesNotContain("sensitive");
        assertThat(result.writeCount()).isZero();
    }

    @Test
    void reportsPostgresAuthenticationFailureWithoutLeakingCredentials() {
        run.accept("FATAL: password authentication failed for user \"sensitive-user\"");
        run.complete(1);
        RunSnapshot result = run.snapshot();
        assertThat(result.message()).contains("PostgreSQL").doesNotContain("sensitive-user");
        assertThat(result.errorCode()).isEqualTo(ErrorCode.AUTHENTICATION);
        assertThat(result.log()).doesNotContain("sensitive-user");
    }

    @Test
    void onlyExplicitConnectivityErrorsAreTransient() {
        run.accept("Connection refused");
        run.complete(1);
        assertThat(run.snapshot().errorCode()).isEqualTo(ErrorCode.CONNECTION);
        RunState unknown = new RunState(2L);
        unknown.complete(1);
        assertThat(unknown.snapshot().errorCode()).isEqualTo(ErrorCode.ENGINE_FAILURE);
        RunState dirty = new RunState(3L);
        dirty.accept("Total records failed: 1");
        dirty.accept("Connection refused");
        dirty.complete(1);
        assertThat(dirty.snapshot().errorCode()).isEqualTo(ErrorCode.DIRTY_DATA);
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
            assertThat(run.snapshot().errorCode()).isEqualTo(ErrorCode.TIMEOUT);
        } finally {
            child.destroyForcibly();
        }
    }

    @Test
    void timeoutDoesNotMakeAPermanentFailureRetryable() throws Exception {
        Process child = child();
        try {
            run.accept("Access denied for user 'private'");
            run.timeout();
            assertThat(child.waitFor(5, TimeUnit.SECONDS)).isTrue();
            run.complete(child.exitValue());
            assertThat(run.snapshot().errorCode()).isEqualTo(ErrorCode.AUTHENTICATION);
            assertThat(run.snapshot().message()).contains("超时", "拒绝访问").doesNotContain("private");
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
