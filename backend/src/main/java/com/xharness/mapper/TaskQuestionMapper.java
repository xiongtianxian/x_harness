package com.xharness.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xharness.entity.TaskQuestion;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface TaskQuestionMapper extends BaseMapper<TaskQuestion> {

    /** 会话下所有未决问题：进页面时一次拉取，保证刷新/断线可恢复 */
    @Select("SELECT q.* FROM task_question q JOIN ai_task t ON t.id = q.task_id "
            + "WHERE t.session_id = #{sessionId} AND q.status = 'PENDING' ORDER BY q.id")
    List<TaskQuestion> pendingBySession(@Param("sessionId") Long sessionId);
}
