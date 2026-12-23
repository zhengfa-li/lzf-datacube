package com.ndicsh.datax.api.mapper;

import com.ndicsh.datax.api.service.OperationsService.Problem;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 任务和工作流统一排序后再分页，避免两类实例分别截断导致结果漏行。 */
public interface FailureMapper {
    record Filter(long projectId, LocalDateTime start, LocalDateTime end, String type, String pattern) {
    }

    String FAILURES = """
            FROM (
                SELECT 'TASK' AS object_type, task_id AS object_id, id AS run_id, task_name AS name,
                       status, message, start_time
                FROM t_task_run
                WHERE project_id = #{f.projectId} AND valid = 1 AND status IN ('FAILED', 'UNKNOWN')
                  AND start_time >= #{f.start} AND start_time < #{f.end}
                UNION ALL
                SELECT 'WORKFLOW', workflow_id, id, workflow_name, status, message, start_time
                FROM t_workflow_run
                WHERE project_id = #{f.projectId} AND valid = 1 AND status = 'FAILED'
                  AND start_time >= #{f.start} AND start_time < #{f.end}
            ) failures
            WHERE (#{f.type} IS NULL OR object_type = #{f.type})
              AND (#{f.pattern} IS NULL OR name LIKE #{f.pattern} ESCAPE '!'
                   OR message LIKE #{f.pattern} ESCAPE '!' OR run_id LIKE #{f.pattern} ESCAPE '!')
            """;

    @Select("SELECT COUNT(*) " + FAILURES)
    long countFailures(@Param("f") Filter filter);

    @Select("SELECT object_type, object_id, run_id, name, status, message, start_time " + FAILURES + """
            ORDER BY start_time DESC, run_id DESC, object_type
            LIMIT #{offset}, #{size}
            """)
    List<Problem> failures(@Param("f") Filter filter, @Param("offset") long offset, @Param("size") int size);
}
