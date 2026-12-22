package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;

/** 预检与派发共用同一套外部依赖判断，实际派发时重新检查。 */
@Slf4j
@Component
@RequiredArgsConstructor
class WorkflowUpstream {
    private final WorkflowService service;
    private final TaskRunMapper taskRuns;
    private final QualityService quality;

    String issue(Node node, long projectId, LocalDate businessDate) {
        var external = node.external();
        try {
            if (ready(node, projectId, businessDate)) {
                return null;
            }
        } catch (BusinessException e) {
            log.warn("项目 {} 外部上游 {} 无法核实产出版本、地址或质量结果", projectId, external.taskId());
            return "外部上游 #" + external.taskId() + " 未就绪，" + e.getMessage();
        }
        String window = "SAME_DAY".equals(external.policy()) ? "业务日 " + businessDate
                : "最近 " + external.hours() + " 小时（不含补数据）";
        return "外部上游 #" + external.taskId() + " 未就绪，" + window + " 无符合条件的有效产出";
    }

    private boolean ready(Node node, long projectId, LocalDate businessDate) {
        var external = node.external();
        LocalDateTime now = LocalDateTime.now();
        var query = lambdaQuery(TaskRun.class).select(TaskRun::getId, TaskRun::getConfigVersion,
                        TaskRun::getTriggerType, TaskRun::getQualitySnapshot, TaskRun::getStatus, TaskRun::getStartTime)
                .eq(TaskRun::getProjectId, projectId).eq(TaskRun::getTaskId, external.taskId())
                .eq(TaskRun::getStatus, "SUCCEEDED").gt(TaskRun::getReadCount, 0).gt(TaskRun::getWriteCount, 0)
                .le(TaskRun::getEndTime, now);
        if ("SAME_DAY".equals(external.policy())) {
            query.eq(TaskRun::getBusinessDate, businessDate);
        } else {
            query.isNull(TaskRun::getBackfillId).ge(TaskRun::getEndTime, now.minusHours(external.hours()));
        }
        TaskRun output = taskRuns.selectOne(query.orderByDesc(TaskRun::getEndTime, TaskRun::getId).last("LIMIT 1"));
        if (output == null) {
            return false;
        }
        return service.matchesUpstream(node, output.getConfigVersion())
                && quality.upstreamReady(output, external.taskId());
    }
}
