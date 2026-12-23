package com.ndicsh.datax.api.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/** 工作流和历史快照共享坐标与连线，保存定义时丢弃客户端传入的执行状态。 */
public record WorkflowGraph(List<Node> nodes, List<Edge> edges) {
    private static final int MAX_COORDINATE = 10_000;
    private static final int MAX_NODES = 64;
    private static final int MAX_EDGES = 512;

    /** 节点未配置外部上游时沿用画布提示，不增加运行时检查。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record External(@NotNull @Positive Long taskId, @NotNull @Pattern(regexp = "SAME_DAY|RECENT") String policy,
                           @Min(1) @Max(720) Integer hours, @NotNull Boolean block,
                           @Min(0) @Max(60) @JsonInclude(JsonInclude.Include.NON_DEFAULT) int waitMinutes) {
        public External(Long taskId, String policy, Integer hours, Boolean block) {
            this(taskId, policy, hours, block, 0);
        }

        /** 旧配置默认不等待，避免小数分钟被 Jackson 静默截断为 0。 */
        @JsonCreator
        static External fromJson(@JsonProperty("taskId") Long taskId, @JsonProperty("policy") String policy,
                                 @JsonProperty("hours") Integer hours, @JsonProperty("block") Boolean block,
                                 @JsonProperty("waitMinutes") BigDecimal waitMinutes) {
            return new External(taskId, policy, hours, block, waitMinutes == null ? 0 : waitMinutes.intValueExact());
        }
    }

    public record Node(@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String id,
                       @NotNull @Pattern(regexp = "START|TASK|END") String type, @Positive Long taskId,
                       @NotNull @Min(0) @Max(MAX_COORDINATE) Integer x,
                       @NotNull @Min(0) @Max(MAX_COORDINATE) Integer y,
                       String taskName, Long runId, String status, String message,
                       @JsonSetter(nulls = Nulls.AS_EMPTY)
                       @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean qualityBlocked,
                       @Valid @JsonInclude(JsonInclude.Include.NON_NULL) External external,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Long externalDeadline) {
        public Node {
            // 旧的运行快照没有阻断标记，仅识别已写入后由调度器生成的两种失败消息。
            if ("TASK".equals(type) && runId != null && "FAILED".equals(status)
                    && ("同步已写入，数据质量强规则未通过，已阻止下游执行".equals(message)
                    || "同步已写入，强规则检测结果缺失，已阻止下游执行".equals(message))) {
                qualityBlocked = true;
            }
        }

        public Node(String id, String type, Long taskId, Integer x, Integer y, String taskName,
                    Long runId, String status, String message) {
            this(id, type, taskId, x, y, taskName, runId, status, message, false, null);
        }

        public Node(String id, String type, Long taskId, Integer x, Integer y, String taskName,
                    Long runId, String status, String message, boolean qualityBlocked, External external) {
            this(id, type, taskId, x, y, taskName, runId, status, message, qualityBlocked, external, null);
        }

        /** 仅运行中的实例保存等待截止时间（毫秒），定义、版本、续跑和其他状态均不继承。 */
        public Node waitingForExternal(long deadline, String detail) {
            return new Node(id, type, taskId, x, y, taskName, null, "WAITING", detail, false, external, deadline);
        }

        public Node blocked(long run, String detail) {
            return new Node(id, type, taskId, x, y, taskName, run, "FAILED", detail, true, external);
        }

        public Node definition(String name) {
            return new Node(id, type, taskId, x, y, name, null, null, null, false, external);
        }

        public Node state(Long run, String value, String detail) {
            return new Node(id, type, taskId, x, y, taskName, run, value, detail, false, external);
        }
    }

    public record Edge(@NotBlank @Size(max = 64) String source, @NotBlank @Size(max = 64) String target) {
    }

    public record Input(@NotNull @Positive Long projectId, @NotBlank @Size(max = 80) String name,
                        @Size(max = 500) String description, @Size(max = 100) String cron, Boolean enabled,
                        @NotNull @Size(min = 3, max = MAX_NODES) List<@NotNull @Valid Node> nodes,
                        @NotNull @Size(min = 2, max = MAX_EDGES) List<@NotNull @Valid Edge> edges,
                        @Positive Integer configVersion) {
    }
}
