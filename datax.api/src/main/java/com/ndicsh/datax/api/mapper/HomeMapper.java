package com.ndicsh.datax.api.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 首页只查询有效项目。历史运行和告警仍按所属项目展示，不依赖当前任务定义。 */
public interface HomeMapper {
    String VALID_PROJECTS = "SELECT id FROM t_project WHERE valid = 1";
    String PROJECTS = VALID_PROJECTS + " AND (#{projectId} IS NULL OR id = #{projectId})";
    String SCOPE = " WHERE valid = 1 AND project_id IN (" + PROJECTS + ")";

    record Counts(long projects, long sources, long tasks, long workflows, long openCount) {
    }

    record Active(long running, long queued, long retryWait, long unknown) {
    }

    record RecentRun(long id, long projectId, String taskName, String status, String triggerType,
                     LocalDateTime startTime, LocalDateTime endTime) {
    }

    @Select("SELECT (SELECT COUNT(*) FROM (" + PROJECTS + ") p) AS projects,"
            + " (SELECT COUNT(*) FROM t_source" + SCOPE + ") AS sources,"
            + " (SELECT COUNT(*) FROM t_sync_task" + SCOPE + ") AS tasks,"
            + " (SELECT COUNT(*) FROM t_workflow" + SCOPE + ") AS workflows,"
            + " (SELECT COUNT(*) FROM t_alert" + SCOPE + " AND handled = 0) AS open_count")
    Counts counts(@Param("projectId") Long projectId);

    // 当前状态没有启动日期限制，跨日运行、重试和待核对实例不能遗漏。
    @Select("""
            SELECT COUNT(CASE WHEN status = 'RUNNING' THEN 1 END) AS running,
                   COUNT(CASE WHEN status = 'QUEUED' THEN 1 END) AS queued,
                   COUNT(CASE WHEN status = 'RETRY_WAIT' THEN 1 END) AS retry_wait,
                   COUNT(CASE WHEN status = 'UNKNOWN' THEN 1 END) AS `unknown`
            FROM t_task_run
            """ + SCOPE + " AND status IN ('RUNNING', 'QUEUED', 'RETRY_WAIT', 'UNKNOWN')")
    Active active(@Param("projectId") Long projectId);

    @Select("SELECT id, project_id, task_name, status, trigger_type, start_time, end_time FROM t_task_run"
            + SCOPE + " ORDER BY start_time DESC, id DESC LIMIT 10")
    List<RecentRun> recent(@Param("projectId") Long projectId);
}
