package com.ndicsh.datax.api.dto;

/** 映射校验的严重程度与说明。阻断项禁止运行和启用调度，未参与定时调度的任务可先保存。 */
public record SqlIssue(Level level, String message) {
    public enum Level {
        BLOCKING, RISK, INFO
    }

    /** 仅用于读取升级前的旧版提示。是否允许派发以实时校验为准。 */
    public static SqlIssue legacy(String message) {
        if (message.startsWith("未映射的可选目标字段")) {
            return new SqlIssue(Level.INFO, message);
        }
        if (message.endsWith("类型不同，请确认可转换")) {
            return new SqlIssue(Level.RISK, message);
        }
        return new SqlIssue(Level.BLOCKING, message);
    }
}
