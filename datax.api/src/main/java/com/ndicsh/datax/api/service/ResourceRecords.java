package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.ConfigVersion;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.mapper.AlertMapper;
import com.ndicsh.datax.api.mapper.ConfigVersionMapper;
import com.ndicsh.datax.api.mapper.QualityResultMapper;
import com.ndicsh.datax.api.mapper.QualityRuleMapper;
import org.springframework.stereotype.Component;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;

/** 删除定义时仅停用所属规则。删除整个项目时再一并逻辑删除历史记录。 */
@Component
class ResourceRecords {
    private final ConfigVersionMapper versions;
    private final QualityRuleMapper rules;
    private final QualityResultMapper results;
    private final AlertMapper alerts;

    public ResourceRecords(ConfigVersionMapper versions, QualityRuleMapper rules, QualityResultMapper results,
                           AlertMapper alerts) {
        this.versions = versions;
        this.rules = rules;
        this.results = results;
        this.alerts = alerts;
    }

    void remove(long project, String type, Long id) {
        if (type == null && id == null) {
            versions.delete(lambdaQuery(ConfigVersion.class).eq(ConfigVersion::getProjectId, project));
            alerts.delete(lambdaQuery(Alert.class).eq(Alert::getProjectId, project));
            results.delete(lambdaQuery(QualityResult.class).eq(QualityResult::getProjectId, project));
            rules.delete(lambdaQuery(QualityRule.class).eq(QualityRule::getProjectId, project));
        } else if ("TASK".equals(type) && id != null) {
            rules.delete(lambdaQuery(QualityRule.class).eq(QualityRule::getProjectId, project)
                    .eq(QualityRule::getTaskId, id));
        }
    }
}
