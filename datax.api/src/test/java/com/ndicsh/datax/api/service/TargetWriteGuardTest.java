package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.PhysicalTable;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TargetWriteGuardTest {
    private final CatalogService catalog = mock(CatalogService.class);
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final TargetWriteGuard guard = new TargetWriteGuard(catalog, runs);
    private final SyncTask orders = task(1L, 10L, "Orders");
    private final SyncTask alias = task(2L, 11L, "orders");
    private TransactionTemplate transaction;

    @BeforeEach
    void setup() throws SQLException {
        DataSource db = mock(DataSource.class);
        when(db.getConnection()).thenAnswer(call -> mock(Connection.class));
        transaction = new TransactionTemplate(new DataSourceTransactionManager(db));
        when(catalog.source(1L, 10L)).thenReturn(mysql("LOCALHOST", "Sales"));
        when(catalog.source(2L, 11L)).thenReturn(mysql("127.0.0.1", "sales"));
    }

    @Test
    void competingProjectAndSecondWorkflowNodeCannotReserveTheSameTableBeforeCommit() {
        try (var executor = new SimpleAsyncTaskExecutor("test-reserve-")) {
            transaction.executeWithoutResult(tx -> {
                assertThat(guard.tryAcquire(orders)).isNotNull();
                assertThat(guard.tryAcquire(alias)).isNull();
                assertThat(guard.tryAcquire(task(1L, 10L, "shops"))).isNotNull();
                var competing = executor.submit(() -> reserve(alias));
                assertThat(competing).succeedsWithin(5, TimeUnit.SECONDS).isEqualTo(false);
            });
        }
        assertThat(reserve(alias)).isTrue();
    }

    @Test
    void rollbackReleasesReservationAndMissingTransactionCannotLeaveOne() {
        assertThatThrownBy(() -> guard.tryAcquire(orders)).isInstanceOf(IllegalStateException.class);
        transaction.executeWithoutResult(tx -> {
            assertThat(guard.tryAcquire(orders)).isNotNull();
            tx.setRollbackOnly();
        });
        assertThat(reserve(alias)).isTrue();
    }

    @Test
    void activeRunBlocksAfterRestartUntilConfirmedOrFinished() {
        assertThat(TargetWriteGuard.OCCUPIED)
                .containsExactlyInAnyOrder("QUEUED", "RUNNING", "RETRY_WAIT", "UNKNOWN");
        var active = new PhysicalTable("MYSQL", "localhost", 3306, "SALES", "", "Orders");
        when(runs.selectOccupiedTargets(TargetWriteGuard.OCCUPIED)).thenReturn(List.of(active));
        assertThat(reserve(alias)).isFalse();
        when(catalog.source(2L, 11L)).thenReturn(mysql("127.0.0.1", "unrelated"));
        assertThat(reserve(alias)).isTrue();
        when(runs.selectOccupiedTargets(TargetWriteGuard.OCCUPIED)).thenReturn(List.of());
        assertThat(reserve(orders)).isTrue();
    }

    @Test
    void postgresKeepsCaseAndSchemaWhenComparingTwoConnections() {
        Source pg = new Source();
        pg.setDbType("POSTGRESQL");
        pg.setHost("Sales.Example");
        pg.setPort(5432);
        pg.setDatabaseName("Sales");
        pg.setSchemaName("public");
        when(catalog.source(1L, 10L)).thenReturn(pg);
        var active = new PhysicalTable("POSTGRESQL", "sales.example", 5432, "Sales", "public", "Orders");
        when(runs.selectOccupiedTargets(TargetWriteGuard.OCCUPIED)).thenReturn(List.of(active));
        assertThat(reserve(orders)).isFalse();
        assertThat(reserve(task(1L, 10L, "orders"))).isTrue();
        pg.setSchemaName("Public");
        assertThat(reserve(orders)).isTrue();
    }

    private boolean reserve(SyncTask task) {
        return Boolean.TRUE.equals(transaction.execute(tx -> guard.tryAcquire(task) != null));
    }

    private static SyncTask task(long projectId, long targetId, String table) {
        var task = new SyncTask();
        task.setProjectId(projectId);
        task.setTargetId(targetId);
        task.setTargetTable(table);
        return task;
    }

    private static Source mysql(String host, String database) {
        var source = new Source();
        source.setDbType("MYSQL");
        source.setHost(host);
        source.setPort(3306);
        source.setDatabaseName(database);
        return source;
    }
}
