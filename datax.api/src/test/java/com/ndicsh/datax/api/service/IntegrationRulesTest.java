package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.SourceInput;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IntegrationRulesTest {
    @Test
    void appliesActiveFlagOnlyToTablesWithThatColumn() {
        var flag = new Column("VALID", "int", false, false, "");
        assertEquals("`valid` = 1", MetadataService.validFilter(List.of(flag)));
        assertEquals("", MetadataService.validFilter(List.of()));
    }

    @Test
    void incrementIsLowerExclusiveUpperInclusive() {
        assertEquals("`valid` = 1 AND `id` > -1 AND `id` <= 25",
                JobFactory.window("`valid` = 1", "id", "-1", "25"));
        assertEquals("`seq` > 8 AND `seq` <= 8", JobFactory.window("", "seq", "8", "8"));
    }

    @Test
    void onlyIdentifiersCanBeUsedAsColumns() {
        assertEquals("`order`", MetadataService.quote("order"));
        assertThrows(BusinessException.class, () -> MetadataService.quote("bad name"));
        assertThrows(BusinessException.class, () -> MetadataService.quote("x.y"));
    }

    @Test
    void fieldModeRequiresNonNullableTargetsUnlessDatabaseSuppliesThem() {
        var id = new Column("id", "bigint", false, true, "", true);
        var name = new Column("name", "varchar", false, false, "");
        var note = new Column("note", "varchar", true, false, "");
        var columns = List.of(id, name, note);
        JobFactory.checkRequiredColumns(List.of("name"), columns);
        assertThrows(BusinessException.class, () -> JobFactory.checkRequiredColumns(List.of("id"), columns));
        assertThrows(BusinessException.class, () -> JobFactory.checkRequiredColumns(List.of("name", "name"), columns));
    }

    @Test
    void rejectsImpossibleAndNonSixPartSchedules() {
        var start = LocalDateTime.of(2026, 1, 1, 2, 0);
        assertEquals(start.plusDays(1), TaskService.nextTime("0 0 2 * * *", start));
        assertThrows(BusinessException.class, () -> TaskService.nextTime("0 2 * * *", start));
        assertThrows(BusinessException.class, () -> TaskService.nextTime("0 0 2 31 2 *", start));
    }

    @Test
    void passwordsUseIndependentNoncesAndSurviveRestart(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("source.key");
        var first = new SecretStore(file);
        String sealed = first.seal("中文密码");
        assertNotEquals(sealed, first.seal("中文密码"));
        assertEquals("中文密码", new SecretStore(file).open(sealed));
        assertThrows(BusinessException.class, () -> new SecretStore(directory.resolve("other.key")).open(sealed));
    }

    @Test
    void recordDiagnosticsNeverContainDataSourcePasswords() {
        var source = new SourceInput(1L, "demo", "localhost", 3306, "orders", "MYSQL", "",
                "reader", "sample-secret", "", null);
        var plan = new JobFactory.Plan(Map.of("password", source.password()), "42");
        assertFalse(source.toString().contains(source.password()));
        assertFalse(plan.toString().contains(source.password()));
    }

    @Test
    void reportsCorruptCredentialsAsBusinessErrors(@TempDir Path directory) throws IOException {
        SecretStore store = new SecretStore(directory.resolve("source.key"));
        assertThrows(BusinessException.class, () -> store.open("%%%"));
        assertThrows(BusinessException.class, () -> store.open("AQID"));
        assertThrows(BusinessException.class, () -> store.open(null));
        assertEquals("", store.open(store.seal("")));
    }

    @Test
    void requiresSameProject() {
        assertThrows(BusinessException.class, () -> CatalogService.checkProject(2L, 3L));
    }
}
