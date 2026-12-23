package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Inputs.SqlInput;
import com.ndicsh.datax.api.dto.Inputs.TaskInput;
import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.dto.TaskRunSummary;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.service.JobFactory;
import com.ndicsh.datax.api.service.RunService;
import com.ndicsh.datax.api.service.SqlMappingService;
import com.ndicsh.datax.api.service.TaskRunRecheck;
import com.ndicsh.datax.api.service.TaskService;
import com.ndicsh.datax.api.service.WorkerClient;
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
import java.util.Map;

import static com.ndicsh.datax.api.dto.Result.ok;

/** 同步任务配置、预检与运行记录接口。 */
@RestController
@RequestMapping("/api")
public class TaskController {
    private final TaskService tasks;
    private final RunService runs;
    private final WorkerClient worker;
    private final JobFactory factory;
    private final SqlMappingService sql;
    private final TaskRunRecheck rechecks;

    public TaskController(TaskService tasks, RunService runs, WorkerClient worker, JobFactory factory,
                          SqlMappingService sql, TaskRunRecheck rechecks) {
        this.tasks = tasks;
        this.runs = runs;
        this.worker = worker;
        this.factory = factory;
        this.sql = sql;
        this.rechecks = rechecks;
    }

    @PostMapping("/tasks/sql-inspection")
    public Result<SqlMappingService.Inspection> inspect(@Valid @RequestBody SqlInput input) {
        return ok(sql.inspect(input));
    }

    @GetMapping("/health")
    public Result<Object> health() {
        return ok(worker.health());
    }

    @GetMapping("/tasks")
    public Result<List<SyncTask>> tasks(@RequestParam long projectId) {
        return ok(tasks.list(projectId));
    }

    @PostMapping("/tasks")
    public Result<SyncTask> create(@Valid @RequestBody TaskInput input) {
        return ok(tasks.store(null, input));
    }

    @PutMapping("/tasks/{id}")
    public Result<SyncTask> update(@PathVariable long id, @Valid @RequestBody TaskInput input) {
        return ok(tasks.store(id, input));
    }

    @DeleteMapping("/tasks/{id}")
    public Result<Void> delete(@PathVariable long id) {
        tasks.delete(id);
        return ok(null);
    }

    @GetMapping("/tasks/{id}/preview")
    public Result<Map<String, Object>> preview(@PathVariable long id) {
        return ok(factory.build(tasks.find(id), true).job());
    }

    @PostMapping("/tasks/{id}/runs")
    public Result<TaskRun> start(@PathVariable long id) {
        tasks.checkManualRun(id);
        return ok(runs.start(id, false));
    }

    @GetMapping("/runs")
    public Result<List<TaskRun>> list(@RequestParam long projectId, @RequestParam(required = false) Long taskId) {
        return ok(runs.list(projectId, taskId));
    }

    @GetMapping("/runs/latest")
    public Result<List<TaskRunSummary>> latest(@RequestParam long projectId) {
        return ok(runs.latest(projectId));
    }

    @GetMapping("/runs/{id}")
    public Result<TaskRun> run(@PathVariable long id) {
        return ok(rechecks.detail(id));
    }

    @PostMapping("/runs/{id}/recheck")
    public Result<TaskRunRecheck.Review> recheck(@PathVariable long id) {
        return ok(rechecks.recheck(id));
    }

    @PostMapping("/runs/{id}/confirm-stopped")
    public Result<TaskRun> confirmStopped(@PathVariable long id) {
        return ok(runs.confirmStopped(id));
    }

    @PutMapping("/runs/{id}/cancellation")
    public Result<TaskRun> cancel(@PathVariable long id) {
        return ok(runs.cancel(id));
    }
}
