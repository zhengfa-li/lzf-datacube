package com.ndicsh.datax.worker;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class RunResultStoreTest {
    @Test
    void cleanupOnlyRemovesOwnedFilesAfterTheirRespectiveRetentionPeriods(@TempDir Path directory) throws IOException {
        RunResultStore results = new RunResultStore(new JsonMapper(), directory.toString());
        for (int id = 1; id <= 4; id++) {
            new RunState(id, results::save).complete(0);
        }
        results.acknowledge(2);
        results.acknowledge(4);
        FileTime twoDaysAgo = FileTime.from(Instant.now().minus(Duration.ofDays(2)));
        Files.setLastModifiedTime(directory.resolve("datax-run-1.result"), twoDaysAgo);
        Files.setLastModifiedTime(directory.resolve("datax-run-2.result"), twoDaysAgo);
        Files.setLastModifiedTime(directory.resolve("datax-run-3.result"),
                FileTime.from(Instant.now().minus(Duration.ofDays(8))));
        Path temporary = Files.createFile(directory.resolve("datax-run-42.tmp"));
        Path unrelated = Files.createFile(directory.resolve("datax-run-manual.tmp"));
        Files.setLastModifiedTime(temporary, twoDaysAgo);
        Files.setLastModifiedTime(unrelated, twoDaysAgo);

        results.cleanup();

        assertThat(results.read(1).status()).isEqualTo(RunSnapshot.Status.SUCCEEDED);
        assertThat(results.unused(2)).isTrue();
        assertThat(results.unused(3)).isTrue();
        assertThat(results.unused(4)).isFalse();
        assertThat(temporary).doesNotExist();
        assertThat(unrelated).exists();
    }
}
