package com.ndicsh.datax.worker;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class DataxEngineTest {

    @Test
    void checksBothWritersForHealthButOnlySelectedWriterForSubmission(@TempDir Path home) throws IOException {
        Files.createFile(Files.createDirectories(home.resolve("conf")).resolve("core.json"));
        Files.createFile(Files.createDirectories(home.resolve("lib")).resolve("datax-core.jar"));
        Path reader = plugin(home, "reader", "mysqlreader");
        Path mysql = plugin(home, "writer", "mysqlwriter");
        Files.createFile(reader.resolve("mysql-connector-j-" + JobValidator.MYSQL_DRIVER_VERSION + ".jar.candidate"));
        Files.createFile(mysql.resolve("mysql-connector-j-" + JobValidator.MYSQL_DRIVER_VERSION + ".jar.candidate"));
        DataxEngine engine = new DataxEngine(new JsonMapper(), home.toString(), "");
        assertThat(engine.health("mysqlreader", "mysqlwriter").ready()).isTrue();
        assertThat(engine.health("mysqlreader", "mysqlwriter", "postgresqlwriter").message()).contains("postgresqlwriter");
        Path postgres = plugin(home, "writer", "postgresqlwriter");
        assertThat(engine.health("postgresqlwriter").ready()).isFalse();
        Files.createFile(postgres.resolve("postgresql-" + JobValidator.POSTGRES_DRIVER_VERSION + ".jar.candidate"));
        assertThat(engine.health("mysqlreader", "mysqlwriter", "postgresqlwriter").ready()).isTrue();
        assertThat(engine.health("postgresqlreader", "mysqlwriter").ready()).isFalse();
        Path pgReader = plugin(home, "reader", "postgresqlreader");
        Files.createFile(pgReader.resolve("postgresql-" + JobValidator.POSTGRES_DRIVER_VERSION + ".jar.candidate"));
        assertThat(engine.health("postgresqlreader").ready()).isFalse();
        Path pgLibs = Files.createDirectories(pgReader.resolveSibling("libs"));
        Files.createFile(pgLibs.resolve("postgis-jdbc-2025.1.1.jar"));
        Files.createFile(pgLibs.resolve("postgis-geometry-2025.1.1.jar"));
        assertThat(engine.health("postgresqlreader", "mysqlwriter").ready()).isTrue();
        assertThat(engine.health("postgresqlreader", "postgresqlwriter").ready()).isTrue();
    }

    @Test
    void usesClasspathDriverOnlyWhenVersionDirectoryIsAbsent(@TempDir Path home) throws IOException {
        Files.createFile(Files.createDirectories(home.resolve("conf")).resolve("core.json"));
        Files.createFile(Files.createDirectories(home.resolve("lib")).resolve("datax-core.jar"));
        Path versions = plugin(home, "reader", "mysqlreader");
        Path libs = Files.createDirectories(versions.resolveSibling("libs"));
        Files.createFile(libs.resolve("mysql-connector-j-" + JobValidator.MYSQL_DRIVER_VERSION + ".jar"));
        DataxEngine engine = new DataxEngine(new JsonMapper(), home.toString(), "");
        assertThat(engine.health("mysqlreader").ready()).isFalse();
        Files.delete(versions);
        assertThat(engine.health("mysqlreader").ready()).isTrue();
    }

    private Path plugin(Path home, String type, String name) throws IOException {
        Path plugin = Files.createDirectories(home.resolve("plugin").resolve(type).resolve(name));
        Files.createFile(plugin.resolve("plugin.json"));
        Files.createFile(plugin.resolve(name + ".jar"));
        return Files.createDirectories(plugin.resolve("ext_libs"));
    }
}
