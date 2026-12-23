package com.ndicsh.datax.worker;

/** 返回给 API 的实例快照，只包含脱敏后的阶段日志与统计数据。 */
public record RunSnapshot(long id, Status status, String log, long readCount,
                          long writeCount, long errorCount, String message, ErrorCode errorCode) {

    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED
    }

    /** 仅失败时返回。API 可据此决定是否安全重试，诊断文案仅供展示。 */
    public enum ErrorCode {
        TIMEOUT, CONNECTION, AUTHENTICATION, CONSTRAINT, CONFIGURATION, DIRTY_DATA, ENGINE_FAILURE
    }
}
