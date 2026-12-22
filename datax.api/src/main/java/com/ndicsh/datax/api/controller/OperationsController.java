package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.service.AlertService;
import com.ndicsh.datax.api.service.OperationsService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.ndicsh.datax.api.dto.Result.ok;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class OperationsController {
    private final OperationsService operations;
    private final AlertService alerts;

    @GetMapping("/operations")
    public Result<OperationsService.Report> report(@RequestParam long projectId, @RequestParam String month,
                                                   @RequestParam(defaultValue = "false") boolean summary) {
        return ok(operations.report(projectId, month, summary));
    }

    @PutMapping("/alerts/{id}/handling")
    public Result<Alert> handle(@PathVariable long id, @RequestParam long projectId) {
        return ok(alerts.handle(projectId, id));
    }
}
