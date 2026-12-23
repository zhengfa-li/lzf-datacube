package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.RunDay;
import com.ndicsh.datax.api.mapper.HomeMapper;
import com.ndicsh.datax.api.mapper.HomeMapper.RecentRun;
import org.springframework.stereotype.Service;

import java.util.List;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 首页可以不选项目。执行器状态是全局信息，不写入项目告警。 */
@Service
public class HomeService {
    private final HomeMapper home;
    private final OperationsService operations;
    private final WorkerClient worker;

    public HomeService(HomeMapper home, OperationsService operations, WorkerClient worker) {
        this.home = home;
        this.operations = operations;
        this.worker = worker;
    }

    public record Summary(long projects, long sources, long tasks, long workflows, long openCount,
                          long running, long queued, long retryWait, long unknown, List<RunDay> days, Object health) {
    }

    public Summary summary(Long projectId) {
        require(projectId == null || projectId > 0, "项目编号无效");
        var counts = home.counts(projectId);
        var active = home.active(projectId);
        return new Summary(counts.projects(), counts.sources(), counts.tasks(), counts.workflows(), counts.openCount(),
                active.running(), active.queued(), active.retryWait(), active.unknown(), operations.trends(projectId),
                worker.health());
    }

    public List<RecentRun> recent(Long projectId) {
        require(projectId == null || projectId > 0, "项目编号无效");
        return home.recent(projectId);
    }
}
