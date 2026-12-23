package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.service.BatchService;
import com.ndicsh.datax.api.service.SchemaCheckService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 批量生成任务与单任务结构对比。 */
@RestController
@RequestMapping("/api/tasks")
public class BatchController {
    private final BatchService batch;

    public BatchController(BatchService batch) {
        this.batch = batch;
    }

    @PostMapping("/batch/preview")
    public Result<BatchService.Result> preview(@Valid @RequestBody BatchService.Input input) {
        return Result.ok(batch.preview(input));
    }

    @PostMapping("/batch/confirm")
    public Result<BatchService.Result> confirm(@Valid @RequestBody BatchService.Input input) {
        return Result.ok(batch.confirm(input));
    }

    @GetMapping("/{id}/schema-check")
    public Result<SchemaCheckService.Check> check(@PathVariable long id) {
        return Result.ok(batch.check(id));
    }

    @PostMapping("/{id}/schema-baseline")
    public Result<SchemaCheckService.Check> baseline(@PathVariable long id) {
        return Result.ok(batch.baseline(id));
    }
}
