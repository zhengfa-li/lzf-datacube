package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.service.MetadataService.SqlPreview;
import com.ndicsh.datax.api.service.SqlMappingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** 试运行仅查询源库，不创建任务或运行实例。 */
@RestController
public class SqlPreviewController {
    private final SqlMappingService sql;

    public SqlPreviewController(SqlMappingService sql) {
        this.sql = sql;
    }

    public record PreviewInput(@NotNull @Positive Long projectId, @NotNull @Positive Long sourceId,
                               @NotBlank @Size(max = 16000) String querySql, LocalDate businessDate) {
    }

    @PostMapping("/api/tasks/sql-preview")
    public Result<SqlPreview> preview(@Valid @RequestBody PreviewInput input) {
        return Result.ok(sql.preview(input.projectId(), input.sourceId(), input.querySql(), input.businessDate()));
    }
}
