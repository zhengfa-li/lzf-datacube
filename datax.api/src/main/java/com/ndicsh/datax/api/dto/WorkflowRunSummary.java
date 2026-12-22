package com.ndicsh.datax.api.dto;

import java.time.LocalDateTime;

/** 工作流列表只需要最近一次运行的状态和开始时间，无需加载整幅画布。 */
public record WorkflowRunSummary(Long workflowId, String status, LocalDateTime startTime) {
}
