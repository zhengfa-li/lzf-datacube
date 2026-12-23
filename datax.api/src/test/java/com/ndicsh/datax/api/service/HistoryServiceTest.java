package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ndicsh.datax.api.controller.ApiAdvice;
import com.ndicsh.datax.api.controller.HistoryController;
import com.ndicsh.datax.api.controller.HomeController;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.FailureMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import com.ndicsh.datax.api.mapper.WorkflowRunMapper;
import com.ndicsh.datax.api.service.HistoryService.Query;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class HistoryServiceTest {
    private static final LocalDate DAY = LocalDate.of(2024, 2, 29);
    private static final MybatisConfiguration CONFIG = new MybatisConfiguration();
    private final TaskRunMapper tasks = mock(TaskRunMapper.class);
    private final WorkflowRunMapper flows = mock(WorkflowRunMapper.class);
    private final AlertMapper alerts = mock(AlertMapper.class);
    private final FailureMapper failures = mock(FailureMapper.class);
    private final WorkflowStore store = mock(WorkflowStore.class);
    private final TaskRunRecheck rechecks = mock(TaskRunRecheck.class);
    private final HistoryService service = new HistoryService(tasks, flows, alerts, failures, store, rechecks);

    @BeforeAll
    static void registerQueries() {
        CONFIG.addMapper(TaskRunMapper.class);
        CONFIG.addMapper(WorkflowRunMapper.class);
        CONFIG.addMapper(AlertMapper.class);
        CONFIG.addMapper(FailureMapper.class);
    }

    @Test
    void bindsHttpQueryAndRejectsUnboundedPagesBeforeDatabaseAccess() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new HistoryController(service))
                .setControllerAdvice(new ApiAdvice()).build();
        mvc.perform(get("/api/runs/page?projectId=3&size=101")).andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/api/runs/page?projectId=3&page=0")).andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/api/runs/page?projectId=3&date=2024-02-30")).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(tasks);
        mvc.perform(get("/api/runs/page?projectId=3&query=test&date=2024-02-29"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.page").value(1)).andExpect(jsonPath("$.data.rows").isEmpty());
        verify(tasks).selectCount(any());
    }

    @Test
    void taskFiltersPrecedePaginationBeyondTwoHundredAndExcludeLogs() {
        Query query = new Query(7L, 11, 20, " 50%_! ", DAY);
        when(tasks.selectCount(any())).thenAnswer(call -> {
            LambdaQueryWrapper<TaskRun> wrapper = call.getArgument(0);
            String sql = wrapper.getSqlSegment();
            assertTrue(sql.contains("project_id") && sql.contains("task_id") && sql.contains("business_date"));
            assertTrue(sql.contains("trigger_type") && sql.contains("backfill_id IS NOT NULL"));
            assertFalse(sql.contains("LIMIT"));
            var values = wrapper.getParamNameValuePairs().values();
            assertTrue(values.containsAll(List.of(7L, 2L, DAY, "FAILED", "BACKFILL", "%50!%!_!!%")));
            return 201L;
        });
        when(tasks.selectList(any())).thenAnswer(call -> {
            LambdaQueryWrapper<TaskRun> wrapper = call.getArgument(0);
            assertTrue(wrapper.getSqlSegment().replaceAll(",\\s*", ",").contains("ORDER BY id DESC LIMIT 200,20"));
            assertFalse(wrapper.getSqlSelect().contains("log"));
            return List.of(new TaskRun());
        });
        var page = service.runs(query, 2L, "FAILED", "BACKFILL");
        assertEquals(11, page.page());
        assertEquals(201, page.total());
        assertEquals(1, page.rows().size());
    }

    @Test
    void onlyHomeAlertsCanOmitProjectAndTheyExcludeArchivedProjects() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new HistoryController(service), new HomeController(null, service))
                .setControllerAdvice(new ApiAdvice()).build();
        mvc.perform(get("/api/operations/alerts")).andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/api/home/alerts?projectId=0")).andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/api/home/alerts?size=101")).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(alerts);
        when(alerts.selectCount(any())).thenAnswer(call -> {
            LambdaQueryWrapper<Alert> wrapper = call.getArgument(0);
            var sql = wrapper.getSqlSegment();
            assertTrue(sql.contains("project_id IN (SELECT id FROM t_project WHERE valid = 1)"));
            assertFalse(sql.contains("project_id ="));
            assertTrue(wrapper.getParamNameValuePairs().values().contains(false));
            return 0L;
        });
        mvc.perform(get("/api/home/alerts?handled=false"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.rows").isEmpty());
        verify(alerts).selectCount(any());
    }

    @Test
    void alertFiltersIncludePendingAndWholeDayAndAdjustVanishedLastPage() {
        when(alerts.selectCount(any())).thenReturn(100L);
        when(alerts.selectList(any())).thenAnswer(call -> {
            LambdaQueryWrapper<Alert> filter = call.getArgument(0);
            String sql = filter.getSqlSegment().replaceAll(",\\s*", ",");
            assertTrue(sql.contains("ORDER BY handled ASC,id DESC LIMIT 80,20"));
            assertTrue(sql.contains("run_id > 0"));
            assertTrue(filter.getParamNameValuePairs().values().containsAll(
                    List.of(7L, "MISSED", false, DAY.atStartOfDay(), DAY.plusDays(1).atStartOfDay(), "%订单%")));
            return List.of();
        });
        var page = service.alerts(new Query(7L, 6, 20, "订单", DAY), "MISSED", false);
        assertEquals(5, page.page());
    }

    @Test
    void mergesTasksAndFlowsBeforePaginationAndKeepsProjectAndLogicalFilters() {
        var query = new Query(3L, 6, 20, "订单", DAY);
        var filter = new FailureMapper.Filter(3L, DAY.atStartOfDay(), DAY.plusDays(1).atStartOfDay(), null, "%订单%");
        when(failures.countFailures(filter)).thenReturn(116L);
        var page = service.problems(query, "2024-02", "");
        assertEquals(116, page.total());
        verify(failures).failures(filter, 100L, 20);
        var statement = CONFIG.getMappedStatement(FailureMapper.class.getName() + ".failures");
        String sql = statement.getBoundSql(Map.of("f", filter, "offset", 100, "size", 20)).getSql();
        assertEquals(2, sql.split("project_id = \\? AND valid = 1").length - 1);
        assertTrue(sql.contains("UNION ALL") && sql.indexOf("ORDER BY") > sql.indexOf("UNION ALL"));
        assertTrue(sql.indexOf("LIMIT") > sql.indexOf("ORDER BY"));
        assertThrows(BusinessException.class, () -> service.problems(query, "2024-03", ""));
        assertThrows(BusinessException.class, () -> service.problems(query, "2024-02", "INVALID"));
    }

    @Test
    void batchResumeAlsoMakesAnOldFailedWorkflowUnavailable() {
        var statement = CONFIG.getMappedStatement(WorkflowRunMapper.class.getName() + ".resumedIds");
        String sql = statement.getBoundSql(Map.of("project", 7L, "flow", 2L, "ids", Set.of(4L))).getSql();
        assertTrue(sql.contains("b.resume_of_id = f.backfill_id") && sql.contains("r.resume_of_id = f.id"));
        assertTrue(sql.contains("b.valid = 1") && sql.contains("r.valid = 1") && sql.contains("f.valid = 1"));
        assertTrue(sql.contains("r.status != 'CANCELLED'"));
    }

    @Test
    void workflowResumeStateAndBusyFlagAreNotRestrictedToVisiblePage() {
        WorkflowRun first = new WorkflowRun();
        first.setId(4L);
        first.setStatus("FAILED");
        first.setStatus("FAILED");
        when(flows.resumedIds(7, 2, Set.of(4L))).thenReturn(List.of(4L));
        when(flows.selectCount(any())).thenReturn(101L);
        when(flows.exists(any())).thenReturn(true);
        when(flows.selectList(any())).thenReturn(List.of(first));
        var page = service.workflows(new Query(7L, 11, 10, "", null), 2, null);
        assertTrue(page.active());
        assertEquals(List.of(4L), page.resumed());
        assertEquals(11, page.page());
        verify(store).expand(first);
    }
}
