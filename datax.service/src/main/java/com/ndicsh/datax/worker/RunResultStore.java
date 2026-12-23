package com.ndicsh.datax.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;

/** 单执行器按尝试编号保存未确认的脱敏终态。确认后仅保留空文件，拦截迟到的重复派发。 */
@Component
final class RunResultStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(RunResultStore.class);
    private static final Pattern OWNED_FILE = Pattern.compile("datax-run-\\d+\\.(result|tmp)");
    private static final Duration PENDING_TTL = Duration.ofDays(7);
    private static final Duration MARKER_TTL = Duration.ofDays(1);

    private final ObjectMapper mapper;
    private final Path directory;

    RunResultStore(ObjectMapper mapper, @Value("${datax.result-dir}") String directory) throws IOException {
        this.mapper = mapper;
        if (directory.isBlank()) {
            throw new IllegalArgumentException("执行结果目录不能为空");
        }
        this.directory = Files.createDirectories(Path.of(directory).toAbsolutePath().normalize());
    }

    private Path file(long id) {
        return directory.resolve("datax-run-" + id + ".result");
    }

    boolean available() {
        return Files.isDirectory(directory) && Files.isReadable(directory) && Files.isWritable(directory);
    }

    /** 在入队前独占编号。单字节代表结果待定，零字节代表已确认。 */
    boolean reserve(long id) throws IOException {
        try {
            Files.write(file(id), new byte[]{1}, CREATE_NEW);
            return true;
        } catch (FileAlreadyExistsException ex) {
            return false;
        }
    }

    void releaseRejected(long id) {
        try {
            Files.deleteIfExists(file(id));
        } catch (IOException ex) {
            LOGGER.warn("清除已拒绝的执行编号 {} 失败，将按保留期清理", id);
        }
    }

    void save(RunSnapshot result) {
        try {
            Path temp = Files.createTempFile(directory, "datax-run-", ".tmp");
            try {
                mapper.writeValue(temp.toFile(), result);
                Files.move(temp, file(result.id()), ATOMIC_MOVE, REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | JacksonException ex) {
            // 写入失败时仍可通过内存查询，绝不能把已提交的同步误判为可重试故障。
            LOGGER.warn("执行结果 {} 暂存失败，异常类型 {}", result.id(), ex.getClass().getSimpleName());
        }
    }

    boolean unused(long id) {
        return Files.notExists(file(id), NOFOLLOW_LINKS);
    }

    RunSnapshot read(long id) {
        Path path = file(id);
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            if (Files.size(path) <= 1) {
                return null;
            }
            RunSnapshot result = mapper.readValue(path.toFile(), RunSnapshot.class);
            if (result != null && result.id() == id && result.status() != null
                    && result.status() != RunSnapshot.Status.QUEUED && result.status() != RunSnapshot.Status.RUNNING
                    && result.message() != null && result.log() != null && result.readCount() >= 0
                    && result.writeCount() >= 0 && result.errorCount() >= 0) {
                return result;
            }
            LOGGER.warn("执行结果 {} 暂存内容无效", id);
        } catch (IOException | JacksonException ex) {
            LOGGER.warn("执行结果 {} 读取失败，异常类型 {}", id, ex.getClass().getSimpleName());
        }
        return null;
    }

    void acknowledge(long id) {
        Path path = file(id);
        try {
            if (Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) > 0) {
                Files.write(path, new byte[0], TRUNCATE_EXISTING, NOFOLLOW_LINKS);
            }
        } catch (IOException ex) {
            LOGGER.warn("执行结果 {} 清理失败，将按保留期清理", id);
        }
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    void cleanup() {
        Instant now = Instant.now();
        try (var files = Files.newDirectoryStream(directory, "datax-run-*")) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                if (OWNED_FILE.matcher(name).matches()) {
                    expire(path, now, name.endsWith(".tmp"));
                }
            }
        } catch (IOException ex) {
            LOGGER.warn("无法扫描执行结果目录，异常类型 {}", ex.getClass().getSimpleName());
        }
    }

    private void expire(Path path, Instant now, boolean temporary) {
        try {
            var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
            Duration ttl = temporary || attrs.size() == 0 ? MARKER_TTL : PENDING_TTL;
            if (attrs.isRegularFile() && attrs.lastModifiedTime().toInstant().isBefore(now.minus(ttl))) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ex) {
            LOGGER.warn("清理过期执行结果失败，异常类型 {}", ex.getClass().getSimpleName());
        }
    }
}
