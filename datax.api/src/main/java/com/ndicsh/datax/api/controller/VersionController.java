package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.service.VersionService;
import com.ndicsh.datax.api.service.VersionStore;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 配置版本查询、比较与恢复。 */
@RestController
@RequestMapping("/api/versions")
public class VersionController {
    private final VersionService service;

    public VersionController(VersionService service) {
        this.service = service;
    }

    @GetMapping
    public Result<List<VersionStore.Summary>> history(@RequestParam long projectId, @RequestParam String type,
                                                       @RequestParam long resourceId) {
        return Result.ok(service.history(new VersionStore.Key(projectId, type, resourceId)));
    }

    @GetMapping("/diff")
    public Result<List<VersionService.Field>> diff(@RequestParam long projectId, @RequestParam String type,
                                                   @RequestParam long resourceId, @RequestParam int from,
                                                   @RequestParam int to) {
        return Result.ok(service.diff(new VersionStore.Key(projectId, type, resourceId), from, to));
    }

    @PostMapping("/rollback")
    public Result<Integer> rollback(@Valid @RequestBody VersionService.Rollback input) {
        return Result.ok(service.rollback(input));
    }
}
