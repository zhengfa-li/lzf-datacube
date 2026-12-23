package com.ndicsh.datax.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.ConfigVersionMapper;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.assertArg;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ResourceRecordsTest {
    private final ConfigVersionMapper versions = mock(ConfigVersionMapper.class);
    private final QualityRuleMapper rules = mock(QualityRuleMapper.class);
    private final QualityResultMapper results = mock(QualityResultMapper.class);
    private final AlertMapper alerts = mock(AlertMapper.class);
    private final ResourceRecords records = new ResourceRecords(versions, rules, results, alerts);

    @BeforeAll
    static void register() {
        var configuration = new MybatisConfiguration();
        configuration.addMapper(ConfigVersionMapper.class);
        configuration.addMapper(QualityRuleMapper.class);
        configuration.addMapper(QualityResultMapper.class);
        configuration.addMapper(AlertMapper.class);
    }

    @Test
    void deletingDefinitionsPreservesHistoryAndRemovesOnlyTheTasksRules() {
        records.remove(5, "WORKFLOW", 8L);
        verifyNoInteractions(rules);
        records.remove(5, "TASK", 8L);
        verify(rules).delete(assertArg(filter -> {
            var query = (LambdaQueryWrapper<?>) filter;
            assertThat(query.getSqlSegment()).contains("project_id", "task_id");
            assertThat(query.getParamNameValuePairs().values()).containsExactlyInAnyOrder(5L, 8L);
        }));
        verifyNoInteractions(versions, results, alerts);
    }

    @Test
    void deletingProjectClearsAllItsArchivedRecords() {
        records.remove(5, null, null);
        verify(versions).delete(assertArg(filter -> checkProject((LambdaQueryWrapper<?>) filter)));
        verify(rules).delete(assertArg(filter -> checkProject((LambdaQueryWrapper<?>) filter)));
        verify(results).delete(assertArg(filter -> checkProject((LambdaQueryWrapper<?>) filter)));
        verify(alerts).delete(assertArg(filter -> checkProject((LambdaQueryWrapper<?>) filter)));
    }

    private static void checkProject(LambdaQueryWrapper<?> query) {
        assertThat(query.getSqlSegment()).contains("project_id");
        assertThat(query.getParamNameValuePairs().values()).containsExactly(5L);
    }
}
