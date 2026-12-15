<template>
  <div class="chat-page">
    <!-- ============ 左：会话列表 ============ -->
    <aside class="conv-pane">
      <div class="conv-head">
        <el-select
          v-model="currentProjectId"
          size="small"
          placeholder="选择项目"
          class="proj-sel"
          @change="onProjectSwitch"
        >
          <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
        </el-select>
        <el-button class="new-btn" size="small" text @click="openNew">
          <el-icon><Plus /></el-icon>
        </el-button>
      </div>
      <div class="conv-search">
        <el-input v-model="keyword" size="small" placeholder="搜索项目 / 员工 / 分支" clearable :prefix-icon="Search" />
      </div>

      <div class="conv-list" v-loading="sessionLoading">
        <div
          v-for="s in filteredSessions"
          :key="s.id"
          class="conv-item"
          :class="{ active: s.id === activeId }"
          @click="selectSession(s.id)"
        >
          <div class="line1">
            <span class="dot" :class="dotClass(s)"></span>
            <span class="name">{{ s.projectName }}</span>
            <span class="time">{{ relTime(s.lastAt || s.updatedAt) }}</span>
            <el-icon class="conv-del" title="删除会话" @click.stop="removeSession(s)"><Delete /></el-icon>
          </div>
          <div class="line2">{{ s.personName || '虚拟员工' }}<span class="branch">· {{ s.branchName }}</span></div>
          <div class="line3">{{ s.lastPrompt || '还没有消息，发第一条任务吧' }}</div>
          <div class="line4">
            <span class="team-mini">
              <span v-for="a in (s.team || []).slice(0, 3)" :key="a.id" class="mini-avatar">{{ a.icon }}</span>
            </span>
            <span class="meta">{{ (s.team || []).length }} 智能体 · {{ s.taskCount || 0 }} 任务</span>
            <el-tag v-if="s.runningTasks" size="small" type="primary" effect="dark">运行中</el-tag>
            <el-tag v-else-if="s.queuedTasks" size="small" type="warning" effect="plain">排队 {{ s.queuedTasks }}</el-tag>
          </div>
        </div>
        <el-empty v-if="!sessionLoading && filteredSessions.length === 0" description="没有可用会话" :image-size="56" />
      </div>
    </aside>

    <!-- ============ 右：对话窗口 ============ -->
    <section class="chat-pane">
      <template v-if="activeSession">
        <header class="chat-head">
          <div class="head-main">
            <div class="title-row">
              <span class="proj">{{ activeSession.projectName }}</span>
              <span class="sep">/</span>
              <span class="person">{{ activeSession.personName }}</span>
              <el-tag size="small" effect="plain" :type="activeSession.personKind === 'VIRTUAL' ? 'warning' : 'primary'">
                {{ activeSession.personKind === 'VIRTUAL' ? '虚拟员工' : '真实员工' }}
              </el-tag>
              <span class="sid">#{{ activeSession.id }}</span>
            </div>
            <div class="sub-row">
              <el-icon><Share /></el-icon>
              <code class="branch-name">{{ activeSession.branchName }}</code>
              <span class="divider"></span>
              <span class="team-line">
                <span
                  v-for="(a, i) in activeSession.team || []"
                  :key="a.id"
                  class="team-chip"
                  :class="{ lead: i === 0 }"
                  :title="`${a.roleLabel} · ${a.modelName || '未绑定模型'}`"
                >
                  <span class="ic">{{ a.icon }}</span>
                  <span class="nm">{{ a.name }}</span>
                  <span class="role">{{ a.roleLabel }}</span>
                  <span class="mdl">{{ a.modelName || '未绑定模型' }}</span>
                  <span class="key" :class="{ ok: a.keyConfigured }"></span>
                </span>
              </span>
            </div>
          </div>
          <div class="head-actions">
            <el-button size="small" @click="openTeam">
              <el-icon><UserFilled /></el-icon> 团队设置
            </el-button>
            <el-popover placement="bottom-end" :width="330" trigger="click" v-model:visible="ctxVisible">
              <template #reference>
                <el-button size="small" text @click="loadContextUsage">上下文</el-button>
              </template>
              <div class="ctx-panel" v-loading="ctxLoading">
                <div class="ctx-head">
                  <span class="ctx-title">上下文用量</span>
                  <span class="ctx-close" @click="ctxVisible = false">✕</span>
                </div>
                <template v-if="ctxUsage">
                  <div class="ctx-total">
                    <span class="pct">{{ ctxUsage.percent }}%</span>
                    <span class="muted">已使用 {{ fmtTokens(ctxUsage.totalTokens) }} / {{ fmtTokens(ctxUsage.windowTokens) }}</span>
                  </div>
                  <div class="ctx-bar">
                    <span
                      v-for="s in ctxUsage.segments"
                      :key="s.key"
                      :class="'seg-' + s.key"
                      :style="{ width: barWidth(s) }"
                      :title="`${s.label} ${s.percent}%`"
                    ></span>
                  </div>
                  <div class="ctx-list">
                    <div v-for="s in ctxUsage.segments" :key="s.key" class="ctx-row">
                      <span class="dot" :class="'seg-' + s.key"></span>
                      <span class="label">{{ s.label }}</span>
                      <span class="val">{{ s.percent }}%</span>
                    </div>
                  </div>
                </template>
                <div v-else-if="!ctxLoading" class="ctx-empty">暂无数据</div>
              </div>
            </el-popover>
            <el-button size="small" text @click="refreshAll">刷新</el-button>
          </div>
        </header>

        <div class="msg-scroll" ref="scrollEl" @scroll="onScroll">
          <div v-if="messages.length === 0" class="chat-empty">
            <div class="empty-icon">💬</div>
            <div class="empty-title">开始你的第一个任务</div>
            <div class="empty-desc">
              当前会话绑定了 {{ (activeSession.team || []).length }} 个智能体，任务会在
              <code>{{ activeSession.branchName }}</code> 分支内串行执行，产出文档自动归档回 GitLab。
            </div>
            <div class="quick-tips">
              <div class="quick" v-for="q in quickPrompts" :key="q" @click="draft = q">{{ q }}</div>
            </div>
          </div>

          <template v-for="t in messages" :key="t.id">
            <!-- 用户消息 -->
            <div class="msg msg-user">
              <div class="bubble">
                <div class="text">{{ t.prompt }}</div>
                <div v-if="(t.files || []).length" class="msg-files">
                  <template v-for="f in t.files" :key="f.id">
                    <img
                      v-if="isImage(f)"
                      :src="fileUrl(f.id)"
                      class="msg-file-img"
                      :title="f.name"
                      @click="openFile(f.id)"
                    />
                    <a v-else class="msg-file" :href="fileUrl(f.id)" target="_blank" rel="noopener">
                      <el-icon><Document /></el-icon> {{ f.name }}
                    </a>
                  </template>
                </div>
                <div class="meta">{{ t.assignerName || '我' }} · {{ fmtTime(t.createdAt) }} · #{{ t.id }}</div>
              </div>
              <div class="avatar user">{{ userInitial }}</div>
            </div>

            <!-- 智能体消息 -->
            <div class="msg msg-ai">
              <div class="avatar ai">
                <template v-if="t.collabMode === 'TEAM'">👥</template>
                <template v-else>{{ (t.agents && t.agents[0] && t.agents[0].icon) || '🤖' }}</template>
              </div>
              <div class="ai-body">
                <div class="ai-head">
                  <span class="ai-name">{{ agentLine(t) }}</span>
                  <el-tag size="small" :type="statusType(t.status)" effect="light">{{ statusText(t.status) }}</el-tag>
                  <span v-if="t.collabMode === 'TEAM'" class="badge">多智能体协作</span>
                  <span class="dur" v-if="t.durationMs">{{ (t.durationMs / 1000).toFixed(1) }}s</span>
                  <span class="at">{{ fmtTime(t.finishedAt || t.startedAt || t.createdAt) }}</span>
                </div>

                <!-- 协作阶段 -->
                <div v-if="latestRuns(t).length" class="stages">
                  <div
                    v-for="r in latestRuns(t)"
                    :key="r.id"
                    class="stage"
                    :class="[String(r.status || '').toLowerCase(), { last: isLastRun(t, r) }]"
                    :title="isLastRun(t, r) ? '最后一棒，产出即下方结论' : (r.output ? '点击查看该智能体的产出' : '')"
                    @click="toggleRun(t, r)"
                  >
                    <span class="stage-ic">{{ r.agentIcon || '🤖' }}</span>
                    <span class="stage-name">{{ r.agentName }}</span>
                    <span class="stage-role">{{ r.roleLabel }}</span>
                    <span class="stage-model">{{ r.modelName || '未绑定模型' }}</span>
                    <el-icon v-if="r.status === 'RUNNING'" class="is-loading"><Loading /></el-icon>
                    <el-icon v-else-if="r.status === 'DONE'" class="ok"><CircleCheck /></el-icon>
                    <el-icon v-else-if="r.status === 'FAILED'" class="bad"><CircleClose /></el-icon>
                    <el-icon v-else class="wait"><Clock /></el-icon>
                  </div>
                </div>

                <!-- 单个智能体的阶段产出（点击阶段展开） -->
                <div
                  v-for="r in latestRuns(t).filter((x: any) => openRun[t.id + '-' + x.id] && x.output)"
                  :key="'run' + r.id"
                  class="run-output"
                >
                  <div class="run-output-head">
                    <span>{{ r.agentIcon }} {{ r.agentName }}</span>
                    <span class="role">{{ r.roleLabel }}</span>
                    <span class="model">{{ r.modelName || '未绑定模型' }}</span>
                    <el-icon class="close" @click="toggleRun(t, r)"><Close /></el-icon>
                  </div>
                  <div class="md" v-html="md(r.output)"></div>
                </div>

                <!-- 待确认：Agent 中途提问，等用户选择后继续 -->
                <div v-if="(questions[t.id] || []).length" class="ask-card">
                  <div class="ask-head">
                    <el-icon><QuestionFilled /></el-icon>
                    <span>智能体需要你确认</span>
                    <span v-if="questions[t.id][0]?.agentName" class="ask-agent">{{ questions[t.id][0].agentName }}</span>
                  </div>
                  <div v-for="q in questions[t.id]" :key="q.id" class="ask-item">
                    <div class="ask-q">{{ q.question }}</div>
                    <div class="ask-opts">
                      <button
                        v-for="(opt, i) in q.options"
                        :key="i"
                        class="ask-opt"
                        :class="{ rec: q.recommended === i }"
                        :disabled="answerSending[q.id]"
                        @click="answerQuestion(t, q, i)"
                      >
                        <span class="idx">{{ i + 1 }}</span>
                        <span class="txt">{{ opt }}</span>
                        <span v-if="q.recommended === i" class="rec-tag">推荐</span>
                      </button>
                    </div>
                    <div class="ask-free">
                      <el-input
                        v-model="answerText[q.id]"
                        size="small"
                        placeholder="或者直接补充你的要求…"
                        @keydown.enter.prevent="answerQuestion(t, q, null, answerText[q.id])"
                      />
                      <el-button
                        size="small"
                        :disabled="!answerText[q.id]"
                        :loading="answerSending[q.id]"
                        @click="answerQuestion(t, q, null, answerText[q.id])"
                      >提交</el-button>
                    </div>
                  </div>
                </div>

                <!-- 正文 -->
                <div v-if="t.resultText" class="md" v-html="md(t.resultText)"></div>
                <template v-else-if="isPending(t)">
                  <div class="thinking">
                    <span class="pulse"></span>
                    {{ t.status === 'QUEUED'
                      ? '已排队，正在等待当前会话的上一个任务结束…'
                      : ((questions[t.id] || []).length ? '等待你拍板，任务已暂停' : '正在执行，过程会实时显示在下方') }}
                    <span v-if="traceOf(t.id).length" class="step-count">· {{ traceOf(t.id).length }} 步</span>
                  </div>
                </template>

                <!-- 调用链：执行中实时展示；结束后可展开回看（本次页面会话内保留） -->
                <el-button
                  v-if="!isPending(t) && traceOf(t.id).length"
                  link
                  size="small"
                  class="trace-toggle"
                  @click="historyTraceOpen[t.id] = !historyTraceOpen[t.id]"
                >
                  <el-icon><Document /></el-icon> {{ historyTraceOpen[t.id] ? '收起' : '查看' }}调用链（{{ traceSummary(t) }}）
                </el-button>
                <div
                  v-if="traceOf(t.id).length && (isPending(t) || historyTraceOpen[t.id])"
                  :id="'trace-' + t.id"
                  class="live-trace"
                  @scroll="onTraceScroll(t.id, $event)"
                >
                  <div v-for="(e, i) in traceOf(t.id)" :key="i" class="tr-wrap" :class="e.kind">
                    <div class="tr" :class="{ clickable: !!e.detail }" @click="toggleTraceItem(e)">
                      <span class="tr-k">{{ traceLabel(e.kind) }}</span>
                      <span class="tr-t">{{ e.text }}</span>
                      <span v-if="e.detail" class="tr-x">{{ e.open ? '▾' : '▸' }}</span>
                    </div>
                    <pre v-if="e.detail && e.open" class="tr-detail">{{ e.detail }}</pre>
                  </div>
                </div>

                <div v-if="t.errorMsg" class="err">
                  <el-icon><WarningFilled /></el-icon>
                  <span>{{ t.errorMsg }}</span>
                </div>

                <div class="ai-foot">
                  <el-button link size="small" @click="toggleLogs(t)">
                    <el-icon><Document /></el-icon> 执行日志
                  </el-button>
                  <el-button v-if="isPending(t)" link size="small" type="warning" @click="cancelTask(t)">取消</el-button>
                  <el-button
                    v-if="t.status === 'FAILED' || t.status === 'CANCELLED'"
                    link
                    size="small"
                    type="success"
                    @click="retryTask(t)"
                  >重试</el-button>
                  <span v-if="t.resultRef" class="ref">产出 {{ t.resultRef }}</span>
                  <el-tooltip v-if="usageText(t)" :content="usageTip(t)" placement="top">
                    <span class="usage">{{ usageText(t) }}</span>
                  </el-tooltip>
                </div>

                <div v-if="expanded[t.id]" class="logs">
                  <div
                    v-for="(l, i) in logsCache[t.id] || []"
                    :key="i"
                    class="log-line"
                    :class="String(l.level || '').toLowerCase()"
                  >
                    <span class="lv">{{ l.level }}</span>
                    <span class="txt">{{ l.content }}</span>
                  </div>
                  <div v-if="!(logsCache[t.id] || []).length" class="log-empty">暂无日志</div>
                </div>
              </div>
            </div>
          </template>
        </div>

        <!-- ============ 输入区 ============ -->
        <footer class="composer">
          <div class="composer-agents">
            <div class="sel-chips">
              <div
                v-for="(a, i) in activeAgents"
                :key="a.id"
                class="sel-chip"
                :class="{ lead: i === 0 }"
              >
                <span class="ic">{{ a.icon }}</span>
                <span class="nm">{{ a.name }}</span>
                <span class="role">{{ i === 0 ? '主控' : '协作' }}</span>
                <span class="mdl">{{ a.modelName || '未绑定模型' }}</span>
                <span class="key" :class="{ ok: a.keyConfigured }" :title="a.keyConfigured ? '你的 Key 已配置' : '你的 Key 未配置，请到个人中心配置'"></span>
                <el-icon v-if="activeAgents.length > 1" class="rm" @click="removeAgent(i)"><Close /></el-icon>
              </div>
            </div>

            <el-popover placement="top-start" :width="400" trigger="click" v-model:visible="agentPopVisible">
              <template #reference>
                <el-button size="small" text class="add-agent">
                  <el-icon><Plus /></el-icon> 选择智能体
                </el-button>
              </template>
              <div class="agent-pop">
                <div class="pop-hint">可多选：第一位是主控，其余按顺序接力协作；每个智能体用自己绑定的模型与 Key</div>

                <div class="pop-group">内置智能体</div>
                <div
                  v-for="a in builtinAgents"
                  :key="a.id"
                  class="pop-item"
                  :class="{ on: isSelected(a.id) }"
                  @click="toggleAgent(a)"
                >
                  <span class="ic">{{ a.icon || '🤖' }}</span>
                  <div class="info">
                    <div class="nm">{{ a.name }}<span v-if="!a.modelName" class="warn">未绑定模型</span></div>
                    <div class="ds">{{ a.description || '未填写描述' }}</div>
                  </div>
                  <span class="model-tag">
                    {{ a.modelName || '—' }}
                    <span class="key" :class="{ ok: a.keyConfigured }"></span>
                  </span>
                  <el-icon v-if="isSelected(a.id)" class="check"><Check /></el-icon>
                </div>

                <div class="pop-group">我的智能体（仅自己可见）</div>
                <div
                  v-for="a in customAgents"
                  :key="a.id"
                  class="pop-item"
                  :class="{ on: isSelected(a.id) }"
                  @click="toggleAgent(a)"
                >
                  <span class="ic">{{ a.icon || '🤖' }}</span>
                  <div class="info">
                    <div class="nm">{{ a.name }}<span v-if="!a.modelName" class="warn">未绑定模型</span></div>
                    <div class="ds">{{ a.description || '未填写描述' }}</div>
                  </div>
                  <span class="model-tag">
                    {{ a.modelName || '—' }}
                    <span class="key" :class="{ ok: a.keyConfigured }"></span>
                  </span>
                  <el-icon v-if="isSelected(a.id)" class="check"><Check /></el-icon>
                </div>
                <div v-if="!customAgents.length" class="pop-empty">还没有自己的智能体，去「智能体」页新建一个</div>

                <div class="pop-foot">
                  <el-button link size="small" type="primary" @click="goAgents">管理 / 创建智能体 →</el-button>
                </div>
              </div>
            </el-popover>

            <el-button size="small" text class="add-agent" @click="pickFiles">
              <el-icon><Paperclip /></el-icon> 附件
            </el-button>
            <input ref="fileInput" type="file" multiple style="display: none" @change="onFilePicked" />

            <div class="mode-switch" v-if="activeAgents.length > 1">
              <el-switch v-model="teamMode" size="small" />
              <span class="mode-label">{{ teamMode ? '协作接力' : '仅主控执行' }}</span>
            </div>
          </div>

          <div v-if="attachments.length || uploading > 0" class="attach-list">
            <div v-for="f in attachments" :key="f.id" class="attach-item">
              <img v-if="isImage(f)" :src="fileUrl(f.id)" class="attach-img" />
              <div v-else class="attach-doc">{{ fileExt(f.name) }}</div>
              <span class="attach-name" :title="f.name">{{ f.name }}</span>
              <span class="attach-size">{{ fmtSize(f.size) }}</span>
              <el-icon class="attach-rm" @click="removeAttachment(f)"><Close /></el-icon>
            </div>
            <div v-if="uploading > 0" class="attach-item uploading">
              <span class="attach-name">正在上传 {{ uploading }} 个文件…</span>
            </div>
          </div>

          <div
            class="composer-box"
            :class="{ drag: dragging }"
            @dragover.prevent="dragging = true"
            @dragleave.prevent="dragging = false"
            @drop.prevent="onDrop"
          >
            <el-input
              v-model="draft"
              type="textarea"
              resize="none"
              :autosize="{ minRows: 2, maxRows: 6 }"
              placeholder="描述要完成的事；可直接粘贴截图，或拖拽文件到此处"
              @keydown.enter.exact.prevent="send"
              @paste="onPaste"
            />
            <div v-if="dragging" class="drag-hint">松开即可添加附件</div>
            <div class="composer-foot">
              <div class="hint">
                <template v-if="activeSession">
                  <el-icon><Lock /></el-icon>
                  <template v-if="activeSession.status !== 'ACTIVE'">会话已关闭，仅可查看历史</template>
                  <template v-else>同会话任务串行执行 · 分支 <code>{{ activeSession.branchName }}</code></template>
                </template>
              </div>
              <div class="actions">
                <span class="model-summary" :class="{ warn: missingKey }">
                  {{ modelSummary }}
                </span>
                <el-button type="primary" :loading="sending" :disabled="!canSend" @click="send">
                  <el-icon style="margin-right: 4px"><Promotion /></el-icon> 发送
                </el-button>
              </div>
            </div>
          </div>
        </footer>
      </template>

      <div v-else class="no-session">
        <div class="no-icon">🗂️</div>
        <div class="no-title">选择左侧会话开始协作</div>
        <div class="no-desc">会话 = 一位虚拟员工 × 一个项目 × 一条个人分支，任务严格串行，杜绝 Git 冲突。</div>
        <el-button type="primary" @click="openNew">新建会话</el-button>
      </div>
    </section>

    <!-- ============ 新建会话 ============ -->
    <el-dialog v-model="newVisible" title="新建会话" width="560px">
      <div class="dlg-tip">
        会话 = 一人 × 一项目 × 一条个人分支。同一会话内的任务严格串行。
      </div>
      <el-form :model="newForm" label-width="96px">
        <el-form-item label="项目">
          <el-tag size="large">{{ selectedProjectName }}</el-tag>
          <span class="form-hint">（在左上角切换）</span>
        </el-form-item>
        <el-form-item label="执行员工">
          <el-select v-model="newForm.personId" placeholder="选择执行员工" style="width: 100%" filterable>
            <el-option
              v-for="p in projectPersons"
              :key="p.id"
              :label="`${p.name}（${p.kind === 'VIRTUAL' ? '虚拟员工' : '真实员工'}）`"
              :value="p.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="智能体团队">
          <el-select v-model="newForm.agentIds" multiple placeholder="按顺序选择，第一个为主控" style="width: 100%">
            <el-option
              v-for="a in agents"
              :key="a.id"
              :label="`${a.icon || '🤖'} ${a.name} · ${a.modelName || '未绑定模型'}`"
              :value="a.id"
            />
          </el-select>
          <div class="field-hint">选择顺序即协作顺序；每个智能体用自己绑定的模型与 Key</div>
        </el-form-item>
        <el-form-item label="个人分支">
          <el-input v-model="newForm.branchName" placeholder="留空自动生成 agent/{personId}/p{projectId}" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="newVisible = false">取消</el-button>
        <el-button type="primary" @click="createSession">创建</el-button>
      </template>
    </el-dialog>

    <!-- ============ 需要拍板：弹窗确认（选项 + 补充输入，默认 AI 推荐项） ============ -->
    <el-dialog
      v-model="askDialog.visible"
      title="智能体需要你拍板"
      width="600px"
      :close-on-click-modal="false"
      @close="dismissAsk"
    >
      <div class="ask-modal">
        <div class="ask-modal-head">
          <el-icon><QuestionFilled /></el-icon>
          <span>任务已暂停，等你确认后继续</span>
          <span v-if="askDialog.agentName" class="ask-agent">{{ askDialog.agentName }}</span>
        </div>
        <div class="ask-modal-q">{{ askDialog.question }}</div>
        <el-radio-group v-model="askDialog.choice" class="ask-modal-opts">
          <el-radio v-for="(opt, i) in askDialog.options" :key="i" :value="i" class="ask-modal-opt">
            <span class="opt-txt">{{ opt }}</span>
            <el-tag v-if="i === askDialog.recommended" size="small" type="success" effect="plain">AI 推荐</el-tag>
          </el-radio>
        </el-radio-group>
        <el-input
          v-model="askDialog.text"
          type="textarea"
          :rows="2"
          placeholder="可补充你的要求（选填），会一并告诉智能体"
        />
      </div>
      <template #footer>
        <el-button @click="dismissAsk">稍后处理</el-button>
        <el-button type="primary" :loading="askDialog.sending" @click="submitAsk">按此继续执行</el-button>
      </template>
    </el-dialog>

    <!-- ============ 团队设置 ============ -->
    <el-dialog v-model="teamVisible" title="会话智能体团队" width="640px">
      <div class="dlg-tip">
        第一位是主控，其余按顺序接力：上一个成员的产出会作为下一个成员的输入。每个成员使用自己绑定的模型与 Key。
      </div>
      <div class="team-editor">
        <div v-for="(m, i) in teamDraft" :key="m.agentId" class="team-row" :class="{ lead: i === 0 }">
          <span class="ord">{{ i + 1 }}</span>
          <span class="ic">{{ m.icon }}</span>
          <span class="nm">{{ m.name }}</span>
          <el-input v-model="m.roleLabel" size="small" style="width: 108px" placeholder="角色" />
          <span class="mdl">{{ m.modelName || '未绑定模型' }}</span>
          <span class="key" :class="{ ok: m.keyConfigured }"></span>
          <div class="ops">
            <el-button link size="small" :disabled="i === 0" @click="moveTeam(i, -1)">上移</el-button>
            <el-button link size="small" type="danger" :disabled="teamDraft.length <= 1" @click="teamDraft.splice(i, 1)">移除</el-button>
          </div>
        </div>
        <div v-if="!teamDraft.length" class="team-empty">至少保留一个智能体</div>

        <el-select
          v-model="addAgentId"
          placeholder="+ 添加智能体到团队"
          style="width: 100%; margin-top: 12px"
          @change="addTeamAgent"
        >
          <el-option
            v-for="a in agents.filter(x => !teamDraft.some(m => m.agentId === x.id))"
            :key="a.id"
            :label="`${a.icon || '🤖'} ${a.name} · ${a.modelName || '未绑定模型'}`"
            :value="a.id"
          />
        </el-select>
      </div>
      <template #footer>
        <el-button @click="teamVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!teamDraft.length" @click="saveTeam">保存团队</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Plus, Search, Share, UserFilled, Loading, CircleCheck, CircleClose, Clock,
  WarningFilled, Document, Close, Check, Lock, Promotion, QuestionFilled, Paperclip, Delete
} from '@element-plus/icons-vue'
import api from '../api'
import { useUserStore } from '../stores/user'
import { renderMarkdown } from '../utils/markdown'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const sessions = ref<any[]>([])
const agents = ref<any[]>([])
const persons = ref<any[]>([])
const projects = ref<any[]>([])
const currentProjectId = ref<number | null>(null)
const sessionLoading = ref(false)
const keyword = ref('')
const activeId = ref<number | null>(null)
const activeSession = ref<any>(null)
const messages = ref<any[]>([])
const draft = ref('')
const sending = ref(false)
/** 待发送附件（上传成功后返回的元数据） */
const attachments = ref<any[]>([])
const uploading = ref(0)
const dragging = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)
const selectedAgentIds = ref<number[]>([])
const teamMode = ref(true)
const agentPopVisible = ref(false)
const scrollEl = ref<HTMLElement | null>(null)
const autoScroll = ref(true)

const expanded = ref<Record<number, boolean>>({})
const logsCache = ref<Record<number, any[]>>({})
const openRun = ref<Record<string, boolean>>({})
/** 已完成任务「查看调用链」的展开状态 */
const historyTraceOpen = ref<Record<number, boolean>>({})
/** 待确认问题：taskId -> 未决问题列表 */
const questions = ref<Record<number, any[]>>({})
/** 用户选了「稍后处理」的问题，本次页面内不再自动弹窗（消息里仍可作答） */
const dismissedQuestions = ref<Set<number>>(new Set())
/** 需要拍板的弹窗：选项 + 补充输入，默认选中 AI 推荐项 */
const askDialog = ref<any>({
  visible: false, taskId: null, id: null, question: '', agentName: '',
  options: [], recommended: null, choice: 0, text: '', sending: false
})
const answerText = ref<Record<number, string>>({})
const answerSending = ref<Record<number, boolean>>({})
/** 上下文用量面板 */
const ctxVisible = ref(false)
const ctxLoading = ref(false)
const ctxUsage = ref<any>(null)

/** 执行过程实时流：taskId -> 事件列表（模型输出 / 工具调用 / 阶段日志） */
interface TraceItem { kind: string; text: string; detail?: string; open?: boolean }
const liveTrace = ref<Record<number, TraceItem[]>>({})
/** 用户是否停留在过程底部（用于自动滚动） */
const traceFollow = ref<Record<number, boolean>>({})
const streams = new Map<number, EventSource>()

const newVisible = ref(false)
const newForm = ref<any>({ projectId: null, personId: null, agentIds: [], branchName: '' })
const teamVisible = ref(false)
const teamDraft = ref<any[]>([])
const addAgentId = ref<number | null>(null)

const quickPrompts = [
  '梳理当前会话相关模块的文档，补一份现状说明',
  '按 docs 里的需求实现下一个功能点，并更新文档',
  '审查最近一次改动的风险，产出审查报告'
]

const selectedProjectName = computed(() => {
  const p = projects.value.find(x => x.id === currentProjectId.value)
  return p?.name || '请先在左上角选择项目'
})

let timer: any = null

const filteredSessions = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  if (!k) return sessions.value
  return sessions.value.filter(s =>
    [s.projectName, s.personName, s.branchName, s.lastPrompt].some(v => String(v || '').toLowerCase().includes(k))
  )
})

const builtinAgents = computed(() => agents.value.filter(a => a.builtin === 1))
const customAgents = computed(() => agents.value.filter(a => a.builtin !== 1))
const activeAgents = computed(() =>
  selectedAgentIds.value
    // 会话团队里可能有「会话主人的私有智能体」，它不在当前用户的 /agents 列表里，
    // 用会话详情里的团队快照兜底，保证展示与实际参战一致
    .map(id => agents.value.find(a => a.id === id)
      || (activeSession.value?.team || []).find((a: any) => a.id === id))
    .filter(Boolean) as any[]
)

const userInitial = computed(() => (userStore.name || '我').slice(0, 1))
const missingKey = computed(() => activeAgents.value.some(a => !a.keyConfigured))
const modelSummary = computed(() => {
  if (!activeAgents.value.length) return '未选择智能体'
  if (missingKey.value) return '有模型还没配你的 Key（个人中心 → 我的模型 Key）'
  return activeAgents.value.map(a => a.modelName || '未绑定模型').join(' · ')
})
const canSend = computed(() => !!activeId.value && !!draft.value.trim() && !sending.value
  && uploading.value === 0 && activeAgents.value.length > 0 && activeSession.value?.status === 'ACTIVE')

const projectPersons = computed(() => {
  const pid = newForm.value.projectId
  if (!pid) return persons.value
  const members = memberMap.value[pid] || []
  if (!members.length) return persons.value
  return persons.value.filter(p => members.includes(p.id))
})
const memberMap = ref<Record<number, number[]>>({})

function md(s: string) {
  return renderMarkdown(s)
}

function fmtTime(v: any) {
  if (!v) return ''
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return ''
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function relTime(v: any) {
  if (!v) return ''
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return ''
  const diff = Date.now() - d.getTime()
  if (diff < 60_000) return '刚刚'
  if (diff < 3600_000) return `${Math.floor(diff / 60_000)} 分钟前`
  const today = new Date()
  const sameDay = d.toDateString() === today.toDateString()
  if (sameDay) return fmtTime(v).slice(6)
  const y = new Date(today.getTime() - 86400_000)
  if (d.toDateString() === y.toDateString()) return '昨天'
  return fmtTime(v).slice(0, 5)
}

function dotClass(s: any) {
  if (s.runningTasks) return 'running'
  if (s.queuedTasks) return 'queued'
  if (s.lastStatus === 'FAILED') return 'failed'
  if (s.lastStatus === 'DONE') return 'done'
  return 'idle'
}

/** 项目切换：清空当前会话，重新加载列表 */
function onProjectSwitch() {
  // 如果当前会话不属于新项目，清空
  if (activeSession.value && currentProjectId.value
    && activeSession.value.projectId !== currentProjectId.value) {
    activeId.value = null
    activeSession.value = null
    messages.value = []
    for (const id of Array.from(streams.keys())) closeStream(id)
  }
  loadSessions(true).then(() => {
    // 新项目下如果只有一个会话，自动选中
    if (!activeId.value && sessions.value.length === 1) {
      selectSession(sessions.value[0].id)
    }
  })
}

function statusType(s: string) {
  return s === 'DONE' ? 'success' : s === 'FAILED' ? 'danger' : s === 'RUNNING' ? 'primary' : s === 'CANCELLED' ? 'info' : 'warning'
}

function statusText(s: string) {
  return ({ QUEUED: '排队中', RUNNING: '执行中', DONE: '已完成', FAILED: '失败', CANCELLED: '已取消' } as any)[s] || s
}

function isPending(t: any) {
  return t.status === 'QUEUED' || t.status === 'RUNNING'
}

function agentLine(t: any) {
  const list = t.agents || []
  if (!list.length) return '智能体'
  if (list.length === 1) return `${list[0].name} · ${list[0].roleLabel || '执行'}`
  return list.map((a: any) => a.name).join(' → ')
}

async function loadSessions(silent = false) {
  if (!silent) sessionLoading.value = true
  try {
    const params: any = {}
    if (currentProjectId.value) params.projectId = currentProjectId.value
    const res: any = await api.get('/sessions/chat-list', { params })
    sessions.value = res.data || []
  } finally {
    if (!silent) sessionLoading.value = false
  }
}

/** 删除会话：二次确认后再删，个人分支与已推送代码保留 */
async function removeSession(s: any) {
  try {
    await ElMessageBox.confirm(
      `删除后该会话的对话记录将无法恢复（个人分支 ${s.branchName} 与已推送代码会保留）。确定删除吗？`,
      '删除会话',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await api.delete(`/sessions/${s.id}`)
    ElMessage.success('会话已删除')
    if (activeId.value === s.id) {
      activeId.value = null
      activeSession.value = null
      messages.value = []
    }
    await loadSessions()
  } catch {
    // 失败原因由响应拦截器统一提示
  }
}

async function loadRefs() {
  const [a, p, pr] = await Promise.all([api.get('/agents'), api.get('/persons/list'), api.get('/projects/list')])
  agents.value = (a as any).data || []
  persons.value = (p as any).data || []
  projects.value = (pr as any).data || []
}

async function selectSession(id: number) {
  activeId.value = id
  router.replace({ path: '/tasks', query: { sessionId: String(id) } })
  const [detail, msgs] = await Promise.all([
    api.get(`/sessions/${id}`),
    api.get(`/sessions/${id}/messages`)
  ])
  activeSession.value = (detail as any).data
  messages.value = (msgs as any).data || []
  syncStreams()
  selectedAgentIds.value = ((activeSession.value.team || []) as any[]).map(a => a.id)
  teamMode.value = selectedAgentIds.value.length > 1
  expanded.value = {}
  logsCache.value = {}
  openRun.value = {}
  autoScroll.value = true
  // 切换会话：关闭上一个会话的拍板弹窗，并清空「稍后处理」标记
  askDialog.value.visible = false
  dismissedQuestions.value = new Set()
  await nextTick()
  scrollToBottom(true)
  await loadPendingQuestions(id)
}

/** 拉取会话下所有未决问题：刷新页面 / 断线重连后恢复 */
async function loadPendingQuestions(sessionId: number) {
  try {
    const res: any = await api.get(`/sessions/${sessionId}/pending-questions`)
    const map: Record<number, any[]> = {}
    for (const q of res.data || []) {
      if (!map[q.taskId]) map[q.taskId] = []
      map[q.taskId].push(q)
    }
    questions.value = map
    // 刷新页面 / 重连后仍有未决问题：直接弹窗提醒，避免用户不知道任务在等自己
    const first = (res.data || []).find((q: any) => !dismissedQuestions.value.has(q.id))
    if (first) openAsk(first)
  } catch {
    // 未决问题加载失败不影响对话主流程
  }
}

/** 回答 Agent 中途提出的问题 */
async function answerQuestion(t: any, q: any, optionIndex: number | null, text?: string) {
  if (answerSending.value[q.id]) return
  answerSending.value[q.id] = true
  try {
    await api.post(`/tasks/${t.id}/questions/${q.id}/answer`,
      optionIndex != null ? { optionIndex } : { text: (text || '').trim() })
    ElMessage.success('已提交选择，智能体会继续执行')
    removeQuestion(t.id, q.id)
    answerText.value[q.id] = ''
  } catch (e: any) {
    ElMessage.warning(e?.message || '提交失败，该问题可能已超时或失效')
    removeQuestion(t.id, q.id)
  } finally {
    answerSending.value[q.id] = false
  }
}

function removeQuestion(taskId: number, qid: number) {
  const list = questions.value[taskId]
  if (!list) return
  const rest = list.filter(x => x.id !== qid)
  if (rest.length) questions.value[taskId] = rest
  else delete questions.value[taskId]
}

/* ---------------- 需要拍板：弹窗 ---------------- */

/** 有待确认问题时弹窗：默认选中 AI 推荐项，用户可直接补充输入 */
function openAsk(q: any) {
  if (!q || !q.id) return
  if (askDialog.value.visible) return
  if (dismissedQuestions.value.has(q.id)) return
  const hasRec = typeof q.recommended === 'number'
  askDialog.value = {
    visible: true,
    taskId: q.taskId,
    id: q.id,
    question: q.question || '',
    agentName: q.agentName || '',
    options: q.options || [],
    recommended: hasRec ? q.recommended : null,
    choice: hasRec ? q.recommended : 0,
    text: '',
    sending: false
  }
}

/** 处理完一个后再看还有没有别的问题 */
function openNextPending() {
  for (const key of Object.keys(questions.value)) {
    const list = questions.value[Number(key)] || []
    const hit = list.find((q: any) => !dismissedQuestions.value.has(q.id))
    if (hit) {
      openAsk(hit)
      return
    }
  }
}

function dismissAsk() {
  if (askDialog.value.id) dismissedQuestions.value.add(askDialog.value.id)
  askDialog.value.visible = false
}

async function submitAsk() {
  const d = askDialog.value
  if (!d.id || d.sending) return
  d.sending = true
  try {
    await api.post(`/tasks/${d.taskId}/questions/${d.id}/answer`, {
      optionIndex: d.choice,
      text: (d.text || '').trim() || null
    })
    ElMessage.success('已提交，智能体继续执行')
    removeQuestion(d.taskId, d.id)
  } catch (e: any) {
    ElMessage.warning(e?.message || '提交失败，该问题可能已失效')
    removeQuestion(d.taskId, d.id)
  } finally {
    d.sending = false
    d.visible = false
    setTimeout(openNextPending, 300)
  }
}

/* ---------------- 上下文用量 ---------------- */
async function loadContextUsage() {
  if (!activeId.value) return
  ctxLoading.value = true
  try {
    const res: any = await api.get(`/sessions/${activeId.value}/context-usage`)
    ctxUsage.value = res.data
  } catch {
    ctxUsage.value = null
  } finally {
    ctxLoading.value = false
  }
}

/** 条形宽度按各段占总量归一化，避免超过窗口时溢出 */
function barWidth(s: any) {
  const total = ctxUsage.value?.totalTokens || 1
  return Math.max((s.tokens / total) * 100, 0.6) + '%'
}

function fmtTokens(n: number) {
  if (n == null) return '0'
  if (n >= 1000) return (n / 1000).toFixed(1) + 'K'
  return String(n)
}

async function loadMessages(silent = false) {
  if (!activeId.value) return
  const res: any = await api.get(`/sessions/${activeId.value}/messages`)
  messages.value = res.data || []
  syncStreams()
  if (silent) {
    // 运行中任务的日志持续刷新
    for (const t of messages.value) {
      if (expanded.value[t.id] && isPending(t)) await loadLogs(t.id, true)
    }
    if (autoScroll.value) {
      await nextTick()
      scrollToBottom(false)
    }
  }
}

async function refreshAll() {
  await loadSessions(true)
  await loadMessages(true)
  if (activeId.value) {
    const res: any = await api.get(`/sessions/${activeId.value}`)
    activeSession.value = res.data
  }
}

function scrollToBottom(force: boolean) {
  const el = scrollEl.value
  if (!el) return
  if (force || autoScroll.value) el.scrollTop = el.scrollHeight
}

function onScroll() {
  const el = scrollEl.value
  if (!el) return
  autoScroll.value = el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

/* ---------------- 附件：粘贴 / 选择 / 拖拽上传 ---------------- */
function isImage(f: any) {
  return String(f?.mime || '').startsWith('image/')
}

function fileExt(name: string) {
  const i = String(name || '').lastIndexOf('.')
  return i > 0 ? String(name).slice(i + 1).toUpperCase().slice(0, 4) : 'FILE'
}

function fileUrl(id: number) {
  const token = localStorage.getItem('xharness_token') || ''
  return `/api/files/${id}/raw?token=${encodeURIComponent(token)}`
}

function fmtSize(n: number) {
  if (!n) return ''
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  return `${(n / 1024 / 1024).toFixed(1)} MB`
}

function pickFiles() {
  fileInput.value?.click()
}

function onFilePicked(e: Event) {
  const input = e.target as HTMLInputElement
  if (input.files && input.files.length) uploadFiles(Array.from(input.files))
  input.value = ''
}

/** 粘贴：只接管截图（图片），普通文本仍走默认粘贴 */
function onPaste(e: ClipboardEvent) {
  const items = e.clipboardData?.items
  if (!items) return
  const files: File[] = []
  for (const it of Array.from(items)) {
    if (it.kind !== 'file') continue
    const f = it.getAsFile()
    if (f && f.type.startsWith('image/')) files.push(f)
  }
  if (files.length) {
    e.preventDefault()
    uploadFiles(files)
  }
}

function onDrop(e: DragEvent) {
  dragging.value = false
  const files = Array.from(e.dataTransfer?.files || [])
  if (files.length) uploadFiles(files)
}

async function uploadFiles(files: File[]) {
  if (!currentProjectId.value) {
    ElMessage.warning('请先在左上角选择项目')
    return
  }
  uploading.value += files.length
  for (const file of files) {
    try {
      const fd = new FormData()
      const name = file.name || `image-${Date.now()}.png`
      fd.append('file', file, name)
      const res: any = await api.post(`/files/upload?projectId=${currentProjectId.value}`, fd)
      attachments.value.push(res.data)
    } catch {
      // 统一由 axios 拦截器提示
    } finally {
      uploading.value--
    }
  }
}

function removeAttachment(f: any) {
  attachments.value = attachments.value.filter(x => x.id !== f.id)
}

function openFile(id: number) {
  window.open(fileUrl(id), '_blank')
}

async function send() {
  if (!canSend.value) return
  const text = draft.value.trim()
  sending.value = true
  try {
    const ids = teamMode.value ? activeAgents.value.map(a => a.id) : [activeAgents.value[0].id]
    await api.post('/tasks', {
      sessionId: activeId.value,
      prompt: text,
      agentIds: ids,
      fileIds: attachments.value.map(f => f.id)
    })
    draft.value = ''
    attachments.value = []
    autoScroll.value = true
    await loadMessages()
    await loadSessions(true)
    await nextTick()
    scrollToBottom(true)
  } finally {
    sending.value = false
  }
}

async function cancelTask(t: any) {
  await api.post(`/tasks/${t.id}/cancel`)
  ElMessage.success('已发送取消信号')
  await loadMessages(true)
}

async function retryTask(t: any) {
  await api.post(`/tasks/${t.id}/retry`)
  ElMessage.success('已重新排队')
  await loadMessages(true)
}

/** 只展示最新一轮尝试的阶段：任务重试后旧阶段不再参与展示（历史用量数据仍保留） */
function latestRuns(t: any) {
  const runs = t.runs || []
  if (!runs.length) return []
  const maxAttempt = Math.max(...runs.map((r: any) => r.attempt || 1))
  return runs.filter((r: any) => (r.attempt || 1) === maxAttempt)
}

function isLastRun(t: any, r: any) {
  const runs = latestRuns(t)
  return runs.length > 0 && runs[runs.length - 1].id === r.id
}

/** 本轮真正采集到用量的阶段（null 表示未采集，不能当 0） */
function usageRows(t: any) {
  return latestRuns(t).filter((r: any) => r.inputTokens != null || r.outputTokens != null)
}

/** 汇总 token 用量：输入 / 输出 */
function usageText(t: any) {
  const rows = usageRows(t)
  if (!rows.length) return ''
  const inT = rows.reduce((s: number, r: any) => s + (r.inputTokens || 0), 0)
  const outT = rows.reduce((s: number, r: any) => s + (r.outputTokens || 0), 0)
  return `Token 输入 ${fmtNum(inT)} / 输出 ${fmtNum(outT)}`
}

/** 悬浮明细：每个智能体各自的用量、轮次与成本 */
function usageTip(t: any) {
  const rows = usageRows(t)
  const parts = rows.map((r: any) => {
    let s = `${r.agentName || '智能体'}：${fmtNum(r.inputTokens || 0)}/${fmtNum(r.outputTokens || 0)}`
    if (r.numTurns != null) s += ` · ${r.numTurns} 轮`
    if (r.costUsd != null) s += ` · $${Number(r.costUsd).toFixed(4)}`
    return s
  })
  const cost = rows.reduce((s: number, r: any) => s + (r.costUsd == null ? 0 : Number(r.costUsd)), 0)
  if (cost > 0) parts.push(`合计 $${cost.toFixed(4)}`)
  return parts.join(' ｜ ')
}

function fmtNum(n: number) {
  return (n || 0).toLocaleString('en-US')
}

function toggleRun(t: any, r: any) {
  if (!r.output || isLastRun(t, r)) return
  const key = `${t.id}-${r.id}`
  openRun.value[key] = !openRun.value[key]
}

async function toggleLogs(t: any) {  expanded.value[t.id] = !expanded.value[t.id]
  if (expanded.value[t.id]) await loadLogs(t.id)
}

async function loadLogs(taskId: number, silent = false) {
  try {
    const res: any = await api.get(`/tasks/${taskId}/logs`)
    logsCache.value[taskId] = res.data || []
  } catch {
    if (!silent) logsCache.value[taskId] = []
  }
}

/* ---------------- 实时执行过程（SSE） ---------------- */
function traceOf(taskId: number): TraceItem[] {
  return liveTrace.value[taskId] || []
}

function traceLabel(kind: string) {
  return ({
    text: '输出', tool: '工具', read: '读取', search: '搜索', edit: '编辑', create: '创建',
    run: '命令', mcp: 'MCP', think: '思考', result: '结果', info: '进度', log: '日志', error: '错误'
  } as any)[kind] || '过程'
}

/** 调用链摘要：步数 + 改动文件数 */
function traceSummary(t: any) {
  const arr = traceOf(t.id)
  const changed = arr.filter((e: any) => e.kind === 'edit' || e.kind === 'create').length
  return changed ? `${arr.length} 步 · 改动 ${changed}` : `${arr.length} 步`
}

function pushTraceItem(taskId: number, kind: string, text: string, detail?: string) {
  if (!text) return
  const arr = liveTrace.value[taskId] || (liveTrace.value[taskId] = [])
  const last = arr[arr.length - 1]
  if (kind === 'text' && !detail && last && last.kind === 'text' && !last.detail) {
    // 模型输出是流式片段，拼成一段，避免每句话一行
    last.text = (last.text + text).slice(-6000)
  } else {
    arr.push({
      kind,
      text: text.length > 3000 ? text.slice(0, 3000) + '…' : text,
      detail: detail && detail.length > 8000 ? detail.slice(0, 8000) + '…' : detail,
      open: false
    })
  }
  if (arr.length > 300) arr.splice(0, arr.length - 300)
  if (traceFollow.value[taskId] !== false) {
    nextTick(() => {
      const el = document.getElementById('trace-' + taskId)
      if (el) el.scrollTop = el.scrollHeight
    })
  }
}

/** 展开/收起一条调用链详情（工具入参或返回） */
function toggleTraceItem(e: TraceItem) {
  if (!e.detail) return
  e.open = !e.open
}

function onTraceScroll(taskId: number, ev: any) {
  const el = ev.target as HTMLElement
  traceFollow.value[taskId] = el.scrollHeight - el.scrollTop - el.clientHeight < 40
}

function ensureStream(t: any) {
  if (!t || streams.has(t.id)) return
  if (t.status !== 'RUNNING' && t.status !== 'QUEUED') return
  const token = localStorage.getItem('xharness_token') || ''
  const es = new EventSource(`/api/tasks/${t.id}/logs/stream?token=${encodeURIComponent(token)}`)
  es.addEventListener('trace', (ev: any) => {
    const data = String(ev.data || '')
    const i = data.indexOf('|')
    const kind = i > 0 ? data.slice(0, i) : 'info'
    const payload = i > 0 ? data.slice(i + 1) : data
    let text = payload
    let detail = ''
    // 工具事件后端推送的是 JSON：{"title":"工具 Read · a.txt","detail":"{完整入参}"}
    if (payload.startsWith('{')) {
      try {
        const o = JSON.parse(payload)
        text = o.title || payload
        detail = o.detail || ''
      } catch { /* 非 JSON，按纯文本展示 */ }
    }
    pushTraceItem(t.id, kind, text, detail)
  })
  es.addEventListener('log', (ev: any) => {
    const data = String(ev.data || '')
    const i = data.indexOf('|')
    const level = i > 0 ? data.slice(0, i) : 'INFO'
    const text = i > 0 ? data.slice(i + 1) : data
    pushTraceItem(t.id, level === 'ERROR' ? 'error' : 'log', text)
  })
  es.addEventListener('question', (ev: any) => {
    try {
      const q = JSON.parse(String(ev.data || ''))
      const list = questions.value[q.taskId] || (questions.value[q.taskId] = [])
      if (!list.some((x: any) => x.id === q.id)) {
        list.push(q)
        // 任务此刻已挂起等用户答复：弹窗提醒，默认选中 AI 推荐项
        openAsk(q)
      }
    } catch { /* 忽略格式异常 */ }
  })
  es.addEventListener('question_answered', (ev: any) => {
    try {
      const d = JSON.parse(String(ev.data || ''))
      removeQuestion(d.taskId, d.id)
    } catch { /* 忽略格式异常 */ }
  })
  es.addEventListener('status', () => {
    closeStream(t.id)
    loadMessages(true).catch(() => {})
  })
  es.onerror = () => closeStream(t.id)
  streams.set(t.id, es)
}

function closeStream(taskId: number) {
  const es = streams.get(taskId)
  if (es) {
    es.close()
    streams.delete(taskId)
  }
}

/** 只为当前会话里仍在执行/排队的任务建立实时流，其余关闭并清理 */
function syncStreams() {
  const pending = new Set(messages.value.filter(isPending).map(t => t.id as number))
  for (const t of messages.value) {
    if (pending.has(t.id)) ensureStream(t)
  }
  for (const id of Array.from(streams.keys())) {
    if (!pending.has(id)) closeStream(id)
  }
  // 已完成任务的调用链保留在当前会话内，方便回看；切走的会话数据才清理
  const known = new Set(messages.value.map(t => t.id as number))
  for (const key of Object.keys(liveTrace.value)) {
    if (!known.has(Number(key))) delete liveTrace.value[Number(key)]
  }
}

/* ---------------- 智能体选择 ---------------- */
function isSelected(id: number) {
  return selectedAgentIds.value.includes(id)
}

function toggleAgent(a: any) {
  const idx = selectedAgentIds.value.indexOf(a.id)
  if (idx >= 0) {
    if (selectedAgentIds.value.length === 1) return ElMessage.warning('至少保留一个智能体')
    selectedAgentIds.value.splice(idx, 1)
  } else {
    selectedAgentIds.value.push(a.id)
  }
}

function removeAgent(i: number) {
  if (activeAgents.value.length <= 1) return ElMessage.warning('至少保留一个智能体')
  selectedAgentIds.value.splice(i, 1)
}

function goAgents() {
  agentPopVisible.value = false
  router.push('/agents')
}

/* ---------------- 新建会话 ---------------- */
/** 默认智能体团队：内置「通用智能体」 */
function defaultAgentIds() {
  const a = agents.value.find((x: any) => x.name === '通用智能体' && x.builtin === 1)
    || agents.value.find((x: any) => x.name === '通用智能体')
  return a ? [a.id] : []
}

async function openNew() {
  // 默认选当前项目 + 执行员工默认自己 + 智能体默认「通用智能体」
  const defaultProjectId = currentProjectId.value
  newForm.value = {
    projectId: defaultProjectId,
    personId: defaultProjectId ? (memberMap.value[defaultProjectId]?.includes(userStore.personId) ? userStore.personId : null) : userStore.personId,
    agentIds: defaultAgentIds(),
    branchName: ''
  }
  newVisible.value = true
  if (!agents.value.length) await loadRefs()
  if (defaultProjectId && !memberMap.value[defaultProjectId]) {
    try {
      const res: any = await api.get(`/projects/${defaultProjectId}/members`)
      memberMap.value[defaultProjectId] = ((res.data || []) as any[]).map(m => m.personId)
      if (!newForm.value.personId && memberMap.value[defaultProjectId]?.includes(userStore.personId)) {
        newForm.value.personId = userStore.personId
      }
    } catch { memberMap.value[defaultProjectId] = [] }
  }
}

async function onProjectChange(pid: number) {
  newForm.value.personId = null
  if (!pid) return
  try {
    const res: any = await api.get(`/projects/${pid}/members`)
    memberMap.value[pid] = ((res.data || []) as any[]).map(m => m.personId)
  } catch {
    memberMap.value[pid] = []
  }
  // 自己在项目成员里就默认选自己
  const members = memberMap.value[pid] || []
  newForm.value.personId = members.includes(userStore.personId) ? userStore.personId : null
}

async function createSession() {
  if (!currentProjectId.value) return ElMessage.warning('请先在左上角选择项目')
  const f = newForm.value
  if (!f.personId) return ElMessage.warning('请选择执行员工')
  if (!f.agentIds.length) return ElMessage.warning('请至少选择一个智能体')
  const payload = { ...f, projectId: currentProjectId.value }
  const res: any = await api.post('/sessions', payload)
  ElMessage.success('会话已创建')
  newVisible.value = false
  await loadSessions(true)
  await selectSession(res.data.id)
}

/* ---------------- 团队设置 ---------------- */
function openTeam() {
  if (!activeSession.value) return
  teamDraft.value = (activeSession.value.team || []).map((a: any) => ({
    agentId: a.id, name: a.name, icon: a.icon, roleLabel: a.roleLabel,
    modelName: a.modelName, keyConfigured: a.keyConfigured
  }))
  addAgentId.value = null
  teamVisible.value = true
}

function addTeamAgent(id: number) {
  const a = agents.value.find(x => x.id === id)
  if (!a) return
  teamDraft.value.push({
    agentId: a.id, name: a.name, icon: a.icon || '🤖',
    roleLabel: teamDraft.value.length === 0 ? '主控' : '协作',
    modelName: a.modelName, keyConfigured: a.keyConfigured
  })
  addAgentId.value = null
}

function moveTeam(i: number, delta: number) {
  const j = i + delta
  if (j < 0 || j >= teamDraft.value.length) return
  const arr = teamDraft.value
  ;[arr[i], arr[j]] = [arr[j], arr[i]]
}

async function saveTeam() {
  const payload = teamDraft.value.map((m, i) => ({
    agentId: m.agentId,
    role: i === 0 ? 'LEAD' : 'MEMBER',
    roleLabel: m.roleLabel || (i === 0 ? '主控' : '协作'),
    ord: i
  }))
  const res: any = await api.put(`/sessions/${activeId.value}/team`, payload)
  ElMessage.success('团队已更新')
  teamVisible.value = false
  activeSession.value.team = res.data
  selectedAgentIds.value = (res.data || []).map((a: any) => a.id)
  await loadSessions(true)
}

onMounted(async () => {
  await loadRefs()
  // 初始化项目：URL 里带 projectId 就用它，否则默认第一个
  const queryPid = Number(route.query.projectId)
  currentProjectId.value = queryPid
    || sessions.value[0]?.projectId
    || projects.value[0]?.id
    || null
  await loadSessions()
  const qid = Number(route.query.sessionId)
  const target = qid || sessions.value[0]?.id
  if (target) {
    try {
      // 允许直接打开已关闭会话的历史（chat-list 只包含 ACTIVE，不能作为存在性判断）
      await selectSession(target)
    } catch {
      if (sessions.value[0]) await selectSession(sessions.value[0].id)
    }
  }
  timer = setInterval(() => {
    refreshAll().catch(() => {})
  }, 3000)
})

onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
  for (const id of Array.from(streams.keys())) closeStream(id)
})
</script>

<style scoped>
.chat-page {
  display: flex;
  gap: 12px;
  height: calc(100vh - 88px);
  min-height: 560px;
}

/* ---------- 左侧会话列表 ---------- */
.conv-pane {
  width: 268px;
  flex: 0 0 268px;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 10px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.conv-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 14px 8px;
  gap: 6px;
}
.proj-sel { flex: 1; min-width: 0; }
.proj-sel :deep(.el-select__selected-item) { font-weight: 600; color: #1f2329; font-size: 13px; }
.new-btn { color: #4e5969; }
.conv-search { padding: 0 12px 10px; }
.conv-list { flex: 1; overflow-y: auto; padding: 0 8px 8px; }
.conv-item {
  padding: 10px 10px;
  border-radius: 8px;
  cursor: pointer;
  margin-bottom: 4px;
  border: 1px solid transparent;
  transition: background 0.15s, border-color 0.15s;
  position: relative;
}
.conv-item:hover { background: #f7f8fa; }
.conv-item.active { background: #eef5ff; border-color: #c7ddff; }
.conv-item .line1 { display: flex; align-items: center; gap: 6px; }
.conv-item .conv-del {
  position: absolute; top: 8px; right: 8px; padding: 2px; border-radius: 4px;
  font-size: 14px; color: #a7abb3; opacity: 0; cursor: pointer;
  transition: opacity 0.15s, color 0.15s, background 0.15s;
}
.conv-item:hover .conv-del { opacity: 1; }
.conv-item .conv-del:hover { color: #f56c6c; background: #fef0f0; }
.conv-item:hover .time { opacity: 0; }
.conv-item .dot { width: 7px; height: 7px; border-radius: 50%; background: #c9cdd4; flex: 0 0 7px; }
.conv-item .dot.running { background: var(--wms-primary); box-shadow: 0 0 0 3px rgba(64, 158, 255, 0.18); animation: blink 1.2s infinite; }
.conv-item .dot.queued { background: #e6a23c; }
.conv-item .dot.failed { background: #f56c6c; }
.conv-item .dot.done { background: #67c23a; }
@keyframes blink { 0%, 100% { opacity: 1; } 50% { opacity: 0.35; } }
.conv-item .name { font-size: 13px; font-weight: 600; color: #1f2329; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.conv-item .time { font-size: 11px; color: #a7abb3; }
.conv-item .line2 { font-size: 11px; color: #6b7280; margin: 3px 0 4px 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.conv-item .line2 .branch { color: #9aa0a6; }
.conv-item .line3 {
  font-size: 12px; color: #6b7280; line-height: 1.45; margin-left: 13px;
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden;
}
.conv-item .line4 { display: flex; align-items: center; gap: 6px; margin: 7px 0 0 13px; }
.team-mini { display: flex; }
.mini-avatar {
  width: 18px; height: 18px; border-radius: 50%; background: #f2f3f5; font-size: 11px;
  display: inline-flex; align-items: center; justify-content: center; margin-right: -4px; border: 1px solid #fff;
}
.conv-item .meta { font-size: 11px; color: #a7abb3; flex: 1; }

/* ---------- 右侧对话 ---------- */
.chat-pane {
  flex: 1;
  min-width: 0;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 10px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.chat-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-bottom: 1px solid #f0f1f3;
  background: #fff;
}
.head-main { min-width: 0; }
.title-row { display: flex; align-items: center; gap: 8px; }
.title-row .proj { font-size: 15px; font-weight: 600; color: #1f2329; }
.title-row .sep { color: #c9cdd4; }
.title-row .person { font-size: 14px; color: #4e5969; }
.title-row .sid { font-size: 11px; color: #b3b8c0; }
.sub-row { display: flex; align-items: center; gap: 8px; margin-top: 6px; color: #8a9099; font-size: 12px; flex-wrap: wrap; }
.branch-name { background: #f5f6f7; padding: 1px 6px; border-radius: 4px; color: #4e5969; font-size: 11px; }
.divider { width: 1px; height: 12px; background: #e5e6eb; }
.team-line { display: flex; gap: 6px; flex-wrap: wrap; }
.team-chip {
  display: inline-flex; align-items: center; gap: 4px;
  border: 1px solid #e5e6eb; background: #fafbfc;
  border-radius: 999px; padding: 1px 8px 1px 4px; font-size: 11px; color: #4e5969;
}
.team-chip.lead { border-color: #c7ddff; background: #f0f7ff; }
.team-chip .ic { font-size: 12px; }
.team-chip .role { color: #8a9099; }
.team-chip .mdl { color: #a7abb3; }
.key { width: 6px; height: 6px; border-radius: 50%; background: #f56c6c; display: inline-block; }
.key.ok { background: #67c23a; }
.head-actions { display: flex; align-items: center; gap: 4px; flex: 0 0 auto; }

/* ---------- 上下文用量面板 ---------- */
.ctx-panel { padding: 2px; }
.ctx-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.ctx-title { font-size: 13px; font-weight: 600; color: #1f2329; }
.ctx-close { cursor: pointer; color: #a7abb3; font-size: 12px; }
.ctx-total { display: flex; align-items: baseline; gap: 8px; margin-bottom: 8px; }
.ctx-total .pct { font-size: 20px; font-weight: 700; color: #1f2329; }
.ctx-total .muted { font-size: 11.5px; color: #8a9099; }
.ctx-bar { display: flex; height: 8px; border-radius: 999px; overflow: hidden; background: #f2f3f5; gap: 1px; }
.ctx-bar span { display: block; height: 100%; }
.ctx-list { margin-top: 10px; display: flex; flex-direction: column; gap: 6px; }
.ctx-row { display: flex; align-items: center; gap: 8px; font-size: 12px; color: #4e5969; }
.ctx-row .dot { width: 8px; height: 8px; border-radius: 50%; flex: none; }
.ctx-row .label { flex: 1; }
.ctx-row .val { color: #8a9099; }
.ctx-empty { font-size: 12px; color: #a7abb3; padding: 8px 0; }
.seg-system { background: #8b5cf6; }
.seg-tools { background: #10b981; }
.seg-messages { background: #f59e0b; }
.seg-memory { background: #06b6d4; }
.seg-skills { background: #ec4899; }
.seg-project { background: #3b82f6; }

.msg-scroll { flex: 1; overflow-y: auto; padding: 20px 22px 8px; background: #fafbfc; scroll-behavior: smooth; }

.msg { display: flex; gap: 10px; margin-bottom: 18px; }
.msg-user { justify-content: flex-end; }
.msg-user .bubble {
  max-width: min(680px, 78%);
  background: var(--wms-primary);
  color: #fff;
  border-radius: 12px 12px 4px 12px;
  padding: 10px 14px;
  box-shadow: 0 1px 2px rgba(31, 122, 236, 0.2);
}
.msg-user .bubble .text { white-space: pre-wrap; word-break: break-word; line-height: 1.62; font-size: 13.5px; }
.msg-user .bubble .meta { font-size: 11px; opacity: 0.72; margin-top: 6px; text-align: right; }
.avatar {
  width: 30px; height: 30px; border-radius: 8px; flex: 0 0 30px;
  display: flex; align-items: center; justify-content: center; font-size: 15px;
}
.avatar.user { background: #e8f1ff; color: var(--wms-primary); font-weight: 600; font-size: 13px; }
.avatar.ai { background: #f2f3f5; border: 1px solid #ebeef5; }

.ai-body { flex: 1; min-width: 0; background: #fff; border: 1px solid #eef0f3; border-radius: 4px 12px 12px 12px; padding: 12px 14px; }
.ai-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ai-name { font-size: 13px; font-weight: 600; color: #1f2329; }
.ai-head .badge { font-size: 10.5px; color: var(--wms-primary); background: #eef5ff; border: 1px solid #d6e6ff; border-radius: 999px; padding: 0 6px; }
.ai-head .dur { font-size: 11px; color: #a7abb3; }
.ai-head .at { font-size: 11px; color: #b3b8c0; margin-left: auto; }

/* ---------- 待确认卡片（Agent 中途提问） ---------- */
.ask-card { margin: 10px 0 4px; border: 1px solid #f7e2b9; background: #fffdf7; border-radius: 10px; padding: 10px 12px; }
.ask-modal-head { display: flex; align-items: center; gap: 6px; font-size: 12.5px; color: #8a6d3b; font-weight: 600; }
.ask-modal-head .ask-agent { font-weight: 400; color: #a7abb3; font-size: 11px; }
.ask-modal-q { font-size: 14px; color: #1f2329; line-height: 1.65; margin: 10px 0 12px; white-space: pre-wrap; }
.ask-modal-opts { display: flex; flex-direction: column; align-items: stretch; gap: 8px; margin-bottom: 12px; }
.ask-modal-opt {
  display: flex; align-items: center; gap: 8px; margin-right: 0;
  border: 1px solid #e5e6eb; border-radius: 8px; padding: 8px 10px; height: auto;
}
.ask-modal-opt.is-checked { border-color: #a8c7fa; background: #f7fbff; }
.ask-modal-opt .opt-txt { flex: 1; min-width: 0; white-space: normal; line-height: 1.5; }
.ask-modal-opt :deep(.el-radio__label) { display: flex; align-items: center; gap: 8px; width: 100%; }
.ask-head { display: flex; align-items: center; gap: 6px; font-size: 12.5px; color: #8a6d3b; font-weight: 600; }
.ask-head .ask-agent { font-weight: 400; color: #a7abb3; font-size: 11px; }
.ask-item { margin-top: 8px; }
.ask-q { font-size: 13px; color: #1f2329; line-height: 1.6; white-space: pre-wrap; }
.ask-opts { display: flex; flex-direction: column; gap: 6px; margin-top: 8px; }
.ask-opt {
  display: flex; align-items: center; gap: 8px; text-align: left;
  border: 1px solid #e5e6eb; background: #fff; border-radius: 8px; padding: 7px 10px;
  font-size: 12.5px; color: #1f2329; cursor: pointer; transition: all .15s;
}
.ask-opt:hover { border-color: #a8c7fa; background: #f7fbff; }
.ask-opt.rec { border-color: #f7e2b9; background: #fffaf0; }
.ask-opt:disabled { opacity: .6; cursor: not-allowed; }
.ask-opt .idx {
  width: 18px; height: 18px; border-radius: 50%; background: #f2f3f5; color: #6b7280;
  font-size: 11px; display: inline-flex; align-items: center; justify-content: center; flex: none;
}
.ask-opt .txt { flex: 1; min-width: 0; }
.ask-opt .rec-tag {
  font-size: 10.5px; color: #b88230; background: #fdf6ec; border: 1px solid #f7e2b9;
  border-radius: 999px; padding: 0 6px;
}
.ask-free { display: flex; gap: 8px; margin-top: 8px; align-items: center; }
.ask-free :deep(.el-input) { flex: 1; }

.stages { display: flex; flex-wrap: wrap; gap: 6px; margin: 10px 0 4px; }
.stage {
  display: inline-flex; align-items: center; gap: 5px;
  border: 1px solid #e5e6eb; background: #fafbfc; border-radius: 8px;
  padding: 3px 8px; font-size: 11px; color: #4e5969;
}
.stage.running { border-color: #c7ddff; background: #f0f7ff; }
.stage.done { border-color: #d9ecd0; background: #f4fbf1; }
.stage.failed { border-color: #fbd6d6; background: #fef5f5; }
.stage .stage-name { font-weight: 500; color: #1f2329; }
.stage .stage-role { color: #8a9099; }
.stage .stage-model { color: #b3b8c0; }
.stage .ok { color: #67c23a; }
.stage .bad { color: #f56c6c; }
.stage .wait { color: #c9cdd4; }
.stage[title] { cursor: pointer; }
.stage[title]:hover { border-color: #a8c7fa; }
.stage.last { cursor: default; }
.stage.last:hover { border-color: inherit; }

.run-output { border: 1px solid #e8f0fe; background: #fbfdff; border-radius: 8px; padding: 8px 12px 10px; margin: 6px 0 4px; }
.run-output-head { display: flex; align-items: center; gap: 8px; font-size: 11.5px; color: #4e5969; }
.run-output-head .role { color: var(--wms-primary); }
.run-output-head .model { color: #a7abb3; }
.run-output-head .close { margin-left: auto; cursor: pointer; color: #a7abb3; }
.run-output .md { margin-top: 4px; font-size: 12.5px; }

.thinking { display: flex; align-items: center; gap: 8px; font-size: 12.5px; color: #6b7280; padding: 8px 0; }
.pulse {
  width: 8px; height: 8px; border-radius: 50%; background: var(--wms-primary);
  animation: pulse 1.1s infinite; box-shadow: 0 0 0 0 rgba(64, 158, 255, 0.5);
}
@keyframes pulse {
  0% { box-shadow: 0 0 0 0 rgba(64, 158, 255, 0.45); }
  70% { box-shadow: 0 0 0 8px rgba(64, 158, 255, 0); }
  100% { box-shadow: 0 0 0 0 rgba(64, 158, 255, 0); }
}
.step-count { color: #9aa0a6; }
.live-trace {
  margin-top: 4px; max-height: 240px; overflow-y: auto;
  border: 1px solid #eef0f3; background: #fafbfc; border-radius: 8px;
  padding: 8px 10px; font-size: 12px; line-height: 1.6;
}
.live-trace .tr-wrap { padding: 1px 0; }
.trace-toggle { margin-top: 8px; color: #6b7280; }
.live-trace .tr { display: flex; gap: 8px; padding: 2px 0; }
.live-trace .tr.clickable { cursor: pointer; border-radius: 4px; }
.live-trace .tr.clickable:hover { background: #f2f5f9; }
.live-trace .tr-k {
  flex: 0 0 38px; width: 38px; color: #a7abb3; font-size: 11px;
  text-align: right; user-select: none;
}
.live-trace .tr-t { flex: 1; min-width: 0; white-space: pre-wrap; word-break: break-word; color: #4b5563; }
.live-trace .tr-x { flex: 0 0 12px; color: #a7abb3; font-size: 11px; }
.live-trace .tr-detail {
  margin: 2px 0 4px 46px; padding: 6px 8px; max-height: 260px; overflow: auto;
  background: #fff; border: 1px solid #eef0f3; border-radius: 6px;
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 11px;
  color: #4b5563; white-space: pre-wrap; word-break: break-all;
}
.live-trace .tr-wrap.tool .tr-t { color: #2f6feb; }
.live-trace .tr-wrap.read .tr-t { color: #2f6feb; }
.live-trace .tr-wrap.search .tr-t { color: #0f8a8a; }
.live-trace .tr-wrap.edit .tr-t { color: #c77700; }
.live-trace .tr-wrap.create .tr-t { color: #2e9e44; }
.live-trace .tr-wrap.run .tr-t { color: #7a4bd6; }
.live-trace .tr-wrap.mcp .tr-t { color: #3b5bdb; font-weight: 500; }
.live-trace .tr-wrap.result .tr-t { color: #8a8f98; }
.live-trace .tr-wrap.think .tr-t {
  color: #9aa0a6; font-style: italic;
  display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden;
}
.live-trace .tr-wrap.info .tr-t { color: #6b7280; }
.live-trace .tr-wrap.log .tr-t { color: #8a8f98; }
.live-trace .tr-wrap.error .tr-t { color: #c45656; }
.live-trace .tr-wrap.text .tr-t { color: #1f2329; }
.err {
  display: flex; align-items: flex-start; gap: 6px; margin-top: 10px;
  background: #fef5f5; border: 1px solid #fbd6d6; color: #c45656;
  padding: 8px 10px; border-radius: 6px; font-size: 12.5px; white-space: pre-wrap;
}
.ai-foot { display: flex; align-items: center; gap: 8px; margin-top: 10px; padding-top: 8px; border-top: 1px dashed #f0f1f3; }
.ai-foot .ref { font-size: 11px; color: #a7abb3; margin-left: auto; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 45%; }
.ai-foot .usage { font-size: 11px; color: #8a9099; margin-left: 10px; white-space: nowrap; cursor: default; }
.logs {
  margin-top: 10px; background: #1d1e1f; border-radius: 8px; padding: 10px 12px;
  max-height: 320px; overflow: auto; font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 11.5px;
}
.log-line { display: flex; gap: 8px; line-height: 1.55; margin-bottom: 3px; color: #d6d6d6; }
.log-line .lv { width: 56px; flex: 0 0 56px; color: #7f8b99; }
.log-line .txt { white-space: pre-wrap; word-break: break-word; }
.log-line.success .lv { color: #7bd88f; }
.log-line.error .lv { color: #ff8a8a; }
.log-line.warn .lv { color: #ffcb6b; }
.log-line.debug .txt { color: #9aa4b2; }
.log-empty { color: #7f8b99; font-size: 11.5px; }

.chat-empty { text-align: center; padding: 48px 24px; }
.empty-icon { font-size: 40px; }
.empty-title { font-size: 16px; font-weight: 600; color: #1f2329; margin-top: 10px; }
.empty-desc { font-size: 12.5px; color: #6b7280; max-width: 520px; margin: 8px auto 0; line-height: 1.7; }
.empty-desc code { background: #f2f3f5; padding: 1px 5px; border-radius: 4px; }
.quick-tips { display: flex; flex-wrap: wrap; gap: 8px; justify-content: center; margin-top: 18px; }
.quick {
  font-size: 12px; color: #4e5969; border: 1px solid #e5e6eb; background: #fff;
  padding: 6px 10px; border-radius: 999px; cursor: pointer; transition: all 0.15s;
}
.quick:hover { border-color: #c7ddff; color: var(--wms-primary); background: #f7fbff; }

/* ---------- 输入区 ---------- */
.composer { border-top: 1px solid #f0f1f3; padding: 10px 16px 12px; background: #fff; }
.composer-agents { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 8px; }
.sel-chips { display: flex; gap: 6px; flex-wrap: wrap; }
.sel-chip {
  display: inline-flex; align-items: center; gap: 5px;
  background: #f5f7fa; border: 1px solid #e5e6eb; border-radius: 999px;
  padding: 2px 8px 2px 5px; font-size: 11.5px; color: #4e5969;
}
.sel-chip.lead { background: #eef5ff; border-color: #c7ddff; }
.sel-chip .nm { font-weight: 500; color: #1f2329; }
.sel-chip .role { color: var(--wms-primary); }
.sel-chip .mdl { color: #a7abb3; }
.sel-chip .rm { cursor: pointer; color: #a7abb3; }
.sel-chip .rm:hover { color: #f56c6c; }
.add-agent { color: #4e5969; }
.mode-switch { display: flex; align-items: center; gap: 6px; margin-left: auto; }
.mode-label { font-size: 11.5px; color: #6b7280; }

/* ---------- 附件 ---------- */
.attach-list { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 8px; }
.attach-item {
  display: flex; align-items: center; gap: 6px; max-width: 240px;
  border: 1px solid #e5e6eb; background: #fafbfc; border-radius: 8px; padding: 4px 8px 4px 4px;
}
.attach-item.uploading { color: #8a9099; font-size: 12px; padding: 6px 10px; }
.attach-img { width: 28px; height: 28px; border-radius: 6px; object-fit: cover; flex: none; }
.attach-doc {
  width: 28px; height: 28px; border-radius: 6px; background: #eef5ff; color: var(--wms-primary);
  font-size: 9px; font-weight: 600; display: flex; align-items: center; justify-content: center; flex: none;
}
.attach-name { font-size: 12px; color: #1f2329; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.attach-size { font-size: 10.5px; color: #a7abb3; white-space: nowrap; }
.attach-rm { cursor: pointer; color: #a7abb3; }
.attach-rm:hover { color: #f56c6c; }
.composer-box.drag { border-color: #a8c7fa; background: #f7fbff; }
.drag-hint { font-size: 11.5px; color: var(--wms-primary); padding: 4px 2px 0; }
.msg-files { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.msg-file-img { max-width: 180px; max-height: 140px; border-radius: 8px; cursor: zoom-in; display: block; }
.msg-file {
  display: inline-flex; align-items: center; gap: 4px; font-size: 12px; color: #fff;
  background: rgba(255, 255, 255, 0.18); border-radius: 6px; padding: 3px 8px; text-decoration: none;
}

.composer-box { border: 1px solid #e5e6eb; border-radius: 10px; padding: 8px 10px 6px; transition: border-color 0.15s; }
.composer-box:focus-within { border-color: #a8c7fa; box-shadow: 0 0 0 3px rgba(64, 158, 255, 0.08); }
.composer-box :deep(.el-textarea__inner) { border: none; box-shadow: none; padding: 2px 2px 6px; font-size: 13.5px; }
.composer-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding-top: 6px; border-top: 1px dashed #f0f1f3; }
.composer-foot .hint { font-size: 11px; color: #a7abb3; display: flex; align-items: center; gap: 4px; }
.composer-foot .hint code { color: #6b7280; }
.composer-foot .actions { display: flex; align-items: center; gap: 10px; }
.model-summary { font-size: 11px; color: #8a9099; max-width: 320px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.model-summary.warn { color: #e6a23c; }

/* ---------- 空态 ---------- */
.no-session { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; }
.no-icon { font-size: 44px; }
.no-title { font-size: 16px; font-weight: 600; color: #1f2329; }
.no-desc { font-size: 12.5px; color: #8a9099; margin-bottom: 10px; }

/* ---------- 弹层 ---------- */
.agent-pop { max-height: 420px; overflow-y: auto; }
.pop-hint { font-size: 11.5px; color: #8a9099; line-height: 1.5; margin-bottom: 8px; }
.pop-group { font-size: 11px; color: #a7abb3; margin: 10px 0 6px; }
.pop-item {
  display: flex; align-items: center; gap: 8px; padding: 7px 8px; border-radius: 8px;
  cursor: pointer; border: 1px solid transparent;
}
.pop-item:hover { background: #f7f8fa; }
.pop-item.on { background: #f0f7ff; border-color: #d6e6ff; }
.pop-item .ic { width: 26px; height: 26px; border-radius: 8px; background: #f2f3f5; display: flex; align-items: center; justify-content: center; font-size: 14px; flex: 0 0 26px; }
.pop-item .info { flex: 1; min-width: 0; }
.pop-item .nm { font-size: 12.5px; font-weight: 500; color: #1f2329; display: flex; align-items: center; gap: 6px; }
.pop-item .nm .warn { font-size: 10px; color: #e6a23c; border: 1px solid #f7e2b9; background: #fdf6ec; border-radius: 999px; padding: 0 5px; }
.pop-item .ds { font-size: 11px; color: #a7abb3; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pop-item .model-tag { font-size: 10.5px; color: #6b7280; display: inline-flex; align-items: center; gap: 4px; }
.pop-item .check { color: var(--wms-primary); }
.pop-empty { font-size: 11.5px; color: #b3b8c0; padding: 6px 8px; }
.pop-foot { border-top: 1px dashed #f0f1f3; margin-top: 8px; padding-top: 6px; text-align: right; }

.dlg-tip { font-size: 12px; color: #8a9099; line-height: 1.6; margin-bottom: 14px; }
.field-hint { font-size: 11px; color: #a7abb3; margin-top: 4px; }
.form-hint { font-size: 11px; color: #a7abb3; margin-left: 8px; }
.team-editor { border: 1px solid #f0f1f3; border-radius: 8px; padding: 10px; }
.team-row {
  display: flex; align-items: center; gap: 8px; padding: 7px 8px; border-radius: 6px; background: #fafbfc; margin-bottom: 6px;
}
.team-row.lead { background: #f0f7ff; border: 1px solid #d6e6ff; }
.team-row .ord { width: 18px; height: 18px; border-radius: 50%; background: #e5e6eb; color: #4e5969; font-size: 11px; display: flex; align-items: center; justify-content: center; }
.team-row.lead .ord { background: var(--wms-primary); color: #fff; }
.team-row .ic { font-size: 15px; }
.team-row .nm { font-size: 12.5px; font-weight: 500; color: #1f2329; min-width: 84px; }
.team-row .mdl { font-size: 11px; color: #8a9099; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.team-row .ops { display: flex; gap: 2px; flex: 0 0 auto; }
.team-empty { font-size: 12px; color: #a7abb3; padding: 8px; }

/* ---------- Markdown ---------- */
.md { font-size: 13px; color: #1f2329; line-height: 1.72; margin-top: 8px; word-break: break-word; }
.md :deep(p) { margin: 6px 0; }
.md :deep(h1), .md :deep(h2), .md :deep(h3), .md :deep(h4) { margin: 12px 0 6px; font-weight: 600; line-height: 1.4; }
.md :deep(h1) { font-size: 17px; }
.md :deep(h2) { font-size: 15.5px; }
.md :deep(h3) { font-size: 14px; }
.md :deep(h4) { font-size: 13px; }
.md :deep(ul), .md :deep(ol) { margin: 6px 0; padding-left: 20px; }
.md :deep(li) { margin: 2px 0; }
.md :deep(blockquote) { margin: 8px 0; padding: 6px 12px; border-left: 3px solid #d6e6ff; background: #f7fbff; color: #4e5969; border-radius: 0 6px 6px 0; }
.md :deep(hr) { border: none; border-top: 1px solid #f0f1f3; margin: 12px 0; }
.md :deep(a) { color: var(--wms-primary); }
.md :deep(code.md-inline) { background: #f2f3f5; padding: 1px 5px; border-radius: 4px; font-size: 12px; color: #c7254e; }
.md :deep(.md-code) { background: #1d1e1f; border-radius: 8px; overflow: hidden; margin: 8px 0; }
.md :deep(.md-code-bar) { font-size: 10.5px; color: #8b949e; padding: 5px 10px; border-bottom: 1px solid #2c2d2f; }
.md :deep(.md-code pre) { margin: 0; padding: 10px 12px; overflow-x: auto; }
.md :deep(.md-code code) { font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 11.5px; color: #d6d6d6; line-height: 1.55; }
.md :deep(table) { border-collapse: collapse; margin: 8px 0; }
.md :deep(.md-table-wrap) { overflow-x: auto; margin: 8px 0; }
.md :deep(.md-table-wrap table) { margin: 0; min-width: 100%; }
.md :deep(th) { background: #f7f8fa; font-weight: 600; white-space: nowrap; }
.md :deep(th), .md :deep(td) { border: 1px solid #e5e6eb; padding: 4px 8px; font-size: 12px; vertical-align: top; }
</style>
