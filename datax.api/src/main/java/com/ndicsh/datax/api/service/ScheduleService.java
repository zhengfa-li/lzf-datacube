package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.SyncTask;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static com.ndicsh.datax.api.service.BusinessException.require;
import static com.ndicsh.datax.api.service.CatalogService.checkProject;
import static com.ndicsh.datax.api.service.CatalogService.text;

/** 任务和工作流共用调度预览，批量启停按任务独立校验、提交和返回结果。 */
@Service
public class ScheduleService {
    private static final Logger log = LoggerFactory.getLogger(ScheduleService.class);
    private static final int PREVIEW_COUNT = 5;
    private final TaskService tasks;
    private final VersionStore versions;

    public ScheduleService(TaskService tasks, VersionStore versions) {
        this.tasks = tasks;
        this.versions = versions;
    }

    public record Firing(LocalDateTime time, LocalDate businessDate) {
    }

    public record Item(@NotNull @Positive Long id, @NotNull @Positive Integer configVersion) {
    }

    public record Batch(@NotNull @Positive Long projectId, @NotNull Boolean enabled,
                        @NotNull @Size(min = 1, max = 50) List<@NotNull @Valid Item> items) {
    }

    public record Outcome(long id, boolean success, String message) {
    }

    public List<Firing> preview(String cron) {
        return preview(text(cron), LocalDateTime.now(SchedulingSql.ZONE));
    }

    static List<Firing> preview(String cron, LocalDateTime after) {
        List<Firing> times = new ArrayList<>(PREVIEW_COUNT);
        for (int i = 0; i < PREVIEW_COUNT; i++) {
            after = TaskService.nextTime(cron, after);
            times.add(new Firing(after, after.toLocalDate().minusDays(1)));
        }
        return times;
    }

    public List<Outcome> change(Batch batch) {
        require(batch.items().stream().map(Item::id).distinct().count() == batch.items().size(), "请勿重复选择任务");
        return batch.items().stream().map(item -> change(batch.projectId(), batch.enabled(), item)).toList();
    }

    private Outcome change(long projectId, boolean enabled, Item item) {
        long id = item.id();
        try {
            // 访问外部源时不持有项目锁，写入时在锁内再次核对版本和占用状态。
            if (enabled) {
                versions.checkEdit(new VersionStore.Key(projectId, "TASK", id), item.configVersion());
                SyncTask task = tasks.find(id);
                checkProject(projectId, task.getProjectId());
                require(!text(task.getCron()).isEmpty(), "请先填写 Cron");
                if (!Boolean.TRUE.equals(task.getEnabled())) {
                    tasks.requireRunnable(task);
                }
            }
            tasks.changeSchedule(projectId, id, item.configVersion(), enabled);
            return new Outcome(id, true, enabled ? "已启用" : "已停用");
        } catch (BusinessException ex) {
            return new Outcome(id, false, ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("任务 {} 调整调度异常 {}", id, ex.getClass().getSimpleName());
            return new Outcome(id, false, "调度调整失败，请检查任务配置和数据源后重试");
        }
    }
}
