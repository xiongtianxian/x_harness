# 设计中台：任务执行中途「AI 提问 → 用户选择」能力

> 状态：已实施（方案 A 主链路；等待真实任务端到端验证）
> 目标版本：x-harness
> 关联能力：任务级确认、只读策略、调用链可见（已完成）

## 1. 背景与目标

### 1.1 背景

当前任务执行链路是**单向**的：用户提交任务 → `TaskDispatcher` 派发 → `OrcaAgentExecutor` 以
`orca launch -p` 非交互模式拉起底层 Code Agent → 平台只消费 stdout 的 stream-json 事件。

结果是：当 Agent 遇到需求歧义、或存在多个合理方案时，只能**自行假设**继续执行，用户只能等任务跑完
再返工。Trae 这类产品在关键节点会停下来让用户选择，这正是当前缺失的能力。

### 1.2 目标

1. Agent 执行中途可以主动向用户提问，并把 2~5 个候选方案作为选项呈现。
2. **同一个任务、同一轮执行**内等待并接收用户选择，选择后继续执行，不重开进程。
3. 页面刷新、SSE 断线不丢失未决问题；超时/取消有明确兜底，任务不会永久卡死。
4. 对现有调度模型（一人 × 一项目 × 一分支、会话内串行）零侵入。

### 1.3 非目标（本期不做）

- 多人投票 / 多人会签。
- 工具级危险操作审批（如 rm、git push 的人工放行）——P2 迭代，见第 7 章。
- 跨任务、跨会话的问答路由。
- 改造为 ACP 长连接会话（远期方案 C）。

## 2. 现状分析（关键代码位置）

| 环节 | 位置 | 现状 |
|---|---|---|
| 派发 | `scheduler/TaskDispatcher.launch()` | 轮询 QUEUED → claim RUNNING → 逐智能体执行 |
| 执行 | `executor/OrcaAgentExecutor.execute()` | `ProcessBuilder(orca launch -p --output stream-json)`，stdin 立即关闭 |
| 事件 | `OrcaAgentExecutor.stream()/handleEvent()` | 只读 stdout：init/text/result/工具事件 |
| 超时 | `OrcaAgentExecutor` 主循环 | `deadline = now + timeoutSec(3600)`，到期强杀进程 |
| MCP | `mcp/McpController.rpc()` | 同步处理 JSON-RPC；`handleOne` 返回 Map |
| MCP 工具 | `mcp/McpServerService.tools()` | `db_mcp_enabled != 1` 时返回空列表（**需解耦**） |
| 实时通道 | `monitor/SseService` | 事件：log / trace / status，按 taskId 广播 |
| 前端 | `views/Tasks.vue` | EventSource 订阅 `/api/tasks/{id}/logs/stream` |

**结论**：缺的不是调度能力，而是一条「Agent → 用户 → Agent」的双向通道，以及一个可持久化的
「问题」实体。

## 3. 方案总览

| 方案 | 原理 | 定位 |
|---|---|---|
| A. 内置 `ask_user` MCP 工具 + 异步挂起 | Agent 调工具即挂起，用户页面选完后工具返回，模型同轮继续 | **主方案** |
| B. 两阶段 WAITING + `orca launch -c` 续跑 | Agent 提问后结束本轮，任务转 WAITING，回答后用 continue 续跑 | A 的兜底 |
| C. 平台作为 ACP 客户端 | 长连接会话、事件级交互 | 远期，配合工具级审批 |

**决策**：先按 A 实施；A 的核心风险（MCP 工具长挂起是否被 Orca/mcp-remote 超时打断）先用 spike 验证，
不通过则切 B。

## 4. 方案 A 详细设计

### 4.1 交互时序

```
用户           前端               后端                         Orca(底层 Agent)
 │  发送任务     │                  │                              │
 │─────────────▶│ POST /tasks      │                              │
 │              │─────────────────▶│ Dispatch → launch()          │
 │              │                  │──── orca launch -p ─────────▶│
 │              │                  │                              │
 │              │                  │◀── tools/call: ask_user ─────│  (模型不确定，主动提问)
 │              │                  │ 1. 建 task_question(PENDING)  │
 │              │◀─ SSE question ──│ 2. CompletableFuture 挂起     │
 │  看到卡片     │                  │    (DeferredResult 异步，不占线程)│
 │  点选项       │                  │                              │
 │─────────────▶│ POST .../answer  │                              │
 │              │─────────────────▶│ 3. 唤醒 future，写回答案       │
 │              │◀ SSE answered ──│──── tool result ────────────▶│
 │              │                  │                              │ 带答案继续执行
 │              │                  │◀── ... (text/tool/result) ───│
 │              │                  │──── DONE ───────────────────▶│
```

### 4.2 数据模型

```sql
CREATE TABLE IF NOT EXISTS task_question (
  id            BIGINT PRIMARY KEY AUTO_INCREMENT,
  task_id       BIGINT NOT NULL,
  project_id    BIGINT NOT NULL,
  agent_id      BIGINT,
  agent_name    VARCHAR(64),
  question      TEXT NOT NULL,
  options_json  TEXT NOT NULL COMMENT '字符串数组 JSON',
  recommended   INT COMMENT '推荐项下标，从 0 开始',
  status        VARCHAR(16) NOT NULL DEFAULT 'PENDING'
                COMMENT 'PENDING/ANSWERED/EXPIRED/CANCELLED',
  answer_index  INT,
  answer_text   TEXT,
  asked_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  answered_at   DATETIME,
  KEY idx_q_task (task_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务执行中的待确认问题';
```

落库原因：页面刷新 / SSE 断线 / 多端同时打开时都能恢复未决问题；同时保留审计轨迹。

### 4.3 接口设计

#### 4.3.1 MCP 工具契约（Agent 可见）

```json
{
  "name": "ask_user",
  "description": "当需求存在歧义、或存在多个合理方案且选择会显著影响结果时，停下来让用户选择。能自行判断的细节不要打扰用户。",
  "inputSchema": {
    "type": "object",
    "properties": {
      "question":    { "type": "string", "description": "一句话说清要决策什么" },
      "options":     { "type": "array", "items": { "type": "string" }, "minItems": 2, "maxItems": 5 },
      "recommended": { "type": "integer", "description": "推荐项下标，从 0 开始" }
    },
    "required": ["question", "options"]
  }
}
```

工具返回（MCP content.text）按分支：

| 场景 | 返回文本 |
|---|---|
| 用户选了某项 | `用户选择了第 2 项：<选项文本>。请按此继续，不要重复提问。` |
| 用户自由输入 | `用户补充说明：<文本>。请据此继续。` |
| 超时 | `用户未在 600 秒内响应。请按你判断的最优方案继续，并在最终结论中注明该假设。` |
| 任务取消 | `任务已被用户取消，不要继续执行。` |

#### 4.3.2 前端接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/tasks/{taskId}/questions` | 某任务的问题列表（含已答，用于恢复） |
| GET | `/sessions/{sessionId}/pending-questions` | 会话下所有 PENDING 问题（进页面一次拉取） |
| POST | `/tasks/{taskId}/questions/{qid}/answer` | body：`{"optionIndex": 1}` 或 `{"text": "..."}` |

权限：`access.requireProject(task.projectId)`；回答人默认不限项目成员（与发任务一致），
如需收紧可限定为任务发起人。

#### 4.3.3 SSE 事件

```
event: question
data: {"id":12,"taskId":28,"question":"...","options":["A","B"],"recommended":0,"askedAt":"..."}

event: question_answered
data: {"id":12,"taskId":28,"status":"ANSWERED","answerIndex":1,"answerText":"B"}
```

前端 `ensureStream()` 里追加这两个监听；`question_answered` 到达后把卡片切为只读态。

### 4.4 后端模块设计

#### 新增 `service/QuestionService.java`

```java
/** 向用户提问并挂起等待；超时/取消都会返回可继续执行的兜底文本 */
public AskResult ask(Long projectId, Long taskId, Long agentId, String agentName,
                     String question, List<String> options, Integer recommended);

/** 用户作答；返回 false 表示问题已失效（超时/已答/任务已取消） */
public boolean answer(Long taskId, Long qid, Long personId, Integer optionIndex, String text);

public List<TaskQuestion> listByTask(Long taskId);
public List<TaskQuestion> pendingBySession(Long sessionId);
/** 任务终态/取消时统一收尾，防止 future 泄漏 */
public void cancelByTask(Long taskId, String reason);
/** 该任务累计等待时长，供执行器延长 deadline */
public long waitedMillis(Long taskId);
```

内部结构：

- `ConcurrentHashMap<Long, Pending>`：key = questionId，`Pending` 持有 `CompletableFuture<AskResult>` 与元数据。
- 超时：`ScheduledExecutorService` 每条问题注册一次延时任务（`harness.ask.timeout-sec`）。
- 累计等待：`ConcurrentHashMap<Long, AtomicLong>`，key = taskId；`ask()` 结束时累加，任务终态清理。
- 兼容性：方法级 `@Transactional` 只包 DB 写入，不包等待。

#### 修改 `mcp/McpController.java`

- `tools/list`：追加 `ask_user`。
- `tools/call`：`name=ask_user` 时返回 `DeferredResult`（Spring MVC 异步），`DeferredResult` 在
  `QuestionService.ask()` 完成时 `setResult(...)`，并设 `onTimeout` 兜底。
- `handleOne` 返回值从 `Object` 泛化为 `Object`，`rpc()` 判断：

```java
Object resp = handleOne(...);
if (resp instanceof DeferredResult<?> dr) return dr;   // 异步
if (resp == null) return ResponseEntity.accepted().build();
return ResponseEntity.ok(resp);
```

- `tools()` 开关解耦：`ask_user` 不受 `db_mcp_enabled` 影响，SQL 工具仍受控。

#### 修改 `mcp/McpServerService.java`

```java
public List<Map<String,Object>> tools(Long projectId) {
    List<Map<String,Object>> tools = new ArrayList<>();
    tools.add(askUserTool());                 // 始终可用
    if (dbEnabled(projectId)) { /* query / execute / list_tables */ }
    return tools;
}
```

#### 修改 `executor/OrcaAgentExecutor.java`

- 超时核算（主循环处）：

```java
long waited = questionService.waitedMillis(task.getId());
if (System.currentTimeMillis() > deadline + waited) { /* 超时处理 */ }
```

- `finally` 里调用 `questionService.cancelByTask(taskId, "任务结束")`，清理残留未决问题。

> 说明：`ask_user` 调用期间 Orca 子进程阻塞在 MCP 请求上，stdout 空闲，读线程不受影响。

#### 修改 `scheduler/TaskDispatcher.java`

- `finish()` 中追加 `questionService.cancelByTask(taskId, status)`。
- 提出问题时可复用 `NotificationService.notify(assignerId, "TASK_ASK", ...)` 推一条站内提醒（可选）。

### 4.5 前端设计（`views/Tasks.vue`）

状态：

```ts
/** taskId -> 该任务的待确认问题 */
const questions = ref<Record<number, any[]>>({})
```

交互：

- 消息内渲染「待确认」卡片：问题文本（**纯文本插值，禁止 v-html**）+ 选项按钮（推荐项带标记）
  + 自由输入框 + 提交。
- 已回答：卡片变只读「你选择了：B」，附回答时间。
- 会话初始化时 `GET /sessions/{id}/pending-questions` 恢复；SSE 实时补推。
- 会话侧栏：有未决问题的会话显示橙色圆点（复用现有 dot 样式）。

### 4.6 提示词改造（`TaskService.buildPrompt`）

在「任务要求」前追加固定段落：

```
【先问再做】遇到需求歧义、多个合理方案且选择影响较大时，必须调用 ask_user 工具让用户选择，
不要自行假设。能自行判断的细节不要打扰用户；提问时给出 2~5 个可执行选项并标注你的推荐。
```

### 4.7 权限与安全

- 回答接口校验：任务存在 → 项目可见性 `access.requireProject` → 问题属于该任务。
- 问题/选项文本来自模型输出，前端**必须**用文本插值渲染，禁止 HTML 注入。
- `ask_user` 工具仅平台内置 MCP 暴露，URL 已带 `taskId/actorId/token`，沿用现有鉴权链路。
- 限流：同一任务同时最多 1 个 PENDING 问题（后来的直接返回「上一个问题尚未答复」），避免刷屏。

### 4.8 配置项

```yaml
harness:
  ask:
    enabled: true          # 总开关，关闭后 tools/list 不暴露 ask_user
    timeout-sec: 600       # 单次等待上限，超时让模型按最佳判断继续
```

## 5. 方案 B（兜底设计）

触发条件：spike 证明 MCP 长挂起会被 Orca/mcp-remote 打断。

- **任务状态机**：新增 `WAITING`。关键改动：`TaskDispatcher.dispatch()` 的串行判断从
  `status = RUNNING` 改为 `status IN (RUNNING, WAITING)`，否则等待期间会派发下一条任务。
- **执行流程**：`ask_user` 工具立即返回「已登记问题，请结束本轮等待用户答复」；模型结束本轮后，
  执行器不提交、不置 DONE，而是置 `WAITING`。
- **回答后续跑**：用户作答 → 新建一条「续跑任务」（隐藏或标记 `CONTINUATION`），prompt 携带
  「你上一轮的问题与用户答复」，执行器用 `orca launch -c`（继续上次会话）恢复上下文。
- **提交时机**：只在续跑任务最终 DONE 时 `commitAndPush`，避免半成品进分支。
- **代价**：多一次进程启动（几秒）；对话里需要合并/隐藏续跑消息；状态机与调度判断要改，风险高于方案 A。

## 6. 影响评估

| 维度 | 影响 | 说明 |
|---|---|---|
| 调度与串行 | 无（方案 A） | 任务保持 RUNNING，天然阻塞同会话 |
| Git / worktree | 无 | 等待期间不提交，跑完照旧 commit |
| 任务状态机 | 无（方案 A） | 不新增状态 |
| 数据模型 | +1 表 | `task_question` |
| 线程模型 | 低 | `DeferredResult` 异步挂起，不占 Tomcat 线程；等待期无轮询开销 |
| SSE 协议 | +2 事件 | 向后兼容，旧前端忽略未知事件 |
| MCP 网关 | 中 | 异步返回改造 + tools 开关解耦 |
| 可观测性 | 增强 | 问题与回答入库，可审计 |
| 部署 | 无变化 | 无新增依赖、无外部服务 |

## 7. P2 展望：工具级审批

- 目标：对齐 Trae「手动审批 / 自动审批 / 完全访问」，拦截高危命令（`rm`、`git push`、写工作目录外）。
- 技术路径 1：Orca hooks（`orca hook add PreToolUse ... --matcher "Bash|Write"`），hook 脚本回调平台
  审批接口并阻塞等待；风险是 hook 阻塞语义与超时行为需实测。
- 技术路径 2：`orca acp` 客户端化，用 ACP 的 `session/request_permission` 原生承载审批。
- 与本期 `ask_user` 共享同一套「问题/回答」基础设施，可复用卡片 UI。

## 8. Spike 与验收清单

### 8.1 Spike（半天，先做）

1. 在 `tools()` 临时加 `debug_sleep(seconds)` 工具（仅本地验证，不入库）。
2. 让 Agent 调用 `debug_sleep(120)`，观察：
   - Orca 进程是否在 60s / 120s 处断开；
   - `mcp-remote` 是否报超时；
   - 工具返回后模型是否继续本轮。
3. 记录结论：能撑 ≥ 超时配置（600s）→ 走 A；否则走 B。

### 8.2 验收用例

| # | 场景 | 预期 |
|---|---|---|
| 1 | Agent 主动提问 | 前端出现卡片，任务保持"执行中" |
| 2 | 用户选择选项 | 工具返回选项文本，同轮继续，消息不中断 |
| 3 | 用户自由输入 | 返回补充文本，模型据此继续 |
| 4 | 页面刷新 | 未决问题仍展示，可作答 |
| 5 | 超时不答 | 600s 后任务继续执行，结论注明假设 |
| 6 | 等待中取消任务 | 问题置 CANCELLED，进程终止，任务 CANCELLED |
| 7 | 连续两次提问 | 第二次在第一次回答后正常出现 |
| 8 | 多会话并行 | 各自卡片互不串扰 |
| 9 | 未启用业务库的项目 | `ask_user` 仍可用（开关解耦验证） |

## 9. 实施计划

| 阶段 | 内容 | 产出 |
|---|---|---|
| P0 | 提示词约束（先问再做） | 当天可验证模型是否会提问 |
| P1-spike | `debug_sleep` 验证长挂起 | 结论：A or B |
| P1-A1 | 表 + `QuestionService` + 超时/取消 | 后端单测（用 Mockito 或纯 JUnit） |
| P1-A2 | `McpController` 异步化 + `tools()` 解耦 | 用 curl 模拟 JSON-RPC 验证挂起/唤醒 |
| P1-A3 | REST 接口 + SSE 事件 | 前后端联调 |
| P1-A4 | 前端卡片 + 会话提示点 + 恢复逻辑 | 交互验收（第 8.2 表） |
| P1-A5 | 执行器超时核算 + 提示词 | 超时用例 5 |
| P2 | 工具级审批（hooks / ACP） | 另行设计 |

## 10. 风险清单

| 风险 | 概率 | 影响 | 应对 |
|---|---|---|---|
| MCP 长调用被 Orca/mcp-remote 超时 | 中 | A 方案不可行 | 先 spike；失败切 B |
| 等待时间计入执行超时 | 高（若不处理） | 任务误杀 | 执行器累加等待时长 |
| 用户长时间不响应 | 中 | 占用任务 | 超时自动放行 + 站内提醒 |
| 问题刷屏 | 低 | 体验差 | 同任务单 PENDING 限制 + 提示词约束 |
| 模型滥用提问 | 中 | 体验差 | 工具描述 + 提示词明确"小事不问" |
| 前端渲染注入 | 低 | 安全 | 纯文本插值，禁用 v-html |

## 11. 关键文件索引

| 文件 | 角色 |
|---|---|
| `backend/.../scheduler/TaskDispatcher.java` | 派发、终态收尾 |
| `backend/.../executor/OrcaAgentExecutor.java` | 进程控制、事件解析、超时 |
| `backend/.../mcp/McpController.java` | JSON-RPC 入口（需异步化） |
| `backend/.../mcp/McpServerService.java` | 工具定义与调用分发 |
| `backend/.../monitor/SseService.java` | 实时事件广播 |
| `backend/.../controller/TaskController.java` | 回答/查询接口 |
| `frontend/src/views/Tasks.vue` | 问题卡片、SSE 订阅、状态恢复 |
| `backend/src/main/resources/application.yml` | `harness.ask.*` 配置 |
