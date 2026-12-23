package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.dto.RunDay;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.service.AlertService;
import com.ndicsh.datax.api.service.OperationsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.ndicsh.datax.api.dto.Result.ok;

@RestController
@RequestMapping("/api")
public class OperationsController {
    private final OperationsService operations;
    private final AlertService alerts;

    public OperationsController(OperationsService operations, AlertService alerts) {
        this.operations = operations;
        this.alerts = alerts;
    }

    @GetMapping("/operations")
    public Result<OperationsService.Report> report(@RequestParam long projectId, @RequestParam String month,
                                                   @RequestParam(defaultValue = "false") boolean summary) {
        return ok(operations.report(projectId, month, summary));
    }

    @GetMapping("/operations/trends")
    public Result<List<RunDay>> trends(@RequestParam long projectId) {
        return ok(operations.trends(projectId));
    }

    @PutMapping("/alerts/{id}/handling")
    public Result<Alert> handle(@PathVariable long id, @RequestParam long projectId) {
        return ok(alerts.handle(projectId, id));
    }
}
