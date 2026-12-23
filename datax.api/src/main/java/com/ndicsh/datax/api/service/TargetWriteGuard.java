package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.PhysicalTable;
import com.ndicsh.datax.api.entity.SyncTask;
import com.ndicsh.datax.api.entity.TaskRun;
import com.ndicsh.datax.api.mapper.TaskRunMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;

/** 单 API 实例。事务提交前由内存占位，提交后由运行记录阻止并发写入。 */
@Component
class TargetWriteGuard {
    static final Set<String> OCCUPIED = Set.of("QUEUED", "RUNNING", "RETRY_WAIT", "UNKNOWN");
    private final Set<PhysicalTable> pending = ConcurrentHashMap.newKeySet();
    private final CatalogService catalog;
    private final TaskRunMapper runs;

    TargetWriteGuard(CatalogService catalog, TaskRunMapper runs) {
        this.catalog = catalog;
        this.runs = runs;
    }

    private PhysicalTable target(SyncTask task) {
        return PhysicalTable.of(catalog.source(task.getProjectId(), task.getTargetId()), task.getTargetTable());
    }

    boolean checking(SyncTask task) {
        return runs.exists(lambdaQuery(TaskRun.class).isNotNull(TaskRun::getQualityDeadline)
                .eq(TaskRun::getTargetKey, target(task).writeKey()));
    }

    /** 调用方已锁定任务。非阻塞占位也能拦住同一工作流事务内的并行多写。 */
    String tryAcquire(SyncTask task) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("必须在派发事务内预留目标表");
        }
        var target = target(task);
        if (!pending.add(target)) {
            return null;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                pending.remove(target);
            }
        });
        return runs.selectOccupiedTargets(OCCUPIED).contains(target) ? null : target.writeKey();
    }
}
