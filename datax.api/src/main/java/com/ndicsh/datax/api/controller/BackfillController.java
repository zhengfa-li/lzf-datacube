package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.service.BackfillService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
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

@RestController
@RequestMapping("/api")
public class BackfillController {
    private final BackfillService service;

    public BackfillController(BackfillService service) {
        this.service = service;
    }

    public record Range(@NotNull LocalDate startDate, @NotNull LocalDate endDate) {
    }

    @PostMapping("/tasks/{id}/backfills")
    public Result<Backfill> task(@PathVariable long id, @Valid @RequestBody Range range) {
        return ok(service.submit(id, false, range.startDate(), range.endDate()));
    }

    @PostMapping("/workflows/{id}/backfills")
    public Result<Backfill> workflow(@PathVariable long id, @Valid @RequestBody Range range) {
        return ok(service.submit(id, true, range.startDate(), range.endDate()));
    }

    @GetMapping("/backfills")
    public Result<List<Backfill>> list(@RequestParam long projectId, @RequestParam(required = false) Long taskId,
                                       @RequestParam(required = false) Long workflowId) {
        return ok(service.list(projectId, taskId, workflowId));
    }

    @PostMapping("/backfills/{id}/resume")
    public Result<Backfill> resume(@PathVariable long id) {
        return ok(service.resume(id));
    }

    @PostMapping("/backfills/{id}/recheck")
    public Result<Backfill> recheck(@PathVariable long id) {
        return ok(service.recheck(id));
    }

    @PutMapping("/backfills/{id}/cancellation")
    public Result<Backfill> cancel(@PathVariable long id) {
        return ok(service.cancel(id));
    }
}
