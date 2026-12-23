package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Backfill;
import com.ndicsh.datax.api.mapper.BackfillMapper;
import org.springframework.stereotype.Component;

import java.util.Set;

import static com.baomidou.mybatisplus.core.toolkit.Wrappers.lambdaQuery;

/** 任务号前后均保存逗号，避免 1 匹配 11。仅查询活动批次。 */
@Component
class BackfillGuard {
    static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING", "CANCELLING");
    private final BackfillMapper batches;

    public BackfillGuard(BackfillMapper batches) {
        this.batches = batches;
    }

    boolean usesTask(long id, Long own) {
        return batches.exists(lambdaQuery(Backfill.class).in(Backfill::getStatus, ACTIVE)
                .ne(own != null, Backfill::getId, own).like(Backfill::getTaskIds, "," + id + ","));
    }

    boolean continued(long batchId) {
        return batches.exists(lambdaQuery(Backfill.class).eq(Backfill::getResumeOfId, batchId));
    }

    boolean usesWorkflow(long id) {
        return batches.exists(lambdaQuery(Backfill.class).in(Backfill::getStatus, ACTIVE)
                .eq(Backfill::getWorkflowId, id));
    }
}
