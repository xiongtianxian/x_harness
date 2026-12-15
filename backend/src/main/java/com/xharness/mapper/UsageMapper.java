package com.xharness.mapper;

import com.xharness.dto.UsageModelRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 用量统计查询。
 * <p>
 * 归属口径：优先 <b>派单人</b>（ai_task.assigner_id），没有才回退会话主人（agent_session.person_id）。
 * 为什么不用会话主人：会话可能挂在虚拟员工名下（如「客服助手」），
 * 真正消耗额度的是发消息的那个真实用户，按派单人记才符合「我花了多少」的直觉。
 * 这个归属与 API Key 属于谁完全无关 —— 多人共用一个 Key 也能分开记。
 */
@Mapper
public interface UsageMapper {

    /** 按「人 × 模型」聚合；personId 为 null 表示全平台 */
    @Select("""
            <script>
            SELECT x.ownerId                                          AS personId,
                   COALESCE(p.name, CONCAT('用户#', x.ownerId))       AS personName,
                   x.modelKey                                         AS modelKey,
                   COALESCE(MAX(x.modelName), x.modelKey, '未知模型')  AS modelName,
                   COUNT(*)                                           AS calls,
                   SUM(x.inputTokens)                                 AS inputTokens,
                   SUM(x.outputTokens)                                AS outputTokens,
                   SUM(x.costUsd)                                     AS costUsd,
                   MAX(x.finishedAt)                                  AS lastUsedAt
            FROM (
              SELECT COALESCE(t.assigner_id, s.person_id) AS ownerId,
                     r.model_key                          AS modelKey,
                     r.model_name                         AS modelName,
                     COALESCE(r.input_tokens, 0)          AS inputTokens,
                     COALESCE(r.output_tokens, 0)         AS outputTokens,
                     COALESCE(r.cost_usd, 0)              AS costUsd,
                     r.finished_at                        AS finishedAt
              FROM task_agent_run r
              JOIN ai_task t            ON t.id = r.task_id
              LEFT JOIN agent_session s ON s.id = t.session_id
              WHERE r.status = 'DONE'
                AND (r.input_tokens IS NOT NULL OR r.output_tokens IS NOT NULL)
                <if test="personId != null"> AND COALESCE(t.assigner_id, s.person_id) = #{personId} </if>
                <if test="from != null">     AND r.finished_at &gt;= #{from} </if>
                <if test="to != null">       AND r.finished_at &lt;= #{to} </if>
            ) x
            LEFT JOIN person p ON p.id = x.ownerId
            GROUP BY x.ownerId, p.name, x.modelKey
            ORDER BY SUM(x.inputTokens + x.outputTokens) DESC
            </script>
            """)
    List<UsageModelRow> aggregate(@Param("personId") Long personId,
                                  @Param("from") LocalDateTime from,
                                  @Param("to") LocalDateTime to);

    /** 已完成但没采到用量的阶段数（历史数据），用于提示「统计不全」 */
    @Select("""
            <script>
            SELECT COUNT(*)
            FROM task_agent_run r
            JOIN ai_task t       ON t.id = r.task_id
            LEFT JOIN agent_session s ON s.id = t.session_id
            WHERE r.status = 'DONE'
              AND r.input_tokens IS NULL AND r.output_tokens IS NULL
              <if test="personId != null"> AND COALESCE(t.assigner_id, s.person_id) = #{personId} </if>
              <if test="from != null">     AND r.finished_at &gt;= #{from} </if>
              <if test="to != null">       AND r.finished_at &lt;= #{to} </if>
            </script>
            """)
    Long countUncollected(@Param("personId") Long personId,
                          @Param("from") LocalDateTime from,
                          @Param("to") LocalDateTime to);
}
