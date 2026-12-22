package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.ConfigVersion;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.ConfigVersionMapper;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;

/** 与所属项目或配置在同一事务中逻辑删除，保留原有实例运行历史。 */
@Component
@RequiredArgsConstructor
class ResourceRecords {
    private final ConfigVersionMapper versions;
    private final QualityRuleMapper rules;
    private final QualityResultMapper results;
    private final AlertMapper alerts;

    void remove(long project, String type, Long id) {
        versions.delete(lambdaQuery(ConfigVersion.class).eq(ConfigVersion::getProjectId, project)
                .eq(id != null, ConfigVersion::getResourceType, type).eq(id != null, ConfigVersion::getResourceId, id));
        alerts.delete(lambdaQuery(Alert.class).eq(Alert::getProjectId, project)
                .eq(id != null, Alert::getObjectType, type).eq(id != null, Alert::getObjectId, id));
        if (id == null || "TASK".equals(type)) {
            rules.delete(lambdaQuery(QualityRule.class).eq(QualityRule::getProjectId, project)
                    .eq(id != null, QualityRule::getTaskId, id));
            results.delete(lambdaQuery(QualityResult.class).eq(QualityResult::getProjectId, project)
                    .eq(id != null, QualityResult::getTaskId, id));
        }
    }
}
