package com.ndicsh.datax.api.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ndicsh.datax.api.dto.TaskRunSummary;
import com.ndicsh.datax.api.entity.TaskRun;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 同步任务运行记录。 */
public interface TaskRunMapper extends BaseMapper<TaskRun> {
    /** 逐任务取最近一次运行，避免全项目的历史条数限制导致任务状态缺失。 */
    @Select("""
            SELECT r.id, r.task_id, r.status, r.start_time, latest.last_success_time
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
}
