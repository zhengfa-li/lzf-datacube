package com.ndicsh.datax.api.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ndicsh.datax.api.dto.WorkflowRunSummary;
import com.ndicsh.datax.api.entity.WorkflowRun;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Set;

/** 工作流运行记录。 */
public interface WorkflowRunMapper extends BaseMapper<WorkflowRun> {
    /** 同一天既能单独续跑，也能随原补数批次一起从断点继续。两条路径都占用原失败实例。 */
    @Select("""
            <script>
            SELECT f.id FROM t_workflow_run f
            WHERE f.valid = 1 AND f.project_id = #{project} AND f.workflow_id = #{flow}
              AND f.status = 'FAILED' AND f.id IN
              <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
              AND (EXISTS (SELECT 1 FROM t_workflow_run r
                           WHERE r.valid = 1 AND r.project_id = f.project_id AND r.workflow_id = f.workflow_id
                             AND r.resume_of_id = f.id AND r.status != 'CANCELLED')
                OR EXISTS (SELECT 1 FROM t_backfill b
                           WHERE b.valid = 1 AND b.project_id = f.project_id AND b.workflow_id = f.workflow_id
                             AND b.resume_of_id = f.backfill_id))
            </script>
            """)
    List<Long> resumedIds(@Param("project") long project, @Param("flow") long flow, @Param("ids") Set<Long> ids);

    /** 按定义取最新有效实例，排序依据与运行历史一致。 */
    @Select("""
            SELECT r.workflow_id, r.status, r.start_time
            FROM t_workflow_run r
            JOIN (
                SELECT MAX(id) AS latest_id
                FROM t_workflow_run
                WHERE project_id = #{projectId} AND valid = 1
                GROUP BY workflow_id
            ) latest ON latest.latest_id = r.id
            JOIN t_workflow w ON w.id = r.workflow_id AND w.project_id = r.project_id AND w.valid = 1
            ORDER BY r.id DESC
            """)
    List<WorkflowRunSummary> selectLatestByProject(@Param("projectId") long projectId);
}
