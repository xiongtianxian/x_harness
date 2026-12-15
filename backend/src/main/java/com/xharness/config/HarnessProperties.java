package com.xharness.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "harness")
public class HarnessProperties {
    /** 中心机工作区根目录 */
    private String workspaceRoot = "D:/harness-workspaces";
    /** 派单轮询间隔(ms) */
    private long dispatchIntervalMs = 2000;
    /** 密钥库目录 */
    private String keystoreDir = "D:/harness-keystore";
    /** 技能落盘目录：启用技能的智能体执行时，把 SKILL.md 同步到这里（Orca 原生识别） */
    private String skillsDir = System.getProperty("user.home") + "/.orca/skills";

    /** Agent 执行器配置 */
    private Executor executor = new Executor();
    /** 执行中途提问（ask_user）配置 */
    private Ask ask = new Ask();
    /** 平台对外访问地址，用于拼接内置 MCP 的 SSE 端点 */
    private String publicBaseUrl = "http://localhost:8080";
    /** GitLab 实例地址，个人中心保存 GitLab 账号时用于连通性检测 */
    private String gitlabBaseUrl = "http://172.16.10.175";
    /** 项目文档目录：任务产出的设计/决策文档统一归档到这里（文档即上下文） */
    private String docDir = "docs/";
    /** 任务临时记忆默认保留天数 */
    private int taskMemoryTtlDays = 30;
    /** 聊天附件存储根目录（与工作区分离，执行任务时再复制进 worktree） */
    private String fileDir = "D:/harness-files";
    /** 模型上下文窗口（token），用于上下文用量面板的占比估算 */
    private long contextWindowTokens = 128000;
    /** 管理员登录名列表（管理员可访问全部项目与配置） */
    private java.util.List<String> adminUsernames = new java.util.ArrayList<>(java.util.List.of("admin"));

    @Data
    public static class Jwt {
        private String secret;
        private long expirationMs;
    }

    /** 执行面配置：orca(真实执行，默认) / stub(桩，离线自测) / cli(本机 Agent CLI) / http(远端服务) */
    @Data
    public static class Executor {        /** orca（默认） / stub / cli / http */
        private String mode = "orca";
        /** 单任务执行超时(秒) */
        private long timeoutSec = 3600;
        /**
         * CLI 命令模板，占位符：{cli} {model} {prompt} {workdir} {mcp}
         * 例："{cli} -p {prompt} --model {model}"，未配置时用 {cli} + stdin 传 prompt
         */
        private String cliTemplate = "";
        /** orca 可执行文件路径，留空则用 PATH 中的 orca */
        private String orcaBin = "orca";
        /** orca launch -a 参数：底层 Code Agent（orca/codex/claude-code/qwen-code...） */
        private String orcaAgent = "orca";
        /** HTTP 模式：Orca Remote Server 基础地址 */
        private String httpUrl = "http://127.0.0.1:8000";
        /** HTTP 模式：执行端点路径 */
        private String httpPath = "/api/tasks/execute";
        /** HTTP 模式：鉴权 token（可留空） */
        private String httpToken = "";
    }

    /** 执行中途提问：Agent 不确定时让用户选择方案 */
    @Data
    public static class Ask {
        /** 是否允许 Agent 调用 ask_user 提问 */
        private boolean enabled = true;
        /** 单次等待用户作答的上限（秒），超时后让模型按最佳判断继续 */
        private long timeoutSec = 1800;
    }

    /** 技能注入策略：控制提示词里放多少技能说明，避免全量描述无谓消耗 token */
    @Data
    public static class Skills {
        /**
         * smart（默认）：按任务语义挑出相关技能给简述，其余只列名字；
         * index：全部只列名字，任何技能说明都不注入；
         * all：旧行为，全部技能带描述注入（回滚用）
         */
        private String injectMode = "smart";
        /** smart 模式下最多注入几个相关技能的说明 */
        private int topK = 3;
    }

    /** 相同问题复用：问题高度相似且代码未变化时，直接复用上次结论，不再调用模型 */
    @Data
    public static class Reuse {
        private boolean enabled = true;
        /** 任务描述相似度阈值（0~1），越高越严格 */
        private double similarity = 0.9;
        /** 只复用最近多少分钟内完成的任务 */
        private long windowMinutes = 1440;
        /**
         * 是否要求代码自上次任务后没有变化。
         * true（默认，保守）：有变化就重新执行，避免给过期结论；
         * false：只要问题相似且在上次时间窗口内就复用，结果里会标注未校验代码变化。
         */
        private boolean requireCodeUnchanged = true;
    }

    /** 技能注入策略 */
    private Skills skills = new Skills();
    /** 相同问题复用策略 */
    private Reuse reuse = new Reuse();
}
