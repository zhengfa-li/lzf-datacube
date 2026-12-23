package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.WorkflowGraph.Node;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;

/** 预检与派发共用同一套外部依赖判断，实际派发时重新检查。 */
@Component
class WorkflowUpstream {
    private static final Logger log = LoggerFactory.getLogger(WorkflowUpstream.class);
    private final WorkflowService service;
    private final TaskRunMapper taskRuns;
    private final QualityService quality;

    public WorkflowUpstream(WorkflowService service, TaskRunMapper taskRuns, QualityService quality) {
        this.service = service;
        this.taskRuns = taskRuns;
        this.quality = quality;
    }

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
        LocalDateTime now = LocalDateTime.now(SchedulingSql.ZONE);
        var query = lambdaQuery(TaskRun.class).select(TaskRun::getId, TaskRun::getConfigVersion,
                        TaskRun::getTriggerType, TaskRun::getQualitySnapshot, TaskRun::getStatus, TaskRun::getStartTime,
                        TaskRun::getEndTime, TaskRun::getReadCount, TaskRun::getWriteCount, TaskRun::getErrorCount)
                .eq(TaskRun::getProjectId, projectId).eq(TaskRun::getTaskId, external.taskId());
        if ("SAME_DAY".equals(external.policy())) {
            query.eq(TaskRun::getBusinessDate, businessDate);
        } else {
            query.isNull(TaskRun::getBackfillId).and(q -> q.isNull(TaskRun::getEndTime)
                    .or().ge(TaskRun::getEndTime, now.minusHours(external.hours())));
        }
        // 先按派发顺序取最新实例，不能让旧成功掩盖后续失败、排队或待核对的写入。
        TaskRun output = taskRuns.selectOne(query.orderByDesc(TaskRun::getId).last("LIMIT 1"));
        if (output == null || !"SUCCEEDED".equals(output.getStatus())
                || output.getEndTime() == null || output.getEndTime().isAfter(now)
                || output.getReadCount() == null || output.getReadCount() <= 0
                || output.getWriteCount() == null || output.getWriteCount() <= 0
                || !Long.valueOf(0).equals(output.getErrorCount())) {
            return false;
        }
        return service.matchesUpstream(node, output.getConfigVersion())
                && quality.upstreamReady(output, external.taskId());
    }
}
