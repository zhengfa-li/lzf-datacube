package com.ndicsh.datax.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** 以独立 JVM 运行开源 DataX，避免 Engine.main 的 System.exit 影响服务。 */
@Component
class DataxEngine {
    private static final Logger LOGGER = LoggerFactory.getLogger(DataxEngine.class);
    private static final String MAIN_CLASS = "com.alibaba.datax.core.Engine";
    private final ObjectMapper mapper;
    private final Path home;
    private final Path executable;

    DataxEngine(ObjectMapper mapper, @Value("${datax.home}") String home, @Value("${datax.java}") String java) {
        this.mapper = mapper;
        this.home = Path.of(home).toAbsolutePath().normalize();
        String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        this.executable = java.isBlank()
                ? Path.of(System.getProperty("java.home"), "bin", binary) : Path.of(java).toAbsolutePath();
    }

    record Health(boolean ready, String message) {
    }

    Health health(String... plugins) {
        if (!Files.isRegularFile(executable) || !Files.isExecutable(executable)) {
            return new Health(false, "请将 DATAX_JAVA 指向可执行的 Java 文件");
        }
        if (!Files.isRegularFile(home.resolve("conf/core.json")) || !hasJar("lib", "datax-core")) {
            return new Health(false, "请将 DATAX_HOME 指向已构建的 DataX 运行目录");
        }
        for (String plugin : plugins) {
            String type = plugin.endsWith("reader") ? "reader" : "writer";
            if (!hasPlugin(type, plugin)) {
                return new Health(false, "DataX 缺少 " + plugin + " 插件或驱动，请重建运行目录");
            }
        }
        return new Health(true, "DataX 运行目录已就绪");
    }

    private boolean hasPlugin(String type, String name) {
        String directory = "plugin/" + type + "/" + name;
        Path plugin = home.resolve(directory);
        if (!Files.isRegularFile(plugin.resolve("plugin.json")) || !hasJar(directory, name)) {
            return false;
        }
        if ("postgresqlreader".equals(name) && (!hasJar(directory + "/libs", "postgis-jdbc-")
                || !hasJar(directory + "/libs", "postgis-geometry-"))) {
            return false;
        }
        boolean postgres = name.startsWith("postgresql");
        String version = postgres ? JobValidator.POSTGRES_DRIVER_VERSION : JobValidator.MYSQL_DRIVER_VERSION;
        String driver = (postgres ? "postgresql-" : "mysql-connector-j-") + version + ".jar";
        Path versions = plugin.resolve("ext_libs");
        // DataX DriverLoader 仅在没有 ext_libs 目录时才使用插件自带的类路径。
        if (!Files.isDirectory(versions)) {
            return Files.isRegularFile(plugin.resolve("libs").resolve(driver));
        }
        return hasDriver(versions, driver) || hasDriver(versions.resolve(version), driver);
    }

    private boolean hasDriver(Path directory, String driver) {
        return Files.isRegularFile(directory.resolve(driver + ".candidate"))
                || Files.isRegularFile(directory.resolve(driver));
    }

    private boolean hasJar(String directory, String prefix) {
        try (Stream<Path> files = Files.list(home.resolve(directory))) {
            return files.filter(Files::isRegularFile).map(path -> path.getFileName().toString())
                    .anyMatch(name -> name.startsWith(prefix) && name.endsWith(".jar"));
        } catch (IOException ex) {
            return false;
        }
    }

    void execute(RunRequest request, RunState run) {
        if (run.finished()) {
            return;
        }
        Path directory = null;
        int exitCode = -1;
        try {
            directory = Files.createTempDirectory("datax-run-");
            Path job = directory.resolve("job.json");
            Path logging = directory.resolve("console.xml");
            try (InputStream in = new ClassPathResource("engine-logback.xml").getInputStream()) {
                Files.copy(in, logging);
            }
            mapper.writeValue(job.toFile(), executionJob(request.job()));
            Process process = run.start(command(directory, job, logging));
            if (process != null) {
                exitCode = observe(process, request.timeoutSeconds(), run);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ex) {
            LOGGER.warn("实例 {} 执行异常 ({})", request.id(), ex.getClass().getSimpleName());
        } finally {
            if (directory != null) {
                remove(directory.resolve("job.json"));
                remove(directory.resolve("console.xml"));
                remove(directory);
            }
            run.complete(exitCode);
        }
    }

    /** 仅对已通过校验的 PG 读端启用会话与事务级只读，不修改请求或写端连接。 */
    static JsonNode executionJob(JsonNode job) {
        if (!"postgresqlreader".equals(job.at("/job/content/0/reader/name").asText())) {
            return job;
        }
        JsonNode runtime = job.deepCopy();
        ArrayNode urls = (ArrayNode) runtime.at("/job/content/0/reader/parameter/connection/0/jdbcUrl");
        urls.set(0, urls.textNode(urls.get(0).asText() + "&readOnly=true&readOnlyMode=always"));
        return runtime;
    }

    private ProcessBuilder command(Path directory, Path job, Path logging) {
        return new ProcessBuilder(executable.toString(), "-Xms64m", "-Xmx512m", "-Dfile.encoding=UTF-8",
                // 上游 DriverLoader 反射调用 URLClassLoader.addURL，仅开放给独立的 DataX JVM。
                "--add-opens=java.base/java.net=ALL-UNNAMED",
                "-Ddatax.home=" + home, "-Dlogback.configurationFile=" + logging,
                "-classpath", home.resolve("lib") + "/*", MAIN_CLASS,
                "-mode", "standalone", "-jobid", "-1", "-job", job.toString())
                .directory(directory.toFile()).redirectErrorStream(true);
    }

    private int observe(Process process, int timeoutSeconds, RunState run) throws IOException, InterruptedException {
        try (BufferedReader output = process.inputReader(StandardCharsets.UTF_8)) {
            process.onExit().orTimeout(timeoutSeconds, TimeUnit.SECONDS).exceptionally(ex -> {
                run.timeout();
                return null;
            });
            String line;
            while ((line = output.readLine()) != null) {
                run.accept(line.strip());
            }
            return process.waitFor();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor();
            }
        }
    }

    private void remove(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ex) {
            LOGGER.warn("清理临时文件失败，请检查权限并清理 {}", file);
        }
    }
}
