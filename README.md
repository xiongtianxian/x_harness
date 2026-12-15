# X-Harness

多人协作 AI 开发平台。把 LLM Agent 安全地接进真实代码仓库，带执行隔离、记忆召回和循环收敛。

## 核心特点

- **多引擎执行**：Orca / CLI / HTTP / Stub 四种模式，底层 Code Agent 可切 orca / codex / claude-code / qwen-code
- **MCP 工具桥接**：内置 MySQL 查询、记忆搜索、文档检索、项目地图、表结构查询 5 个只读工具，通过 SSE 注入 Agent
- **智能记忆召回**：三层链路 — 词法+实体别名打分 → 工具下发 → 循环预算收敛，避免每次全量扫仓
- **Git Worktree 隔离**：每个任务拉独立 worktree，完成后自动 merge 并推送，脏任务直接丢弃
- **项目契约驱动**：Markdown 契约文件即上下文，实体/接口/约束自动注入提示词
- **循环防护**：工具调用预算 + 重复检测 + 停滞判定，触顶自动收敛输出

## 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Java 21 · Spring Boot 3.3.5 · MyBatis-Plus 3.5.9 · MySQL · JJWT · Lombok · Hutool |
| 前端 | Vue 3 · TypeScript · Element Plus · Pinia · Vite |
| 执行器 | Orca CLI（JSON 事件流） |

## 目录结构

```
backend/     Spring Boot 控制面（API + 执行调度 + MCP Server）
frontend/    Vue 3 管理台
docs/        设计文档
```

## 快速启动

前置：MySQL 8+、JDK 21、Node 18+、Orca CLI

```bash
# 1. 建库（执行 backend/src/main/resources/db/ 下 migration-v*.sql）
# 2. 改 application.yml 里的 DB 连接、JWT secret、orca-bin 路径

# 3. 后端（端口 1989，context-path /api）
cd backend
mvn spring-boot:run

# 4. 前端（端口 5173，代理到 1989）
cd frontend
npm install && npm run dev
```

## 关键配置

```yaml
harness.executor.mode: orca        # 切换执行器
harness.recall.strong-threshold: 0.55  # 记忆召回档位
harness.loop.max-turns: 14         # Agent 最大回合数
harness.public-base-url: http://localhost:1989  # 必须与 server.port 一致
```

## 架构速览

```
Browser → Vue 3 Admin
              ↓ (REST + SSE)
     Spring Boot Control Plane
              ↓ (child process, JSON stream)
          Orca Agent Runtime
              ↓ (MCP over SSE)
        X-Harness MCP Server
          ├── MySQL 表查询
          ├── 项目经验卡召回
          ├── 契约文档检索
          └── 项目地图 / 表结构
```
