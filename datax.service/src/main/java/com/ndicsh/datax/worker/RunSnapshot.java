package com.ndicsh.datax.worker;

/** 返回给 API 的实例快照，只包含脱敏后的阶段日志与统计数据。 */
public record RunSnapshot(long id, Status status, String log, long readCount,
                          long writeCount, long errorCount, String message) {

    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED
    }
}
