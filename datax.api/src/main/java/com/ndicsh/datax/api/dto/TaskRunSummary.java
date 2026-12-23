package com.ndicsh.datax.api.dto;

import java.time.LocalDateTime;

/** 最新一次运行和最近成功时间分别统计，便于核实工作流外部依赖。 */
public record TaskRunSummary(Long id, Long taskId, String status, LocalDateTime startTime,
                             LocalDateTime lastSuccessTime, Integer attempt, LocalDateTime nextRetryTime,
                             Boolean qualityPending) {
}
