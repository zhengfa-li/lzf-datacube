package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import com.ndicsh.datax.api.mapper.SyncTaskMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static com.ndicsh.datax.api.service.QualityCheckTest.rule;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QualityServiceTest {
    private final QualityRuleMapper rules = mock(QualityRuleMapper.class);
    private final QualityResultMapper results = mock(QualityResultMapper.class);
    private final SyncTaskMapper tasks = mock(SyncTaskMapper.class);
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final CatalogService catalog = mock(CatalogService.class);
    private final MetadataService metadata = mock(MetadataService.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final AlertService alerts = mock(AlertService.class);
    private final TaskService taskService = mock(TaskService.class);
    private final QualityService service = new QualityService(rules, results, tasks, runs, catalog,
            new QualityEvaluator(catalog, metadata, taskService), transactions, alerts, taskService, new JsonMapper());
    private final TaskRunRecheck rechecks = new TaskRunRecheck(runs, results, taskService, catalog,
            new WorkflowRecheck(taskService, runs, rules, results, service), new JsonMapper(), transactions);
    private final SyncTask task = new SyncTask();
    private final Source source = new Source();
    private final Source target = new Source();
    private final TaskRun run = new TaskRun();
    private final QualityRule count = rule(1, "ROW_COUNT", "", "GT", "0");
    private final QualityRule sum = rule(2, "SUM", "amount", "EQ", "3.35");

    @BeforeAll
    static void mappings() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(QualityRuleMapper.class);
        configuration.addMapper(TaskRunMapper.class);
        configuration.addMapper(QualityResultMapper.class);
    }

    @BeforeEach
    void data() {
        task.setId(8L);
        task.setName("订单");
        task.setProjectId(4L);
        task.setSourceId(20L);
        task.setTargetId(16L);
        task.setTargetTable("orders");
        run.setId(11L);
        run.setQualityDeadline(LocalDateTime.now(SchedulingSql.ZONE).plusSeconds(60));
        when(runs.update(any())).thenReturn(1);
        run.setTaskId(8L);
        run.setProjectId(4L);
        run.setStatus("SUCCEEDED");
        target.setDbType("MYSQL");
        target.setHost("db.example");
        target.setPort(3306);
        target.setDatabaseName("warehouse");
        source.setDbType("POSTGRESQL");
        source.setHost("orders.example");
        source.setPort(5432);
        source.setDatabaseName("store");
        source.setSchemaName("sales");
        when(catalog.source(4L, 20L)).thenReturn(source);
        when(tasks.selectById(8L)).thenReturn(task);
        when(runs.selectById(11L)).thenReturn(run);
        when(catalog.source(4L, 16L)).thenReturn(target);
        when(rules.selectList(any())).thenReturn(List.of(count, sum));
        when(results.insert(any(QualityResult.class))).thenReturn(1);
        when(metadata.columns(target, "orders")).thenReturn(List.of(
                new Column("amount", "decimal(10,2)", true, false, "")));
        when(transactions.execute(any())).thenAnswer(call -> {
            TransactionCallback<?> callback = call.getArgument(0);
            return callback.doInTransaction(null);
        });
    }

    @Test
    void deletedTaskKeepsReadOnlyQualityHistory() {
        when(tasks.selectById(8L)).thenReturn(null);
        when(results.selectList(any())).thenReturn(List.of(new QualityResult()));
        var overview = service.overview(8L);
        assertThat(overview.rules()).isEmpty();
        assertThat(overview.results()).hasSize(1);
        assertThatThrownBy(() -> service.check(8L, null)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(metadata);
    }

    @Test
    void scheduleOnlyReservesTimeForFrozenRules() {
        run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
        run.setQualityDeadline(null);
        run.setQualitySnapshot(QualitySnapshot.encode(new JsonMapper(), task, List.of(), null));
        service.schedule(run);
        assertThat(run.getQualityDeadline()).isNull();
        run.setQualitySnapshot(service.snapshot(task));
        service.schedule(run);
        assertThat(run.getQualityDeadline()).isEqualTo(run.getEndTime().plusSeconds(60));
    }

    @Test
    void pendingCheckStaysPendingUntilRecoveryCommitsItsDecision() {
        failedRun("MANUAL");
        when(results.selectList(any())).thenReturn(List.of());
        run.setTargetKey("warehouse");
        run.setQualityDeadline(run.getEndTime().plusSeconds(60));
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("PENDING");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("正在等待");
        // 若已写入异常告警并清理占用，即使同步刚结束也可直接复检。
        run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
        run.setQualityDeadline(null);
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("MISSING");
    }

    @Test
    void lateResultCannotArchiveOrAlertAfterRelease() {
        aggregate("0", "0");
        when(runs.update(any())).thenReturn(0);
        service.afterSuccess(11L);
        service.failPending(run, "超时");
        verify(results, times(0)).insert(any(QualityResult.class));
        verifyNoInteractions(alerts);
    }

    @Test
    void savesManualResultsWithoutSendingAlerts() {
        aggregate("10", "3.350");
        var checked = service.check(8L, null);
        assertThat(checked).extracting(QualityResult::getStatus).containsExactly("PASSED", "PASSED");
        assertThat(checked).extracting(QualityResult::getRunId).containsOnlyNulls();
        assertThat(checked.get(1).getActualValue()).isEqualTo("3.350");
        verify(metadata).sqlPreview(eq(target), anyString());
        verify(results, times(2)).insert(any(QualityResult.class));
        verifyNoInteractions(alerts);
    }

    @Test
    void archivesFailuresAndRaisesOnlyOneAlertPerRun() {
        aggregate("0", "0");
        when(results.exists(any())).thenReturn(false, false, true);
        service.afterSuccess(11L);
        service.afterSuccess(11L);
        ArgumentCaptor<QualityResult> capture = ArgumentCaptor.forClass(QualityResult.class);
        verify(results, times(2)).insert(capture.capture());
        assertThat(capture.getAllValues()).extracting(QualityResult::getStatus).containsOnly("FAILED");
        assertThat(capture.getAllValues()).extracting(QualityResult::getRunId).containsOnly(11L);
        verify(catalog).lockProject(4L);
        verify(alerts).raise(eq(4L), eq("QUALITY"), eq("TASK"), eq(8L), eq(11L), eq("订单"), contains("2 条"));
    }

    @Test
    void skipsUnsuccessfulRunsAndRacesWithConcurrentArchival() {
        run.setStatus("FAILED");
        service.afterSuccess(11L);
        verifyNoInteractions(results);
        run.setStatus("SUCCEEDED");
        aggregate("0", "0");
        when(results.exists(any())).thenReturn(false, true);
        service.afterSuccess(11L);
        verify(results, never()).insert(any(QualityResult.class));
        verifyNoInteractions(alerts);
    }

    @Test
    void missingFieldDoesNotPreventRemainingChecks() {
        aggregate("5");
        sum.setColumnName("gone");
        var checked = service.check(8L, null);
        assertThat(checked).extracting(QualityResult::getStatus).containsExactly("PASSED", "ERROR");
        assertThat(checked.get(1).getMessage()).contains("字段不存在");
    }

    @Test
    void unexpectedQueryErrorsAreNotExposedInRecordsOrAlerts() {
        when(metadata.sqlPreview(eq(target), anyString())).thenThrow(new IllegalStateException("hidden detail"));
        service.afterSuccess(11L);
        ArgumentCaptor<QualityResult> capture = ArgumentCaptor.forClass(QualityResult.class);
        verify(results, times(2)).insert(capture.capture());
        assertThat(capture.getAllValues()).allSatisfy(item -> {
            assertThat(item.getStatus()).isEqualTo("ERROR");
            assertThat(item.getMessage()).doesNotContain("hidden detail");
        });
        verify(alerts).raise(eq(4L), eq("QUALITY"), eq("TASK"), eq(8L), eq(11L), eq("订单"), contains("执行异常"));
    }

    @Test
    void inactiveRulesDoNotRunOrGenerateAlerts() {
        when(rules.selectList(any())).thenReturn(List.of());
        service.afterSuccess(11L);
        assertThatThrownBy(() -> service.check(8L, null)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("启用");
        verifyNoInteractions(metadata, alerts);
    }

    @Test
    void automaticChecksUseInstanceBusinessDateAndKeepStrengthOnError() {
        run.setBusinessDate(LocalDate.of(2026, 12, 7));
        count.setDateColumn("business_day");
        count.setStrongRule(true);
        when(metadata.columns(target, "orders")).thenReturn(List.of(
                new Column("business_day", "date", true, false, ""),
                new Column("amount", "decimal(10,2)", true, false, "")));
        aggregate("0", "3.35");
        service.afterSuccess(11L);
        verify(metadata).sqlPreview(eq(target), contains("2026-12-07"));
        ArgumentCaptor<QualityResult> capture = ArgumentCaptor.forClass(QualityResult.class);
        verify(results, times(2)).insert(capture.capture());
        QualityResult daily = capture.getAllValues().get(0);
        assertThat(daily.getStrongRule()).isTrue();
        assertThat(daily.getBusinessDate()).isEqualTo(run.getBusinessDate());
        assertThat(daily.getDateColumn()).isEqualTo("business_day");
        assertThat(daily.getStatus()).isEqualTo("FAILED");
        QualityResult full = capture.getAllValues().get(1);
        assertThat(full.getStrongRule()).isFalse();
        assertThat(full.getBusinessDate()).isNull();
        assertThat(full.getStatus()).isEqualTo("PASSED");
        verify(alerts).raise(eq(4L), eq("QUALITY"), eq("TASK"), eq(8L), eq(11L), eq("订单"),
                contains("强规则 #1，业务日期 2026-12-07"));
    }

    @Test
    void manualDateChecksRespectDateAndDoNotBlockOrAlert() {
        count.setDateColumn("created_at");
        count.setStrongRule(true);
        when(rules.selectList(any())).thenReturn(List.of(count));
        when(metadata.columns(target, "orders")).thenReturn(List.of(
                new Column("created_at", "datetime(6)", true, false, "")));
        aggregate("0");
        LocalDate date = LocalDate.of(2024, 2, 29);
        QualityResult result = service.check(8L, date).get(0);
        assertThat(result.getBusinessDate()).isEqualTo(date);
        assertThat(result.getRunId()).isNull();
        assertThat(result.getStatus()).isEqualTo("FAILED");
        assertThat(result.getStrongRule()).isTrue();
        verify(metadata).sqlPreview(eq(target), contains("2024-03-01"));
        assertThatThrownBy(() -> service.check(8L, LocalDate.of(9999, 1, 1)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("业务日期");
        verifyNoInteractions(alerts);
    }

    @Test
    void missingBusinessDateMustNotFallBackToFullTableOrToday() {
        count.setDateColumn("created_at");
        count.setStrongRule(true);
        when(metadata.columns(target, "orders")).thenReturn(List.of(
                new Column("created_at", "date", true, false, ""),
                new Column("amount", "decimal(10,2)", true, false, "")));
        aggregate("3.35");
        service.afterSuccess(11L);
        ArgumentCaptor<QualityResult> capture = ArgumentCaptor.forClass(QualityResult.class);
        verify(results, times(2)).insert(capture.capture());
        List<QualityResult> rows = capture.getAllValues();
        assertThat(rows).extracting(QualityResult::getStatus).containsExactly("ERROR", "PASSED");
        assertThat(rows.get(0).getMessage()).contains("业务日期");
        when(results.selectList(any())).thenReturn(rows);
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.BLOCKED);
    }

    @Test
    void gateUsesRunSnapshotsAndWaitsForAtomicArchival() {
        when(rules.exists(any())).thenReturn(true);
        when(results.selectList(any())).thenReturn(List.of());
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.PENDING);
        QualityResult weak = new QualityResult();
        weak.setStrongRule(false);
        weak.setStatus("FAILED");
        when(results.selectList(any())).thenReturn(List.of(weak));
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.PASSED);
        QualityResult strong = new QualityResult();
        strong.setStrongRule(true);
        strong.setStatus("PASSED");
        when(results.selectList(any())).thenReturn(List.of(weak, strong));
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.PASSED);
        strong.setStatus("FAILED");
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.BLOCKED);
        strong.setStatus("ERROR");
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.BLOCKED);
    }

    @Test
    void frozenChecksKeepOriginalStrengthAndThresholdAfterEditsOrRemoval() {
        count.setStrongRule(true);
        run.setQualitySnapshot(service.snapshot(task));
        count.setStrongRule(false);
        count.setThreshold("100");
        when(rules.selectList(any())).thenReturn(List.of());
        aggregate("10", "3.35");
        service.afterSuccess(11L);
        ArgumentCaptor<QualityResult> rows = ArgumentCaptor.forClass(QualityResult.class);
        verify(results, times(2)).insert(rows.capture());
        assertThat(rows.getAllValues()).extracting(QualityResult::getStatus).containsOnly("PASSED");
        assertThat(rows.getAllValues().get(0).getThreshold()).isEqualTo("0");
        assertThat(rows.getAllValues().get(0).getStrongRule()).isTrue();
        assertThat(service.frozen(task, run, true)).extracting(QualityRule::getId).containsExactly(1L);
        verify(rules).selectList(any());
    }

    @Test
    void frozenEmptySetIgnoresNewRulesAndInvalidSnapshotFailsClosed() {
        when(rules.selectList(any())).thenReturn(List.of());
        run.setQualitySnapshot(service.snapshot(task));
        count.setStrongRule(true);
        when(rules.selectList(any())).thenReturn(List.of(count));
        when(rules.exists(any())).thenReturn(true);
        service.afterSuccess(11L);
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.PASSED);
        verifyNoInteractions(results, metadata, alerts);
        run.setQualitySnapshot("{}");
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.BLOCKED);
        assertThatThrownBy(() -> service.afterSuccess(11L)).hasMessageContaining("快照");
        verify(rules).selectList(any());
    }

    @Test
    void missingStrongResultsWaitEvenIfRulesWereDeletedAndOnlyCompleteRechecksReleaseUpstream() {
        count.setStrongRule(true);
        sum.setStrongRule(true);
        run.setTriggerType("WORKFLOW");
        run.setQualitySnapshot(service.snapshot(task));
        when(rules.selectList(any())).thenReturn(List.of());
        QualityResult first = QualityCheck.snapshot(task, count, 11L, null);
        QualityResult second = QualityCheck.snapshot(task, sum, 11L, null);
        first.setStatus("PASSED");
        second.setStatus("PASSED");
        when(results.selectList(any())).thenReturn(List.of(first));
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.PENDING);
        assertThat(service.upstreamReady(run, 8L)).isFalse();
        when(results.selectList(any())).thenReturn(List.of()).thenReturn(List.of(first, second));
        assertThat(service.upstreamReady(run, 8L)).isTrue();
        second.setStatus("FAILED");
        assertThat(service.upstreamReady(run, 8L)).isFalse();
        assertThat(service.gate(run, 8L)).isEqualTo(QualityService.Gate.BLOCKED);
        verify(rules, never()).exists(any());
    }

    @Test
    void frozenStrongRuleRefusesChangedTargetOrWatermarkMapping() {
        task.setMappingMode("FIELD");
        task.setSourceTable("shop_orders");
        task.setSourceId(20L);
        task.setSyncMode("INCREMENTAL");
        task.setWatermarkColumn("order_id");
        task.setMappings(List.of(new Mapping("order_id", "id")));
        count.setStrongRule(true);
        count.setWindowed(true);
        count.setComparison("DA");
        count.setSourceTable("shop_orders");
        run.setQualitySnapshot(service.snapshot(task));
        assertThat(service.frozen(task, run, true)).extracting(QualityRule::getWindowed).containsExactly(true);
        task.setTargetTable("other_orders");
        assertThatThrownBy(() -> service.frozen(task, run, true)).hasMessageContaining("范围已改变");
        task.setTargetTable("orders");
        task.setMappings(List.of(new Mapping("order_id", "other_id")));
        assertThatThrownBy(() -> service.frozen(task, run, true)).hasMessageContaining("范围已改变");
    }

    @Test
    void oldRequestsDefaultToWeakFullTableAndDeletedDateColumnsCanBeDisabled() {
        when(rules.selectById(1L)).thenReturn(count);
        when(rules.updateById(any(QualityRule.class))).thenReturn(1);
        var input = new QualityService.RuleInput("ROW_COUNT", "", "GT", "0", true, null, null, null, null, null, null);
        service.save(8L, 1L, input);
        ArgumentCaptor<QualityRule> capture = ArgumentCaptor.forClass(QualityRule.class);
        verify(rules).updateById(capture.capture());
        assertThat(capture.getValue().getStrongRule()).isFalse();
        assertThat(capture.getValue().getDateColumn()).isEmpty();
        count.setDateColumn("removed");
        count.setStrongRule(true);
        var disabled = new QualityService.RuleInput("ROW_COUNT", "", "GT", "0", false, "removed", true, "", "", "", false);
        service.save(8L, 1L, disabled);
        verify(metadata, times(1)).columns(target, "orders");
        verify(rules, times(2)).updateById(any(QualityRule.class));
    }

    @Test
    void rejectsEditsToAnotherTasksRule() {
        count.setTaskId(9L);
        when(rules.selectById(1L)).thenReturn(count);
        var input = new QualityService.RuleInput("ROW_COUNT", "", "EQ", "1", true, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.save(8L, 1L, input))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不属于");
        verify(rules, never()).updateById(any(QualityRule.class));
    }

    @Test
    void groupsTwoDailyReconciliationsIntoOneQueryPerSide() {
        Source input = inputTable();
        target.setDbType("POSTGRESQL");
        when(metadata.columns(target, "orders")).thenReturn(List.of(
                new Column("order_count", "bigint", false, false, ""),
                new Column("amount", "numeric", false, false, ""),
                new Column("dt", "date", false, false, ""),
                new Column("valid", "boolean", false, false, "")));
        QualityRule totals = rule(3, "SUM", "order_count", "DA", "0");
        sum.setSourceColumn("paid");
        sum.setComparison("DP");
        sum.setThreshold("0.01");
        sum.setStrongRule(true);
        for (QualityRule check : List.of(totals, sum)) {
            check.setSourceTable("shop_orders");
            check.setDateColumn("dt");
            check.setSourceDateColumn("ordered_at");
        }
        when(rules.selectList(any())).thenReturn(List.of(totals, sum));
        aggregate("12", "1806.30");
        when(metadata.sqlPreview(eq(input), anyString())).thenReturn(new MetadataService.SqlPreview(
                List.of(), List.of(List.of("12", "1806.60")), false, 1));
        run.setBusinessDate(LocalDate.of(2026, 12, 13));
        service.afterSuccess(11L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(metadata).sqlPreview(eq(input), sql.capture());
        assertThat(sql.getValue()).contains("COUNT(*)", "SUM(`paid`)", "`ordered_at` >= '2026-12-13'",
                "`ordered_at` < '2026-12-14'", "`valid` = 1");
        verify(metadata).sqlPreview(eq(target), sql.capture());
        assertThat(sql.getValue()).contains("SUM(\"order_count\")", "SUM(\"amount\")", "\"valid\" IS TRUE",
                "\"dt\" >= '2026-12-13'", "\"dt\" < '2026-12-14'");
        ArgumentCaptor<QualityResult> capture = ArgumentCaptor.forClass(QualityResult.class);
        verify(results, times(2)).insert(capture.capture());
        assertThat(capture.getAllValues()).extracting(QualityResult::getStatus).containsExactly("PASSED", "FAILED");
        QualityResult failed = capture.getValue();
        assertThat(failed.getSourceId()).isEqualTo(20L);
        assertThat(failed.getSourceTable()).isEqualTo("shop_orders");
        assertThat(failed.getSourceColumn()).isEqualTo("paid");
        assertThat(failed.getSourceDateColumn()).isEqualTo("ordered_at");
        assertThat(failed.getBusinessDate()).isEqualTo(run.getBusinessDate());
        assertThat(failed.getSourceValue()).isEqualTo("1806.60");
        assertThat(failed.getActualValue()).isEqualTo("1806.30");
        assertThat(failed.getMessage()).contains("绝对差值 0.3");
        verify(alerts).raise(eq(4L), eq("QUALITY"), eq("TASK"), eq(8L), eq(11L), eq("订单"), contains("强规则 #2"));
    }

    @Test
    void blocksUnrelatedTablesAndInvalidSourceColumnsBeforeSave() {
        Source input = inputTable();
        var outside = new QualityService.RuleInput("ROW_COUNT", "", "DA", "0", true, "", true,
                "unknown", "", "", false);
        assertThatThrownBy(() -> service.save(8L, null, outside)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("任务的来源表");
        verify(metadata, never()).columns(input, "unknown");
        var wrong = new QualityService.RuleInput("SUM", "amount", "DA", "0", true, "", true,
                "shop_orders", "ordered_at", "", false);
        assertThatThrownBy(() -> service.save(8L, null, wrong)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("数值字段");
        verify(rules, never()).insert(any(QualityRule.class));
    }

    @Test
    void failingSourceDoesNotMaskTargetOnlyChecks() {
        Source input = inputTable();
        sum.setComparison("DA");
        sum.setSourceTable("shop_orders");
        sum.setSourceColumn("paid");
        when(metadata.sqlPreview(eq(input), anyString())).thenThrow(new IllegalStateException("secret"));
        aggregate("3", "30");
        var rows = service.check(8L, null);
        assertThat(rows).extracting(QualityResult::getStatus).containsExactly("PASSED", "ERROR");
        assertThat(rows.get(1).getActualValue()).isEqualTo("30");
        assertThat(rows.get(1).getMessage()).contains("来源表 shop_orders").doesNotContain("secret");
        verifyNoInteractions(alerts);
    }

    @Test
    void integerWindowKeepsExactInstanceBoundsAndIndependentWholeTableChecks() {
        Source input = windowTable("INCREMENTAL", "bigint unsigned", "bigint");
        run.setLowerBound("9007199254740993");
        run.setUpperBound("9007199254741000");
        task.setWatermark("9007199254741099");
        aggregate("3", "3.35");
        when(metadata.sqlPreview(eq(input), anyString())).thenReturn(new MetadataService.SqlPreview(
                List.of(), List.of(List.of("3")), false, 1));
        var rows = service.evaluate(task, List.of(count, sum), 11L, null, run);
        assertThat(rows).extracting(QualityResult::getStatus).containsExactly("PASSED", "PASSED");
        QualityResult item = rows.get(0);
        assertThat(item.getWindowed()).isTrue();
        assertThat(item.getWindowColumn()).isEqualTo("target_pos");
        assertThat(item.getSourceWindowColumn()).isEqualTo("pos");
        assertThat(item.getLowerBound()).isEqualTo(run.getLowerBound());
        assertThat(item.getUpperBound()).isEqualTo(run.getUpperBound());
        assertThat(rows.get(1).getLowerBound()).isNull();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(metadata).sqlPreview(eq(input), sql.capture());
        assertThat(sql.getValue()).contains("WHERE `pos` > 9007199254740993 AND `pos` <= 9007199254741000",
                "`valid` = 1").doesNotContain("CASE");
        verify(metadata).sqlPreview(eq(target), sql.capture());
        assertThat(sql.getValue()).contains("COUNT(CASE WHEN \"target_pos\" > 9007199254740993 AND "
                + "\"target_pos\" <= 9007199254741000 THEN 1 END)", "SUM(\"amount\")", "\"valid\" IS TRUE");
    }

    @Test
    void recheckUsesTimeWindowOfOriginalRunEvenIfTheTaskWatermarkMoved() {
        Source input = windowTable("TIME", "date", "timestamp without time zone");
        run.setLowerBound("2026-12-01 00:00:00");
        run.setUpperBound("2026-12-02 00:00:00");
        task.setWatermark("2026-12-10 00:00:00");
        aggregate("4");
        when(metadata.sqlPreview(eq(input), anyString())).thenReturn(new MetadataService.SqlPreview(
                List.of(), List.of(List.of("5")), false, 1));
        QualityResult result = service.evaluate(task, List.of(count), null, null, run).get(0);
        assertThat(result.getStatus()).isEqualTo("FAILED");
        assertThat(result.getRunId()).isNull();
        assertThat(result.getLowerBound()).isEqualTo(run.getLowerBound());
        verify(metadata).sqlPreview(eq(input), contains(
                "`pos` >= '2026-12-01 00:00:00' AND `pos` < '2026-12-02 00:00:00'"));
        verify(metadata).sqlPreview(eq(target), contains(
                "\"target_pos\" >= '2026-12-01 00:00:00' AND \"target_pos\" < '2026-12-02 00:00:00'"));
    }

    @Test
    void noWindowNeverFallsBackToFullTableAndManualChecksSkipOnlyWindowRules() {
        windowTable("INCREMENTAL", "int", "integer");
        aggregate("3.35");
        assertThat(service.check(8L, null)).extracting(QualityResult::getRuleId).containsExactly(2L);
        when(rules.selectList(any())).thenReturn(List.of(count));
        assertThatThrownBy(() -> service.check(8L, null)).hasMessageContaining("增量窗口");
        run.setUpperBound("100");
        for (String lower : new String[]{null, "100 OR 1=1", "101"}) {
            run.setLowerBound(lower);
            var item = service.evaluate(task, List.of(count), 11L, null, run).get(0);
            assertThat(item.getStatus()).isEqualTo("ERROR");
        }
        verify(metadata, times(1)).sqlPreview(any(), anyString());
    }

    @Test
    void rejectsAmbiguousOrLossyWatermarkMappingAtSaveAndAtRuntime() {
        Source input = windowTable("TIME", "datetime", "date");
        var rule = new QualityService.RuleInput("ROW_COUNT", "", "DA", "0", true,
                "", true, "shop_orders", "", "", true);
        assertThatThrownBy(() -> service.save(8L, null, rule)).hasMessageContaining("丢失时分秒");
        run.setLowerBound("2026-12-01 01:00:00");
        run.setUpperBound("2026-12-02 01:00:00");
        aggregate("4");
        var item = service.evaluate(task, List.of(count), 11L, null, run).get(0);
        assertThat(item.getStatus()).isEqualTo("ERROR");
        assertThat(item.getMessage()).contains("丢失时分秒");
        verify(metadata, never()).sqlPreview(eq(input), anyString());
        task.setMappings(List.of(new Mapping("pos", "target_pos"), new Mapping("pos", "other")));
        assertThatThrownBy(() -> service.save(8L, null, rule)).hasMessageContaining("一对一");
        task.setMappingMode("SQL");
        task.setMappings(List.of(new Mapping("pos", "target_pos")));
        assertThatThrownBy(() -> service.save(8L, null, rule)).hasMessageContaining("单表");
        verify(rules, never()).insert(any(QualityRule.class));
    }

    private Source windowTable(String mode, String sourceType, String targetType) {
        Source input = inputTable();
        target.setDbType("POSTGRESQL");
        task.setSourceTable("shop_orders");
        task.setSourceTables(List.of("shop_orders"));
        task.setMappingMode("FIELD");
        task.setSyncMode(mode);
        task.setWatermarkColumn("pos");
        task.setMappings(List.of(new Mapping("pos", "target_pos")));
        count.setWindowed(true);
        count.setComparison("DA");
        count.setSourceTable("shop_orders");
        when(metadata.columns(input, "shop_orders")).thenReturn(List.of(
                new Column("pos", sourceType, false, false, ""),
                new Column("valid", "int", false, false, "")));
        when(metadata.columns(target, "orders")).thenReturn(List.of(
                new Column("target_pos", targetType, false, false, ""),
                new Column("amount", "numeric", true, false, ""),
                new Column("valid", "boolean", false, false, "")));
        return input;
    }

    private Source inputTable() {
        Source input = new Source();
        input.setDbType("MYSQL");
        task.setSourceId(20L);
        task.setSourceTables(List.of("shop_customers", "shop_orders"));
        when(catalog.source(4L, 20L)).thenReturn(input);
        when(metadata.columns(input, "shop_orders")).thenReturn(List.of(
                new Column("paid", "decimal(15,2)", false, false, ""),
                new Column("ordered_at", "datetime", false, false, ""),
                new Column("valid", "int", false, false, "")));
        return input;
    }

    @Test
    void changedDatabaseRejectsRecheckAndExternalReuseEvenWithNoEnabledRules() {
        count.setStrongRule(true);
        run.setQualitySnapshot(service.snapshot(task));
        when(rules.selectList(any())).thenReturn(List.of());
        var unmonitored = service.snapshot(task);
        target.setDatabaseName("warehouse2");
        assertThatThrownBy(() -> service.frozen(task, run, true)).hasMessageContaining("数据源地址已变化");
        run.setQualitySnapshot(unmonitored);
        assertThatThrownBy(() -> service.upstreamReady(run, 8L)).hasMessageContaining("数据源地址已变化");
        target.setDatabaseName("warehouse");
        assertThat(service.upstreamReady(run, 8L)).isTrue();
        source.setSchemaName("sales2");
        assertThatThrownBy(() -> service.verifyEndpoints(task, run)).hasMessageContaining("数据源地址已变化");
        verifyNoInteractions(metadata, results);
    }

    @Test
    void changesToPasswordNameOrHostCaseDoNotInvalidateTheAddressDigest() {
        source.setSecret("hidden-source");
        target.setUsername("hidden-login");
        run.setQualitySnapshot(service.snapshot(task));
        assertThat(run.getQualitySnapshot()).contains("endpoints").doesNotContain(
                "hidden-source", "hidden-login", "orders.example", "warehouse");
        source.setSecret("replacement");
        source.setName("新名称");
        source.setHost("ORDERS.EXAMPLE");
        target.setDescription("变更说明");
        target.setLastModifiedTime(LocalDateTime.now(SchedulingSql.ZONE));
        service.verifyEndpoints(task, run);
        source.setPort(5433);
        assertThatThrownBy(() -> service.verifyEndpoints(task, run)).hasMessageContaining("数据源地址已变化");
        source.setPort(5432);
        target.setHost("other.example");
        assertThatThrownBy(() -> service.verifyEndpoints(task, run)).hasMessageContaining("数据源地址已变化");
    }

    @Test
    void oldInstancesWithoutAddressDigestRequireConnectionsToPredateExecution() {
        var started = LocalDateTime.of(2026, 12, 10, 4, 0, 0, 460_000_000);
        run.setStartTime(started);
        source.setLastModifiedTime(started.minusHours(2));
        target.setLastModifiedTime(started.minusMinutes(1));
        service.verifyEndpoints(task, run);
        run.setQualitySnapshot("""
                {"projectId":4,"taskId":8,"targetId":16,"targetTable":"orders","sourceId":20,"rules":[]}
                """);
        assertThat(service.upstreamReady(run, 8L)).isTrue();
        target.setLastModifiedTime(started.withNano(0));
        assertThatThrownBy(() -> service.upstreamReady(run, 8L)).hasMessageContaining("旧实例缺少地址摘要");
        run.setQualitySnapshot(null);
        target.setLastModifiedTime(started.plusDays(1));
        assertThatThrownBy(() -> service.verifyEndpoints(task, run)).hasMessageContaining("无法核实");
    }

    @Test
    void completedSingleTaskBackfillRecheckCanReleaseExternalDependency() {
        count.setStrongRule(true);
        run.setTriggerType("BACKFILL");
        run.setQualitySnapshot(service.snapshot(task));
        QualityResult original = QualityCheck.snapshot(task, count, 11L, null);
        original.setStatus("FAILED");
        QualityResult review = QualityCheck.snapshot(task, count, null, null);
        review.setStatus("PASSED");
        when(results.selectList(any())).thenReturn(List.of(original)).thenReturn(List.of(review));
        assertThat(service.upstreamReady(run, 8L)).isTrue();
        review.setStatus("FAILED");
        assertThat(service.upstreamReady(run, 8L)).isFalse();
    }

    private QualityResult failedRun(String trigger) {
        count.setStrongRule(true);
        run.setBusinessDate(LocalDate.of(2026, 12, 1));
        run.setTriggerType(trigger);
        run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE).minusMinutes(2));
        run.setQualityDeadline(null);
        run.setQualitySnapshot(service.snapshot(task));
        var original = QualityCheck.snapshot(task, count, 11L, run.getBusinessDate());
        original.setId(91L);
        original.setStatus("FAILED");
        when(results.selectList(any())).thenReturn(List.of(original));
        when(taskService.find(8L)).thenReturn(task);
        when(taskService.lock(8L)).thenReturn(task);
        return original;
    }

    @Test
    void deletedTaskRetainsQualityHistoryWithoutAllowingRecheck() {
        failedRun("MANUAL");
        when(taskService.find(8L)).thenThrow(new BusinessException("任务不存在或已删除"));
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("BLOCKED");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("已删除");
        verify(metadata, never()).sqlPreview(any(), anyString());
        verify(results, never()).insert(any(QualityResult.class));
    }

    @Test
    void manualRecheckOnlyReadsOriginalStrongRulesForOriginalBusinessDayAndKeepsHistory() {
        count.setDateColumn("dt");
        when(metadata.columns(target, "orders")).thenReturn(List.of(new Column("dt", "date", true, false, "")));
        QualityResult original = failedRun("MANUAL");
        count.setThreshold("500");
        when(rules.selectList(any())).thenReturn(List.of());
        aggregate("4");
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("BLOCKED");
        var review = rechecks.recheck(11L);
        assertThat(review.passed()).isTrue();
        assertThat(review.results()).hasSize(1);
        var row = review.results().get(0);
        assertThat(row.getRunId()).isNull();
        assertThat(row.getRecheckOfRunId()).isEqualTo(11L);
        assertThat(row.getThreshold()).isEqualTo("0");
        assertThat(row.getBusinessDate()).isEqualTo(run.getBusinessDate());
        verify(metadata).sqlPreview(eq(target), contains("`dt` >= '2026-12-01' AND `dt` < '2026-12-02'"));
        verify(results).insert(row);
        verify(rules).selectList(any());
        assertThat(original.getStatus()).isEqualTo("FAILED");
        assertThat(run.getStatus()).isEqualTo("SUCCEEDED");
        when(results.selectList(any())).thenReturn(List.of(row, original));
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("RECHECKED");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("仅原强规则");
        verifyNoInteractions(alerts);
    }

    @Test
    void cronRecheckArchivesFailedWindowAndLeavesAdvancedWatermarkUntouched() {
        Source input = windowTable("INCREMENTAL", "bigint", "bigint");
        input.setHost("source");
        input.setPort(3306);
        input.setDatabaseName("data");
        target.setSchemaName("public");
        run.setLowerBound("8");
        run.setUpperBound("14");
        task.setWatermark("80");
        var original = failedRun("CRON");
        aggregate("4");
        when(metadata.sqlPreview(eq(input), anyString())).thenReturn(new MetadataService.SqlPreview(
                List.of(), List.of(List.of("5")), false, 1));
        var review = rechecks.recheck(11L);
        assertThat(review.passed()).isFalse();
        var row = review.results().get(0);
        assertThat(row.getStatus()).isEqualTo("FAILED");
        assertThat(row.getRecheckOfRunId()).isEqualTo(11L);
        assertThat(row.getLowerBound()).isEqualTo("8");
        assertThat(row.getUpperBound()).isEqualTo("14");
        assertThat(task.getWatermark()).isEqualTo("80");
        verify(results).insert(row);
        when(results.selectList(any())).thenReturn(List.of(row, original));
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("RECHECK_FAILED");
        verifyNoInteractions(alerts);
    }

    @Test
    void missingAutomaticResultsWaitSixtySecondsThenAllowRecheckWithoutCurrentRules() {
        failedRun("MANUAL");
        when(results.selectList(any())).thenReturn(List.of());
        when(rules.selectList(any())).thenReturn(List.of());
        run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE));
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("PENDING");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("正在等待");
        run.setEndTime(LocalDateTime.now(SchedulingSql.ZONE).minusSeconds(61));
        run.setQualityDeadline(null);
        assertThat(rechecks.detail(11L).getQualityStatus()).isEqualTo("MISSING");
        aggregate("3");
        assertThat(rechecks.recheck(11L).passed()).isTrue();
        verify(results).insert(any(QualityResult.class));
    }

    @Test
    void ineligibleRunsNeverReadRemoteDataOrInsertResults() {
        var original = failedRun("WORKFLOW");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("手动或定时");
        run.setTriggerType("BACKFILL");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("手动或定时");
        run.setTriggerType("MANUAL");
        run.setStatus("FAILED");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("同步成功");
        run.setStatus("SUCCEEDED");
        original.setStatus("PASSED");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("仅原强规则");
        original.setStatus("FAILED");
        target.setDatabaseName("changed");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("数据源地址已变化");
        run.setQualitySnapshot(null);
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("快照");
        run.setQualitySnapshot(service.snapshot(task));
        when(taskService.busy(8L)).thenReturn(true);
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("正在运行");
        count.setStrongRule(false);
        run.setQualitySnapshot(service.snapshot(task));
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("仅原强规则");
        verifyNoInteractions(metadata);
        verify(results, never()).insert(any(QualityResult.class));
    }

    @Test
    void simultaneousRecheckRejectsStaleResultsBeforeArchive() {
        var original = failedRun("CRON");
        var concurrent = QualityCheck.snapshot(task, count, null, null);
        concurrent.setId(100L);
        concurrent.setRecheckOfRunId(11L);
        concurrent.setStatus("FAILED");
        when(results.selectList(any())).thenReturn(List.of(original)).thenReturn(List.of(concurrent, original));
        aggregate("3");
        assertThatThrownBy(() -> rechecks.recheck(11L)).hasMessageContaining("检测结果已变化");
        verify(results, never()).insert(any(QualityResult.class));
    }

    @Test
    void ordinaryExternalUpstreamNeedsAnEntirePassingGroupFromTheSameRun() {
        sum.setStrongRule(true);
        var original = failedRun("MANUAL");
        var a = QualityCheck.snapshot(task, count, null, null);
        var b = QualityCheck.snapshot(task, sum, null, null);
        a.setStatus("PASSED");
        b.setStatus("PASSED");
        for (String trigger : List.of("MANUAL", "CRON")) {
            run.setTriggerType(trigger);
            when(results.selectList(any())).thenReturn(List.of(original)).thenReturn(List.of(a));
            assertThat(service.upstreamReady(run, 8L)).isFalse();
            when(results.selectList(any())).thenReturn(List.of(original)).thenReturn(List.of(b, a));
            assertThat(service.upstreamReady(run, 8L)).isTrue();
        }
        var failure = QualityCheck.snapshot(task, sum, null, null);
        failure.setStatus("ERROR");
        assertThat(QualityService.passedRecheck(List.of(a, failure, a, b), java.util.Set.of(1L, 2L))).isFalse();
        assertThat(QualityService.passedRecheck(List.of(a, a, b), java.util.Set.of(1L, 2L))).isFalse();
    }

    private void aggregate(String... values) {
        when(metadata.sqlPreview(eq(target), anyString())).thenReturn(new MetadataService.SqlPreview(
                List.of(), List.of(List.of(values)), false, 1));
    }
}
