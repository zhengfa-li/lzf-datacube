package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlMappingServiceTest {
    private final Column id = new Column("id", "bigint", false, true, "");
    private final Column name = new Column("name", "character varying(30)", false, false, "");
    private final Column label = new Column("label", "varchar", true, false, "");

    private SqlMappingService.Analysis check(List<Column> from, List<Mapping> mappings) {
        return SqlMappingService.match("", List.of("a", "b"), from, List.of(id, name), "update", mappings);
    }

    @Test
    void matchesByNameInSelectOrder() {
        var result = check(List.of(name, id), List.of());
        assertEquals(List.of(new Mapping("name", "name"), new Mapping("id", "id")), result.inspection().mappings());
        assertTrue(result.inspection().warnings().isEmpty());
        result.requireRunnable();
    }

    @Test
    void restoresSelectOrderWhenManualPairsAreReversed() {
        var result = check(List.of(label, id), List.of(new Mapping("id", "id"), new Mapping("label", "name")));
        assertEquals("name", result.inspection().mappings().get(0).target());
        result.requireRunnable();
    }

    @Test
    void incompleteMappingGeneratesPersistableWarningsButCannotRun() {
        var result = check(List.of(id, label), List.of());
        assertFalse(result.inspection().warnings().isEmpty());
        assertEquals("", result.inspection().mappings().get(1).target());
        assertThrows(BusinessException.class, result::requireRunnable);
    }

    @Test
    void rejectsDuplicateAliasesAndTargetsOnDispatch() {
        var duplicate = check(List.of(id, id), List.of());
        assertThrows(BusinessException.class, duplicate::requireRunnable);
        var collision = check(List.of(id, name), List.of(new Mapping("id", "id"), new Mapping("name", "id")));
        assertThrows(BusinessException.class, collision::requireRunnable);
    }

    @Test
    void savingCannotSilentlyDiscardAConflictingOrObsoleteManualPair() {
        for (String extra : List.of("name", "old_name")) {
            List<Mapping> submitted = List.of(new Mapping("id", "id"), new Mapping("name", "name"),
                    new Mapping(extra, "id"));
            var inspection = check(List.of(id, name), submitted).inspection();
            var reloaded = check(List.of(id, name), inspection.forStorage(submitted));
            assertThrows(BusinessException.class, reloaded::requireRunnable);
        }
    }

    @Test
    void warnsWithoutBlockingOptionalFieldsAndTypeConversions() {
        var result = SqlMappingService.match("", List.of("a"), List.of(id, new Column("name", "int", true, false, "")),
                List.of(id, name, label), "update", null);
        assertEquals(2, result.inspection().warnings().size());
        assertEquals(List.of(SqlIssue.Level.RISK, SqlIssue.Level.INFO),
                result.inspection().issues().stream().map(SqlIssue::level).toList());
        result.requireRunnable();
    }

    @Test
    void returnsPrioritizedIssuesAndRetainsPlainTextForExistingClients() {
        var result = SqlMappingService.match("", List.of("orders"),
                List.of(id, new Column("name", "int", true, false, ""), new Column("x", "int", true, false, "")),
                List.of(id, name, label), "update", List.of());
        var inspection = result.inspection();
        assertEquals(List.of(SqlIssue.Level.BLOCKING, SqlIssue.Level.RISK, SqlIssue.Level.INFO),
                inspection.issues().stream().map(SqlIssue::level).toList());
        var response = new JsonMapper().valueToTree(inspection);
        assertEquals(3, response.path("warnings").size());
        assertEquals("BLOCKING", response.at("/issues/0/level").stringValue());
        assertEquals(response.at("/warnings/0").stringValue(), response.at("/issues/0/message").stringValue());
        assertThrows(BusinessException.class, result::requireRunnable);
    }
}
