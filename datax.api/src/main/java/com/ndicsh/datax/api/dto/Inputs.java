package com.ndicsh.datax.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 写入白名单。请求无法设置审计列、运行状态或逻辑删除标志。 */
public final class Inputs {
    private Inputs() {
    }

    private static final String IDENTIFIER = "[A-Za-z0-9_]{1,64}";
    private static final String HOST = "[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?";

    public record ProjectInput(@NotBlank @Size(max = 80) String name,
                               @Size(max = 500) String description) {
    }

    public record SourceInput(@NotNull @Positive Long projectId, @NotBlank @Size(max = 80) String name,
                              @NotBlank @Pattern(regexp = HOST) String host, @NotNull @Min(1) @Max(65535) Integer port,
                              @NotBlank @Pattern(regexp = IDENTIFIER) String databaseName,
                              @Pattern(regexp = "MYSQL|POSTGRESQL") String dbType,
                              @Pattern(regexp = "[A-Za-z0-9_]{0,63}") String schemaName,
                              @NotBlank @Size(max = 80) String username, @Size(max = 256) String password,
                              @Size(max = 500) String description,
                              List<@NotNull @Valid WatermarkChoice> watermarkChoices) {
        public SourceInput {
            watermarkChoices = watermarkChoices == null ? List.of() : watermarkChoices;
        }

        @Override
        public String toString() {
            return "SourceInput[projectId=" + projectId + ", dbType=" + dbType + "]";
        }
    }

    public record WatermarkChoice(@NotNull @Positive Long taskId, @NotBlank @Size(max = 32) String expectedWatermark,
                                  @NotNull @Pattern(regexp = "KEEP|RESET") String watermarkAction,
                                  @Size(max = 32) String watermark) {
    }

    public record LayerInput(@NotNull @Positive Long projectId, @NotBlank @Size(max = 80) String name,
                             @NotBlank @Pattern(regexp = "[a-zA-Z][a-zA-Z0-9_]{0,31}") String code,
                             @NotNull @Min(0) @Max(99999) Integer sortOrder, @Size(max = 500) String description) {
    }

    public record AssetInput(@NotNull @Positive Long projectId, @NotBlank @Size(max = 80) String name,
                             @NotNull @Positive Long sourceId, @NotNull @Positive Long layerId,
                             @NotBlank @Pattern(regexp = IDENTIFIER) String tableName,
                             @Size(max = 500) String description) {
    }

    public record Mapping(@NotBlank @Size(max = 256) String source,
                          @NotNull @Size(max = 64) String target) {
    }

    public record SqlInput(@NotNull @Positive Long projectId, @NotNull @Positive Long sourceId,
                           @NotBlank @Size(max = 16000) String querySql,
                           @NotNull @Positive Long targetId, @NotBlank @Pattern(regexp = IDENTIFIER) String targetTable,
                           @NotNull @Pattern(regexp = "insert|update") String writeMode,
                           @Size(max = 1024) List<@NotNull @Valid Mapping> mappings) {
    }

    public record TaskInput(@NotNull @Positive Long projectId, @NotBlank @Size(max = 80) String name,
                            @NotNull @Positive Long sourceId, @Size(max = 64) String sourceTable,
                            @NotNull @Positive Long targetId,
                            @NotBlank @Pattern(regexp = IDENTIFIER) String targetTable,
                            @Pattern(regexp = "FIELD|SQL") String mappingMode, @Size(max = 16000) String querySql,
                            @Size(max = 1024) List<@NotNull @Valid Mapping> mappings,
                            @NotNull @Pattern(regexp = "FULL|INCREMENTAL|TIME") String syncMode,
                            @Size(max = 64) String watermarkColumn, @Size(max = 32) String watermark,
                            @Size(max = 32) String expectedWatermark,
                            @NotNull @Pattern(regexp = "insert|update") String writeMode,
                            @NotNull @Min(1) @Max(8) Integer channel,
                            @NotNull @Min(30) @Max(86400) Integer timeoutSeconds,
                            @Size(max = 100) String cron, @NotNull Boolean enabled,
                            @Size(max = 500) String description,
                            @Min(0) @Max(3) Integer retryCount,
                            @Min(5) @Max(3600) Integer retryIntervalSeconds,
                            @Min(0) Integer delayMinutes, @Min(0) Integer lookbackMinutes,
                            @Pattern(regexp = "KEEP|RESET") String watermarkAction,
                            @Size(max = 64) String splitPk, @Positive Integer configVersion) {
    }
}
