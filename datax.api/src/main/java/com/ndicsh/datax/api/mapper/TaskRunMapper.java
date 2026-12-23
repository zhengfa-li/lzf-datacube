package com.ndicsh.datax.api.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ndicsh.datax.api.dto.PhysicalTable;
import com.ndicsh.datax.api.dto.RunDay;
import com.ndicsh.datax.api.dto.TaskRunSummary;
import com.ndicsh.datax.api.entity.TaskRun;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/** 同步任务运行记录。 */
public interface TaskRunMapper extends BaseMapper<TaskRun> {
    /** 按实际目标跨项目检查，避免同一事务中多次预留命中旧的会话缓存。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            <script>
            SELECT s.db_type, s.host, s.port, s.database_name, s.schema_name, t.target_table AS table_name
            FROM t_task_run r
            JOIN t_sync_task t ON t.id = r.task_id AND t.valid = 1
            JOIN t_source s ON s.id = t.target_id AND s.valid = 1
            WHERE r.valid = 1 AND (r.quality_deadline IS NOT NULL OR r.status IN
            <foreach collection="statuses" item="status" open="(" separator="," close=")">#{status}</foreach>)
            </script>
            """)
    List<PhysicalTable> selectOccupiedTargets(@Param("statuses") Set<String> statuses);

    /** 逐任务取最近一次运行，避免全项目的历史条数限制导致任务状态缺失。 */
    @Select("""
            SELECT r.id, r.task_id, r.status, r.start_time, latest.last_success_time,
                   r.attempt, r.next_retry_time, (r.quality_deadline IS NOT NULL) AS quality_pending
            FROM t_task_run r
            JOIN (
                SELECT MAX(id) AS latest_id,
                       MAX(CASE WHEN status = 'SUCCEEDED' THEN end_time END) AS last_success_time
                FROM t_task_run
                WHERE project_id = #{projectId} AND valid = 1
                GROUP BY task_id
            ) latest ON latest.latest_id = r.id
            JOIN t_sync_task t ON t.id = r.task_id AND t.project_id = r.project_id AND t.valid = 1
            ORDER BY r.id DESC
            """)
    List<TaskRunSummary> selectLatestByProject(@Param("projectId") long projectId);

    @Select("""
            SELECT DATE(start_time) AS date, COUNT(*) AS total,
                   SUM(status = 'SUCCEEDED') AS succeeded, SUM(status = 'FAILED') AS failed,
                   SUM(status = 'CANCELLED') AS cancelled,
                   SUM(status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED')) AS running,
                   COALESCE(AVG(CASE WHEN status IN ('SUCCEEDED', 'FAILED') AND end_time >= start_time
                                     THEN TIMESTAMPDIFF(MICROSECOND, start_time, end_time) END) / 1000000, 0)
                       AS average_seconds
            FROM t_task_run
            WHERE project_id IN (SELECT id FROM t_project WHERE valid = 1 AND (#{projectId} IS NULL OR id = #{projectId}))
              AND valid = 1 AND start_time >= #{start} AND start_time < #{end}
            GROUP BY DATE(start_time)
            """)
    List<RunDay> selectDays(@Param("projectId") Long projectId, @Param("start") LocalDateTime start,
                            @Param("end") LocalDateTime end);

    /** 仅定位重启前丢失了自动检测的实例，不重做已有检测、人工复检或已告警的实例。 */
    @Select("""
            SELECT r.id, r.project_id, r.task_id, r.task_name, r.target_key, r.quality_deadline
            FROM t_task_run r
            JOIN t_sync_task t ON t.id = r.task_id AND t.valid = 1
            WHERE r.id > #{after} AND r.valid = 1 AND r.status = 'SUCCEEDED' AND r.end_time < #{before}
              AND (r.quality_deadline IS NOT NULL OR JSON_LENGTH(r.quality_snapshot, '$.rules') > 0)
              AND NOT EXISTS (SELECT 1 FROM t_quality_result q WHERE q.valid = 1 AND q.run_id = r.id)
              AND NOT EXISTS (SELECT 1 FROM t_quality_result q WHERE q.valid = 1 AND q.recheck_of_run_id = r.id)
              AND NOT EXISTS (SELECT 1 FROM t_alert a WHERE a.valid = 1 AND a.kind = 'QUALITY'
                              AND a.object_type = 'TASK' AND a.run_id = r.id)
            ORDER BY r.id LIMIT 20
            """)
    List<TaskRun> selectMissingQuality(@Param("after") long after, @Param("before") LocalDateTime before);

    /** 项目删除不会撤销实际写入，补检判断必须包含已逻辑删除的运行记录。 */
    @Select("""
            SELECT EXISTS(SELECT 1 FROM t_task_run WHERE id > #{id}
                AND (target_key = #{key} OR task_id = #{taskId} OR target_key IS NULL))
            """)
    boolean hasNewerWrite(@Param("id") long id, @Param("taskId") long taskId, @Param("key") String key);
}
