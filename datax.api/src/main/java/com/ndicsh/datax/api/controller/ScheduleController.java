package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.service.ScheduleService;
import com.ndicsh.datax.api.service.ScheduleService.Batch;
import com.ndicsh.datax.api.service.ScheduleService.Firing;
import com.ndicsh.datax.api.service.ScheduleService.Outcome;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.ndicsh.datax.api.dto.Result.ok;

@RestController
@RequestMapping("/api")
public class ScheduleController {
    private final ScheduleService schedules;

    public ScheduleController(ScheduleService schedules) {
        this.schedules = schedules;
    }

    @GetMapping("/schedules/preview")
    public Result<List<Firing>> preview(@RequestParam @Size(max = 100) String cron) {
        return ok(schedules.preview(cron));
    }

    @PutMapping("/tasks/schedules")
    public Result<List<Outcome>> change(@Valid @RequestBody Batch batch) {
        return ok(schedules.change(batch));
    }
}
