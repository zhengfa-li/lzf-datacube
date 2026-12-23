package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.dto.WorkflowGraph.Input;
import com.ndicsh.datax.api.dto.WorkflowRunSummary;
import com.ndicsh.datax.api.entity.Workflow;
import com.ndicsh.datax.api.entity.WorkflowRun;
import com.ndicsh.datax.api.service.WorkflowPreflight;
import com.ndicsh.datax.api.service.WorkflowService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.ndicsh.datax.api.dto.Result.ok;

/** 管理工作流定义、运行和历史快照。 */
@RestController
@RequestMapping("/api")
public class WorkflowController {
    private final WorkflowService service;
    private final WorkflowPreflight preflight;

    public WorkflowController(WorkflowService service, WorkflowPreflight preflight) {
        this.service = service;
        this.preflight = preflight;
    }

    @GetMapping("/workflows")
    public Result<List<Workflow>> list(@RequestParam long projectId) {
        return ok(service.list(projectId));
    }

    @GetMapping("/workflows/{id}")
    public Result<Workflow> find(@PathVariable long id) {
        return ok(service.find(id));
    }

    @PostMapping("/workflows")
    public Result<Workflow> create(@Valid @RequestBody Input input) {
        return ok(service.saveDefinition(null, input));
    }

    @PutMapping("/workflows/{id}")
    public Result<Workflow> update(@PathVariable long id, @Valid @RequestBody Input input) {
        return ok(service.saveDefinition(id, input));
    }

    @DeleteMapping("/workflows/{id}")
    public Result<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ok(null);
    }

    @GetMapping("/workflows/{id}/preflight")
    public Result<WorkflowPreflight.Report> check(@PathVariable long id) {
        return ok(preflight.check(id));
    }

    @PostMapping("/workflows/{id}/runs")
    public Result<WorkflowRun> start(@PathVariable long id) {
        return ok(service.start(id, false));
    }

    @GetMapping("/workflow-runs")
    public Result<List<WorkflowRun>> history(@RequestParam long projectId,
                                             @RequestParam(required = false) Long workflowId) {
        return ok(service.history(projectId, workflowId));
    }

    @GetMapping("/workflow-runs/latest")
    public Result<List<WorkflowRunSummary>> latest(@RequestParam long projectId) {
        return ok(service.latest(projectId));
    }

    @GetMapping("/workflow-runs/{id}")
    public Result<WorkflowRun> instance(@PathVariable long id) {
        return ok(service.instance(id));
    }

    @PostMapping("/workflow-runs/{id}/resume")
    public Result<WorkflowRun> resume(@PathVariable long id) {
        return ok(service.resume(id));
    }

    @PostMapping("/workflow-runs/{id}/recheck")
    public Result<WorkflowRun> recheck(@PathVariable long id) {
        return ok(service.recheck(id));
    }

    @PutMapping("/workflow-runs/{id}/cancellation")
    public Result<WorkflowRun> cancel(@PathVariable long id) {
        return ok(service.cancel(id));
    }
}
