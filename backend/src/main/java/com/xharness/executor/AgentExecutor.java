package com.xharness.executor;

import com.xharness.entity.AiTask;

/**
 * Agent 执行抽象：屏蔽底层执行引擎（Orca / 本机 CLI / 远端服务 / 桩）差异。
 * 通过 harness.executor.mode 在 orca（默认）/ cli / http / stub 之间切换。
 * <p>
 * 注意层次：本接口只负责「一个角色的一次执行」，多智能体的顺序、上下文传递与合并
 * 都在 TaskDispatcher 里，不在任何执行器实现里。
 */
public interface AgentExecutor {

    /**
     * 执行任务，返回产出物摘要（commit/MR/文档路径等）。
     * 日志通过 ctx.log 实时回调；ctx.cancelled 置位后应尽快终止。
     */
    String execute(ExecutionContext ctx) throws Exception;

    /** 旧签名兼容：无 Agent 配置时用最简上下文执行 */
    default String execute(AiTask task, String workDir, String prompt,
                           ExecutionContext.LogConsumer log) throws Exception {
        return execute(ExecutionContext.builder()
                .task(task)
                .workDir(workDir)
                .prompt(prompt)
                .log(log)
                .build());
    }
}
