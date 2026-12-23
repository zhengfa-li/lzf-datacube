package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.entity.Alert;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.service.HistoryService;
import com.ndicsh.datax.api.service.HistoryService.FlowPage;
import com.ndicsh.datax.api.service.HistoryService.Page;
import com.ndicsh.datax.api.service.HistoryService.Query;
import com.ndicsh.datax.api.service.OperationsService.Problem;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.ndicsh.datax.api.dto.Result.ok;

/** 分页查询使用独立地址，保留原运行记录列表接口。 */
@RestController
@RequestMapping("/api")
public class HistoryController {
    private final HistoryService history;

    public HistoryController(HistoryService history) {
        this.history = history;
    }

    @GetMapping("/runs/page")
    public Result<Page<TaskRun>> runs(@ModelAttribute Query params,
                                      @RequestParam(required = false) Long taskId,
                                      @RequestParam(defaultValue = "") String status,
                                      @RequestParam(defaultValue = "") String trigger) {
        return ok(history.runs(params, taskId, status, trigger));
    }

    @GetMapping("/workflow-runs/page")
    public Result<FlowPage> workflows(@ModelAttribute Query params, @RequestParam long workflowId,
                                      @RequestParam(required = false) Long selectedId) {
        return ok(history.workflows(params, workflowId, selectedId));
    }

    @GetMapping("/operations/alerts")
    public Result<Page<Alert>> alerts(@ModelAttribute Query params, @RequestParam(defaultValue = "") String kind,
                                      @RequestParam(required = false) Boolean handled) {
        return ok(history.alerts(params, kind, handled));
    }

    @GetMapping("/operations/exceptions")
    public Result<Page<Problem>> problems(@ModelAttribute Query params, @RequestParam String month,
                                          @RequestParam(defaultValue = "") String type) {
        return ok(history.problems(params, month, type));
    }
}
