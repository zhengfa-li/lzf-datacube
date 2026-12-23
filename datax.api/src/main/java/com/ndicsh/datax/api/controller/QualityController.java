package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.entity.QualityResult;
import com.ndicsh.datax.api.entity.QualityRule;
import com.ndicsh.datax.api.service.QualityService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

import static com.ndicsh.datax.api.dto.Result.ok;

/** 任务级质量规则和检测结果。 */
@RestController
@RequestMapping("/api/tasks/{taskId}/quality")
public class QualityController {
    private final QualityService quality;

    public QualityController(QualityService quality) {
        this.quality = quality;
    }

    @GetMapping
    public Result<QualityService.Overview> overview(@PathVariable long taskId) {
        return ok(quality.overview(taskId));
    }

    @PostMapping("/rules")
    public Result<QualityRule> create(@PathVariable long taskId, @Valid @RequestBody QualityService.RuleInput input) {
        return ok(quality.save(taskId, null, input));
    }

    @PutMapping("/rules/{id}")
    public Result<QualityRule> update(@PathVariable long taskId, @PathVariable long id,
                                      @Valid @RequestBody QualityService.RuleInput input) {
        return ok(quality.save(taskId, id, input));
    }

    @DeleteMapping("/rules/{id}")
    public Result<Void> delete(@PathVariable long taskId, @PathVariable long id) {
        quality.delete(taskId, id);
        return ok(null);
    }

    @PostMapping("/check")
    public Result<List<QualityResult>> check(@PathVariable long taskId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return ok(quality.check(taskId, businessDate));
    }
}
