package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph.Edge;
import com.ndicsh.datax.api.dto.WorkflowGraph.External;
import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.entity.Source;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.ndicsh.datax.api.service.QualityCheckTest.rule;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class WorkflowPreflightTest {
    private final WorkflowService workflows = mock(WorkflowService.class);
    private final WorkflowStore store = mock(WorkflowStore.class);
    private final TaskService tasks = mock(TaskService.class);
    private final JobFactory jobs = mock(JobFactory.class);
    private final WorkflowUpstream upstream = mock(WorkflowUpstream.class);
    private final QualityService quality = mock(QualityService.class);
    private final SchemaCheckService schemas = mock(SchemaCheckService.class);
    private final SchemaCheckService.Watch watch = mock(SchemaCheckService.Watch.class);
    private final WorkflowPreflight check = new WorkflowPreflight(workflows, store, mock(BackfillGuard.class),
            tasks, jobs, upstream, schemas, quality);
    private final Workflow flow = new Workflow();
    private final SyncTask first = task(1L);
    private final SyncTask last = task(2L);

    @BeforeEach
    void prepare() {
        flow.setProjectId(5L);
        flow.setNodes(List.of(new Node("s", "START", null, 0, 0, null, null, null, null),
                new Node("b", "TASK", 2L, 2, 0, null, null, null, null),
                new Node("a", "TASK", 1L, 1, 0, null, null, null, null),
                new Node("e", "END", null, 3, 0, null, null, null, null)));
        flow.setEdges(List.of(new Edge("s", "a"), new Edge("a", "b"), new Edge("b", "e")));
        when(workflows.find(9L)).thenReturn(flow);
        when(workflows.names(5L)).thenReturn(Map.of(1L, "明细", 2L, "汇总", 3L, "外部"));
        when(tasks.find(1L)).thenReturn(first);
        when(tasks.find(2L)).thenReturn(last);
        when(schemas.watch(any())).thenReturn(watch);
        when(jobs.build(any(), eq(true), eq(watch))).thenReturn(new JobFactory.Plan(Map.of(), "99"));
    }

    @Test
    void onlyBuildsMaskedPlansInDependencyOrderForTheManualBusinessDay() {
        var report = check.check(9L);
        assertThat(report.businessDate()).isEqualTo(SchedulingSql.yesterday());
        assertThat(report.errors()).isEmpty();
        assertThat(report.nodes()).extracting(WorkflowPreflight.NodeCheck::taskName).containsExactly("明细", "汇总");
        assertThat(report.nodes()).allMatch(n -> n.errors().isEmpty() && n.warnings().isEmpty());
        assertThat(first.getBusinessDate()).isEqualTo(report.businessDate());
        assertThat(last.getBusinessDate()).isEqualTo(report.businessDate());
        assertThat(first.getBackfill()).isFalse();
        assertThat(first.getWatermark()).isEqualTo("14");
        verify(workflows).find(9L);
        verify(workflows).names(5L);
        verify(jobs).build(first, true, watch);
        verify(jobs).build(last, true, watch);
        verify(quality).enabled(1L);
        verify(quality).enabled(2L);
        verifyNoMoreInteractions(quality);
        verifyNoMoreInteractions(workflows, jobs);
    }

    @Test
    void checksDownstreamEvenWhenPreviousNodeAndWorkflowAreBlocked() {
        when(store.busy(9L)).thenReturn(true);
        when(tasks.busy(1L)).thenReturn(true);
        when(jobs.build(first, true, watch)).thenThrow(new BusinessException("连接失败"));
        when(jobs.build(last, true, watch)).thenThrow(new BusinessException("目标主键未映射"));
        var report = check.check(9L);
        assertThat(report.errors()).isNotEmpty();
        assertThat(report.nodes().get(0).errors()).containsExactly("任务正在执行、等待重试、质量检测、补数据或结果待核对", "连接失败");
        assertThat(report.nodes().get(1).errors()).containsExactly("目标主键未映射");
    }

    @Test
    void showsCurrentMappingAndSchemaRisksWithoutExposingTheJob() {
        when(jobs.build(first, true, watch)).thenReturn(new JobFactory.Plan(Map.of("hidden", "secret"), "14", "99",
                List.of("新增字段"), List.of("目标字段长度不足")));
        when(jobs.build(last, true, watch)).thenThrow(new IllegalStateException("secret"));
        var report = check.check(9L);
        assertThat(report.nodes().get(0).warnings()).containsExactly("新增字段", "目标字段长度不足");
        assertThat(report.nodes().get(0).errors()).isEmpty();
        assertThat(report.nodes().get(1).errors()).isNotEmpty();
        assertThat(report.toString()).doesNotContain("secret");
    }

    @Test
    void externalReadinessHonoursWarningAndBlockPolicies() {
        flow.setNodes(flow.getNodes().stream().map(n -> n.taskId() == null ? n
                : new Node(n.id(), "TASK", n.taskId(), n.x(), n.y(), null, null, null, null,
                false, new External(3L, "SAME_DAY", null, n.taskId() == 1L))).toList());
        when(upstream.issue(any(), eq(5L), eq(SchedulingSql.yesterday()))).thenReturn("上游未就绪");
        var nodes = check.check(9L).nodes();
        assertThat(nodes.get(0).errors()).containsExactly("上游未就绪");
        assertThat(nodes.get(1).errors()).isEmpty();
        assertThat(nodes.get(1).warnings()).containsExactly("上游未就绪");
        verify(jobs).build(first, true, watch);
        verify(jobs).build(last, true, watch);
    }

    @Test
    void deferredExternalCheckIsOnlyAPreflightWarning() {
        flow.setNodes(flow.getNodes().stream().map(n -> n.taskId() == null ? n
                : new Node(n.id(), "TASK", n.taskId(), n.x(), n.y(), null, null, null, null,
                false, new External(3L, "SAME_DAY", null, n.taskId() == 1L, 10))).toList());
        when(upstream.issue(any(), eq(5L), eq(SchedulingSql.yesterday()))).thenReturn("上游未就绪");
        var nodes = check.check(9L).nodes();
        assertThat(nodes).allMatch(n -> n.errors().isEmpty());
        assertThat(nodes.get(0).warnings()).containsExactly("上游未就绪，运行时最多等待 10 分钟，超时后阻断此分支");
        assertThat(nodes.get(1).warnings()).containsExactly("上游未就绪，运行时最多等待 10 分钟，超时后告警并继续");
    }

    @Test
    void rejectsMissingProjectBindingsAndStillInspectsOtherTasks() {
        when(workflows.names(5L)).thenReturn(Map.of(2L, "汇总"));
        var report = check.check(9L);
        assertThat(report.errors()).containsExactly("同步任务不存在或不属于当前项目");
        verify(tasks, never()).find(1L);
        verify(jobs).build(last, true, watch);
    }

    @Test
    void flagsInvalidStrongAndWeakRulesForTheSameNodeWithoutComputingAggregates() {
        var target = new SchemaCheckService.Table(new Source(), List.of(
                new Column("amount", "varchar(16)", true, false, "")));
        when(watch.target()).thenReturn(target);
        var invalidSum = rule(6, "SUM", "amount", "GT", "0");
        invalidSum.setStrongRule(true);
        var missing = rule(7, "NULL_COUNT", "dropped", "EQ", "0");
        var wrongDate = rule(8, "ROW_COUNT", "", "GT", "0");
        wrongDate.setDateColumn("amount");
        when(quality.enabled(1L)).thenReturn(List.of(invalidSum, missing, wrongDate));
        var report = check.check(9L);
        assertThat(report.nodes().get(0).errors()).containsExactly("质量强规则 #6，合计只支持数值字段");
        assertThat(report.nodes().get(0).warnings()).hasSize(2)
                .anyMatch(m -> m.contains("弱规则 #7") && m.contains("字段不存在"))
                .anyMatch(m -> m.contains("弱规则 #8") && m.contains("业务日期"));
        assertThat(report.nodes().get(1).errors()).isEmpty();
        verify(quality).enabled(1L);
        verify(quality).enabled(2L);
        verifyNoMoreInteractions(quality);
    }

    @Test
    void checksTheChosenSourceAndWindowEvenWithoutASchemaBaseline() {
        first.setSchemaJson(null);
        first.setSourceTable("orders");
        first.setMappingMode("FIELD");
        first.setSyncMode("TIME");
        first.setWatermarkColumn("ts");
        first.setMappings(List.of(new Mapping("ts", "day")));
        when(watch.target()).thenReturn(new SchemaCheckService.Table(new Source(),
                List.of(new Column("day", "date", false, false, ""))));
        when(watch.source("orders")).thenReturn(new SchemaCheckService.Table(new Source(),
                List.of(new Column("ts", "datetime", false, false, ""))));
        var window = rule(1, "ROW_COUNT", "", "DA", "0");
        window.setSourceTable("orders");
        window.setWindowed(true);
        window.setStrongRule(true);
        var missing = rule(2, "ROW_COUNT", "", "DP", "2");
        missing.setSourceTable("former_join");
        var daily = rule(3, "ROW_COUNT", "", "DA", "0");
        daily.setSourceTable("orders");
        daily.setDateColumn("day");
        daily.setSourceDateColumn("ts");
        when(quality.enabled(1L)).thenReturn(List.of(window, missing, daily));
        var node = check.check(9L).nodes().get(0);
        assertThat(node.errors()).singleElement().asString().contains("强规则 #1", "无法按实例窗口对账");
        assertThat(node.warnings()).hasSize(2).anyMatch(m -> m.contains("基线"))
                .anyMatch(m -> m.contains("弱规则 #2") && m.contains("来源表不在"));
    }

    private static SyncTask task(long id) {
        SyncTask task = new SyncTask();
        task.setId(id);
        task.setProjectId(5L);
        task.setSchemaJson("{}");
        task.setWatermark("14");
        return task;
    }
}
