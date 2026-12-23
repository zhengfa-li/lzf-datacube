package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.ndicsh.datax.api.controller.ApiAdvice;
import com.ndicsh.datax.api.controller.HomeController;
import com.ndicsh.datax.api.dto.RunDay;
import com.ndicsh.datax.api.mapper.HomeMapper;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class HomeServiceTest {
    private final HomeMapper home = mock(HomeMapper.class);
    private final TaskRunMapper runs = mock(TaskRunMapper.class);
    private final WorkerClient worker = mock(WorkerClient.class);
    private final HomeService service = new HomeService(home, new OperationsService(runs, null, null), worker);

    @Test
    void summarySeparatesGlobalActivityFromDayCountsAndPreservesOfflineHealth() throws Exception {
        LocalDate today = LocalDate.now(SchedulingSql.ZONE);
        when(home.counts(null)).thenReturn(new HomeMapper.Counts(2, 3, 4, 5, 6));
        when(home.active(null)).thenReturn(new HomeMapper.Active(2, 3, 4, 1));
        when(runs.selectDays(null, today.minusDays(6).atStartOfDay(), today.plusDays(1).atStartOfDay()))
                .thenReturn(List.of(new RunDay(today, 355, 350, 3, 1, 1, 2)));
        when(worker.health()).thenReturn(Map.of("ready", false, "message", "执行服务离线"));
        var mvc = MockMvcBuilders.standaloneSetup(new HomeController(service, null))
                .setControllerAdvice(new ApiAdvice()).build();
        mvc.perform(get("/api/home/summary"))
                .andExpect(jsonPath("$.data.projects").value(2))
                .andExpect(jsonPath("$.data.openCount").value(6))
                .andExpect(jsonPath("$.data.running").value(2))
                .andExpect(jsonPath("$.data.queued").value(3))
                .andExpect(jsonPath("$.data.retryWait").value(4))
                .andExpect(jsonPath("$.data.unknown").value(1))
                .andExpect(jsonPath("$.data.days[0].total").value(0))
                .andExpect(jsonPath("$.data.days[6].total").value(355))
                .andExpect(jsonPath("$.data.health.ready").value(false));
    }

    @Test
    void filtersAllProjectQueriesButNotWorkerCapacity() {
        when(home.counts(2L)).thenReturn(new HomeMapper.Counts(1, 2, 3, 4, 0));
        when(home.active(2L)).thenReturn(new HomeMapper.Active(0, 0, 0, 0));
        var health = Map.of("ready", true, "running", 2, "parallelism", 3);
        when(worker.health()).thenReturn(health);
        var result = service.summary(2L);
        assertEquals(1L, result.projects());
        assertEquals(0L, result.running());
        assertEquals(health, result.health());
        assertEquals(7, result.days().size());
        assertTrue(result.days().stream().allMatch(day -> day.total() == 0));
    }

    @Test
    void rejectsInvalidScopesRatherThanReturningGlobalData() {
        assertThrows(BusinessException.class, () -> service.summary(0L));
        assertThrows(BusinessException.class, () -> service.recent(-2L));
        verifyNoInteractions(home, worker, runs);
    }

    @Test
    void currentAndRecentQueriesExcludeRemovedProjectsAndOnlyRecentRunsAreLimited() {
        var config = new MybatisConfiguration();
        config.addMapper(HomeMapper.class);
        for (String method : List.of("counts", "active", "recent")) {
            var statement = config.getMappedStatement(HomeMapper.class.getName() + "." + method);
            String sql = statement.getBoundSql(Map.of("projectId", 7L)).getSql();
            assertTrue(sql.contains("FROM t_project WHERE valid = 1 AND (? IS NULL OR id = ?)"));
            assertEquals("recent".equals(method), sql.contains("ORDER BY start_time DESC, id DESC LIMIT 10"));
            assertEquals("recent".equals(method), sql.contains("start_time"));
            assertFalse(sql.contains("SELECT *") || sql.contains(" log"));
        }
    }
}
