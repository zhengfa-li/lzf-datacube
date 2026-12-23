package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.mapper.HomeMapper.RecentRun;
import com.ndicsh.datax.api.service.HistoryService;
import com.ndicsh.datax.api.service.HistoryService.Page;
import com.ndicsh.datax.api.service.HistoryService.Query;
import com.ndicsh.datax.api.service.HomeService;
import com.ndicsh.datax.api.service.HomeService.Summary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.ndicsh.datax.api.dto.Result.ok;

@RestController
@RequestMapping("/api/home")
public class HomeController {
    private final HomeService home;
    private final HistoryService history;

    public HomeController(HomeService home, HistoryService history) {
        this.home = home;
        this.history = history;
    }

    @GetMapping("/summary")
    public Result<Summary> summary(@RequestParam(required = false) Long projectId) {
        return ok(home.summary(projectId));
    }

    @GetMapping("/runs")
    public Result<List<RecentRun>> recent(@RequestParam(required = false) Long projectId) {
        return ok(home.recent(projectId));
    }

    @GetMapping("/alerts")
    public Result<Page<Alert>> alerts(@ModelAttribute Query params, @RequestParam(defaultValue = "") String kind,
                                      @RequestParam(required = false) Boolean handled) {
        return ok(history.homeAlerts(params, kind, handled));
    }
}
