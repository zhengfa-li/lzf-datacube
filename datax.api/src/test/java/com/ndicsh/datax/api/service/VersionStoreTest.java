package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.WorkflowGraph;
import com.ndicsh.datax.api.entity.ConfigVersion;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.mapper.ConfigVersionMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VersionStoreTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ConfigVersionMapper mapper = mock(ConfigVersionMapper.class);
    private final VersionStore store = new VersionStore(mapper, json);
    private final ArgumentCaptor<ConfigVersion> inserted = ArgumentCaptor.forClass(ConfigVersion.class);

    @BeforeAll
    static void register() {
        new MybatisConfiguration().addMapper(ConfigVersionMapper.class);
    }

    @Test
    void firstEditKeepsLegacyTaskBeforeAndAfterWithoutRuntimeState() throws Exception {
        when(mapper.insert(any(ConfigVersion.class))).thenReturn(1);
        SyncTask before = task("旧名称");
        before.setMappingJson("ignored");
        before.setSchemaJson("discarded");
        before.setWarnings(List.of("private"));
        before.setWatermark("123456789");
        SyncTask edited = task("新名称");
        store.recordTask(before, edited, 0);
        assertThat(edited.getConfigVersion()).isEqualTo(2);
        verify(mapper, times(2)).insert(inserted.capture());
        List<ConfigVersion> rows = inserted.getAllValues();
        assertThat(rows).extracting(ConfigVersion::getVersionNo).containsExactly(1, 2);
        ConfigVersion first = rows.get(0);
        assertThat(first.getProjectId()).isEqualTo(1L);
        assertThat(first.getResourceId()).isEqualTo(4L);
        assertThat(first.getResourceType()).isEqualTo("TASK");
        assertThat(first.getConfigJson()).doesNotContain("ignored", "discarded", "private", "123456789");
        assertThat(json.writeValueAsString(first)).doesNotContain("configJson", "旧名称");
        when(mapper.selectOne(any())).thenReturn(first);
        assertThat(store.read(new VersionStore.Key(1, "TASK", 4), 1)).isEqualTo(VersionSnapshot.Task.from(before));
        assertThat(rows.get(1).getConfigJson()).contains("新名称");
    }

    @Test
    void workflowRoundTripRetainsEdgesAndCoordinatesButNeverRunDetails() {
        when(mapper.insert(any(ConfigVersion.class))).thenReturn(1);
        Workflow flow = new Workflow();
        flow.setProjectId(1L);
        flow.setId(8L);
        flow.setName("批处理");
        flow.setNodes(List.of(new WorkflowGraph.Node("task", "TASK", 4L, 2, 3,
                "旧任务名", 71L, "FAILED", "secret")));
        flow.setEdges(List.of(new WorkflowGraph.Edge("start", "task")));
        store.recordWorkflow(null, flow, 0);
        assertThat(flow.getConfigVersion()).isOne();
        verify(mapper).insert(inserted.capture());
        ConfigVersion row = inserted.getValue();
        assertThat(row.getVersionNo()).isOne();
        assertThat(row.getResourceType()).isEqualTo("WORKFLOW");
        assertThat(row.getConfigJson()).doesNotContain("旧任务名", "FAILED", "secret", "runId");
        when(mapper.selectOne(any())).thenReturn(row);
        var snapshot = (VersionSnapshot.Flow) store.read(new VersionStore.Key(1, "WORKFLOW", 8), 1);
        WorkflowGraph.Input input = snapshot.restore(1, 2);
        assertThat(input.configVersion()).isEqualTo(2);
        assertThat(input.nodes()).containsExactly(flow.getNodes().get(0).definition(null));
        assertThat(input.edges()).isEqualTo(flow.getEdges());
    }

    @Test
    void firstRunCreatesOneBaselineAndLaterRunsReferenceTheCurrentVersion() {
        when(mapper.insert(any(ConfigVersion.class))).thenReturn(1);
        var task = task("旧任务");
        assertThat(store.forRun(task)).isOne();
        ConfigVersion saved = new ConfigVersion();
        saved.setVersionNo(3);
        when(mapper.selectOne(any())).thenReturn(saved);
        assertThat(store.forRun(task)).isEqualTo(3);
        verify(mapper).insert(inserted.capture());
        assertThat(inserted.getValue().getConfigJson()).contains("旧任务").doesNotContain("watermark\"");
    }

    @Test
    void existingHistoryAppendsExactlyOneVersionEvenIfDefinitionIsUnchanged() {
        ConfigVersion existing = new ConfigVersion();
        existing.setVersionNo(7);
        when(mapper.insert(any(ConfigVersion.class))).thenReturn(1);
        when(mapper.selectOne(any())).thenReturn(existing);
        SyncTask saved = task("原任务");
        int current = store.checkEdit(new VersionStore.Key(1, "TASK", 4), 7);
        store.recordTask(task("原任务"), saved, current);
        assertThat(saved.getConfigVersion()).isEqualTo(8);
        verify(mapper).insert(inserted.capture());
        assertThat(inserted.getValue().getVersionNo()).isEqualTo(8);
    }

    @Test
    void requiresTheVersionFromTheOriginalEditorForBothTypes() {
        ConfigVersion existing = new ConfigVersion();
        existing.setVersionNo(4);
        when(mapper.selectOne(any())).thenReturn(existing);
        for (String type : List.of("TASK", "WORKFLOW")) {
            var key = new VersionStore.Key(1, type, 4);
            assertThatThrownBy(() -> store.checkEdit(key, null)).hasMessageContaining("缺少配置版本");
            assertThatThrownBy(() -> store.checkEdit(key, 3)).hasMessageContaining("已更新至 V4");
            assertThatThrownBy(() -> store.checkEdit(key, 5)).hasMessageContaining("已更新至 V4");
            assertThat(store.checkEdit(key, 4)).isEqualTo(4);
        }
    }

    @Test
    void materializingLegacyBaselineDoesNotInvalidateTheOriginalEdit() {
        var key = new VersionStore.Key(1, "TASK", 4);
        assertThat(store.checkEdit(key, 1)).isZero();
        var baseline = new ConfigVersion();
        baseline.setVersionNo(1);
        when(mapper.selectOne(any())).thenReturn(baseline);
        assertThat(store.checkEdit(key, 1)).isOne();
        assertThatThrownBy(() -> store.checkEdit(key, 0)).isInstanceOf(BusinessException.class);
    }

    @Test
    void missingAndDamagedVersionsCannotBeRestored() {
        var key = new VersionStore.Key(1, "TASK", 4);
        assertThatThrownBy(() -> store.read(key, 2)).hasMessageContaining("不存在");
        ConfigVersion broken = new ConfigVersion();
        broken.setConfigJson("{");
        when(mapper.selectOne(any())).thenReturn(broken);
        assertThatThrownBy(() -> store.read(key, 2)).hasMessageContaining("损坏");
        assertThatThrownBy(() -> new VersionStore.Key(1, "SOURCE", 4)).hasMessageContaining("不支持");
    }

    static SyncTask task(String name) {
        SyncTask row = new SyncTask();
        row.setProjectId(1L);
        row.setId(4L);
        row.setName(name);
        row.setSourceId(2L);
        row.setTargetId(3L);
        row.setSourceTable("orders");
        row.setTargetTable("ods_orders");
        row.setMappingMode("FIELD");
        row.setMappings(List.of(new Mapping("id", "id")));
        row.setSyncMode("INCREMENTAL");
        row.setWatermarkColumn("id");
        row.setWatermark("38");
        row.setWriteMode("update");
        row.setChannel(2);
        row.setTimeoutSeconds(180);
        row.setRetryCount(1);
        row.setRetryIntervalSeconds(60);
        row.setCron("0 0 8 * * *");
        row.setEnabled(true);
        return row;
    }
}
