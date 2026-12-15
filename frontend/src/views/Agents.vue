<template>
  <div class="agent-page">
    <!-- 左侧：智能体列表 -->
    <el-card shadow="never" class="list-card">
      <template #header>
        <div class="head">
          <span>智能体</span>
          <div class="head-right">
            <el-tooltip v-if="engine" :content="`执行引擎：${engine.executorLabel}｜我的可用模型：${engine.defaultModel || '未配置 Key'}`">
              <el-tag size="small" :type="engine.executorMode === 'orca' ? 'success' : 'info'" effect="plain">
                {{ engine.executorMode === 'orca' ? 'Orca 执行' : engine.executorLabel }}
              </el-tag>
            </el-tooltip>
            <el-button type="primary" size="small" @click="openCreate">新建</el-button>
          </div>
        </div>
      </template>

      <div v-loading="loading">
        <div
          v-for="a in agents"
          :key="a.id"
          class="agent-item"
          :class="{ active: current && current.id === a.id }"
          @click="select(a.id)"
        >
          <div class="avatar">{{ a.icon || '🤖' }}</div>
          <div class="meta">
            <div class="name">
              {{ a.name }}
              <el-tag v-if="a.builtin === 1" size="small" type="success" effect="plain">内置</el-tag>
              <el-tag v-else size="small" type="warning" effect="plain">我的</el-tag>
            </div>
            <div class="desc">{{ a.description || '未填写描述' }}</div>
            <div class="tags">
              <el-tag size="small" type="info" effect="plain">{{ a.modelName || '未绑定模型' }}</el-tag>
              <el-tag size="small" :type="a.keyConfigured ? 'success' : 'danger'" effect="plain">
                {{ a.keyConfigured ? '我的 Key 就绪' : '我的 Key 未配置' }}
              </el-tag>
              <el-tag size="small" effect="plain">{{ (a.mcpServers || []).length }} 个 MCP</el-tag>
              <el-tag size="small" effect="plain" type="warning">{{ (a.skills || []).length }} 个技能</el-tag>
            </div>
          </div>
        </div>
        <el-empty v-if="!loading && agents.length === 0" description="还没有智能体" :image-size="80" />
      </div>
    </el-card>

    <!-- 右侧：智能体配置 -->
    <el-card shadow="never" class="edit-card">
      <template #header>
        <div class="head">
          <span>
            {{ current ? current.name : '智能体配置' }}
            <el-tag v-if="current?.builtin === 1" size="small" type="success" effect="plain" style="margin-left: 6px">系统内置</el-tag>
            <el-tag v-else-if="current?.id" size="small" type="warning" effect="plain" style="margin-left: 6px">仅自己可见</el-tag>
          </span>
          <div v-if="current" class="head-right">
            <span v-if="current.id && !editable" class="readonly-hint">只读</span>
            <el-button v-if="current.id" size="small" @click="openCopy">复制为我的</el-button>
            <template v-if="editable">
              <el-button v-if="current.id" size="small" @click="reset">取消</el-button>
              <el-button v-if="current.id && current.builtin !== 1" size="small" type="danger" plain @click="remove">删除</el-button>
              <el-button size="small" type="primary" :loading="saving" @click="save">保存</el-button>
            </template>
          </div>
        </div>
      </template>

      <el-empty v-if="!current" description="请选择或新建一个智能体" />

      <div v-else class="form">
        <el-alert
          v-if="current.builtin === 1 && !editable"
          type="info"
          :closable="false"
          show-icon
          title="系统内置智能体对所有人生效，普通用户只读；需要调整请复制一份为自己的智能体。"
          style="margin-bottom: 12px"
        />
        <el-alert
          v-else-if="current.builtin !== 1 && current.id"
          type="success"
          :closable="false"
          show-icon
          title="这是你的私有智能体，只有你自己能看到和使用；执行时用你自己配置的模型 Key。"
          style="margin-bottom: 12px"
        />

        <el-form label-width="88px" label-position="left">
          <el-form-item label="名称">
            <div class="name-row">
              <el-input v-model="form.icon" style="width: 70px" maxlength="4" placeholder="图标" :disabled="!editable" />
              <el-input v-model="form.name" placeholder="如：前端重构助手" :disabled="!editable" />
            </div>
          </el-form-item>

          <el-form-item label="描述">
            <el-input v-model="form.description" placeholder="一句话说明这个智能体负责什么" :disabled="!editable" />
          </el-form-item>

          <el-form-item label="提示词">
            <el-input
              v-model="form.systemPrompt"
              type="textarea"
              :rows="12"
              resize="vertical"
              placeholder="定义角色、职责边界、产出规范。这段提示词会作为系统提示注入每次任务。"
              :disabled="!editable"
            />
            <div class="hint">提示词是这个智能体的核心：它决定 Agent 是谁、该怎么做、产出什么。</div>
          </el-form-item>

          <el-form-item label="模型">
            <el-select v-model="form.modelId" placeholder="选择模型" style="width: 100%" :disabled="!editable">
              <el-option v-for="m in models" :key="m.id" :label="`${m.name} · ${m.provider}`" :value="m.id" />
            </el-select>
            <div class="hint">
              执行时用「你」在该模型上的 API Key，与别人无关。
              <span v-if="currentModel" :class="['key-state', myKeys[currentModel.id] ? 'ok' : 'bad']">
                {{ myKeys[currentModel.id] ? '你已配置该模型的 Key' : '你还没有配置该模型的 Key，执行会失败' }}
              </span>
              <el-button link size="small" type="primary" @click="$router.push('/profile')">去个人中心配置 →</el-button>
            </div>
          </el-form-item>

          <el-form-item label="运行时">
            <div class="runtime-row">
              <el-select v-model="form.runtime" style="width: 220px" disabled>
                <el-option label="Orca 执行" value="ORCA" />
                <el-option label="本机 CLI" value="CLI" />
                <el-option label="远端 HTTP" value="API" />
              </el-select>
              <span class="hint">
                统一由平台执行引擎决定（当前：{{ engine?.executorLabel || 'Orca 执行' }}），
                智能体本身只描述「是谁、怎么想、产出什么」。
              </span>
            </div>
          </el-form-item>

          <el-form-item label="工具 · MCP">
            <div class="mcp-panel">
              <div class="mcp-head">
                <span class="muted">勾选后，该智能体执行任务时会自动注入这些 MCP</span>
                <el-button v-if="userStore.isAdmin" size="small" text type="primary" @click="$router.push('/mcp-servers')">
                  管理 MCP Servers →
                </el-button>
              </div>
              <el-checkbox-group v-model="form.mcpServerIds" :disabled="!editable">
                <el-checkbox v-for="s in mcpServers" :key="s.id" :value="s.id" :label="s.id" class="mcp-item">
                  <span class="mcp-name">{{ s.name }}</span>
                  <el-tag size="small" effect="plain" class="mcp-tag">{{ s.type }}</el-tag>
                  <span class="mcp-desc">{{ s.description }}</span>
                </el-checkbox>
              </el-checkbox-group>
              <el-empty v-if="mcpServers.length === 0" description="暂无 MCP" :image-size="60" />
            </div>
          </el-form-item>

          <el-form-item label="技能 · Skill">
            <div class="mcp-panel">
              <div class="mcp-head">
                <span class="muted">勾选后，该智能体执行时会按这些技能的方法论工作（来源见技能库）</span>
                <el-button size="small" text type="primary" @click="$router.push('/skills')">打开技能库 →</el-button>
              </div>
              <el-checkbox-group v-model="skillIds" :disabled="!editable">
                <el-checkbox v-for="s in skills" :key="s.id" :value="s.id" :label="s.id" class="mcp-item">
                  <span class="mcp-name">{{ s.name }}</span>
                  <el-tag size="small" effect="plain" class="mcp-tag">{{ s.category }}</el-tag>
                  <span class="mcp-desc">{{ s.description }}</span>
                </el-checkbox>
              </el-checkbox-group>
              <el-empty v-if="skills.length === 0" description="技能库为空" :image-size="60" />
            </div>
          </el-form-item>

          <el-form-item label="工具 · 内置">
            <el-checkbox-group v-model="builtinTools" :disabled="!editable">
              <el-checkbox v-for="t in builtinOptions" :key="t.value" :value="t.value" :label="t.value">{{ t.label }}</el-checkbox>
            </el-checkbox-group>
          </el-form-item>
        </el-form>
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../api'
import { useUserStore } from '../stores/user'

const userStore = useUserStore()

const agents = ref<any[]>([])
const models = ref<any[]>([])
const mcpServers = ref<any[]>([])
const current = ref<any>(null)
const loading = ref(false)
const engine = ref<any>(null)
const saving = ref(false)
const builtinTools = ref<string[]>([])
const skills = ref<any[]>([])
const skillIds = ref<number[]>([])
/** 模型 id → 我是否配了 Key */
const myKeys = ref<Record<number, boolean>>({})

const currentModel = computed(() => models.value.find((m: any) => m.id === form.value.modelId))
/** 后端算好的编辑权：内置看是不是管理员，私有看是不是本人 */
const editable = computed(() => !!current.value?.editable)

const builtinOptions = [
  { value: 'read', label: '阅读' },
  { value: 'edit', label: '编辑' },
  { value: 'terminal', label: '终端' },
  { value: 'preview', label: '预览' },
  { value: 'web_search', label: '联网搜索' }
]

const form = ref<any>(blank())

function blank() {
  return {
    id: 0,
    name: '',
    description: '',
    icon: '🤖',
    systemPrompt: '',
    modelId: undefined,
    runtime: 'ORCA',
    mcpServerIds: [] as number[]
  }
}

async function load() {
  loading.value = true
  try {
    const res: any = await api.get('/agents')
    agents.value = res.data || []
    if (agents.value.length && !current.value) select(agents.value[0].id)
  } finally {
    loading.value = false
  }
}

async function loadRefs() {
  const [m, s, k, pk] = await Promise.all([
    api.get('/models'),
    api.get('/mcp-servers'),
    api.get('/skills/list'),
    api.get('/profile/keys')
  ])
  models.value = (m as any).data || []
  mcpServers.value = (s as any).data || []
  skills.value = (k as any).data || []
  const map: Record<number, boolean> = {}
  for (const row of (pk as any).data || []) map[row.modelId] = !!row.hasKey
  myKeys.value = map
}

async function select(id: number) {
  const res: any = await api.get(`/agents/${id}`)
  current.value = res.data
  form.value = {
    id: res.data.id,
    name: res.data.name,
    description: res.data.description,
    icon: res.data.icon || '🤖',
    systemPrompt: res.data.systemPrompt,
    modelId: res.data.modelId,
    runtime: res.data.runtime || 'ORCA',
    mcpServerIds: [...(res.data.mcpServerIds || [])]
  }
  builtinTools.value = [...(res.data.builtinToolList || [])]
  skillIds.value = [...(res.data.skillIds || [])]
}

function reset() {
  if (current.value?.id) select(current.value.id)
}

function openCreate() {
  current.value = { id: 0, name: '新建智能体', builtin: 0, editable: true }
  form.value = blank()
  builtinTools.value = ['read', 'edit', 'terminal']
  skillIds.value = []
}

/** 内置智能体只读：复制一份成自己的私有智能体 */
function openCopy() {
  const src = current.value
  if (!src) return
  current.value = { id: 0, name: (src.name || '') + ' 副本', builtin: 0, editable: true }
  form.value = { ...form.value, id: 0, name: (src.name || '') + ' 副本' }
  ElMessage.info('已复制配置，保存后就是一个只属于你的智能体')
}

async function save() {
  if (!form.value.name) return ElMessage.warning('请填写名称')
  if (!form.value.systemPrompt) return ElMessage.warning('提示词不能为空，它定义了智能体的职责')
  const payload = {
    ...form.value,
    builtinTools: builtinTools.value.join(','),
    mcpServerIds: form.value.mcpServerIds,
    skillIds: skillIds.value
  }
  saving.value = true
  try {
    if (form.value.id) {
      await api.put(`/agents/${form.value.id}`, payload)
    } else {
      const res: any = await api.post('/agents', payload)
      form.value.id = res.data
    }
    ElMessage.success('已保存')
    await load()
    await select(form.value.id)
  } finally {
    saving.value = false
  }
}

async function remove() {
  await ElMessageBox.confirm(`删除智能体「${current.value.name}」？删除后不可恢复。`, '提示', { type: 'warning' })
  await api.delete(`/agents/${current.value.id}`)
  ElMessage.success('已删除')
  current.value = null
  await load()
}

onMounted(async () => {
  api.get('/system/info').then((r: any) => (engine.value = r.data)).catch(() => {})
  await loadRefs()
  await load()
})
</script>

<style scoped>
.agent-page { display: grid; grid-template-columns: 320px 1fr; gap: 16px; align-items: start; }
.list-card, .edit-card { min-height: calc(100vh - 120px); }
.head { display: flex; justify-content: space-between; align-items: center; }
.head-right { display: flex; align-items: center; gap: 8px; }
.readonly-hint { font-size: 12px; color: #c0c4cc; }
.runtime-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.runtime-row .hint { margin-top: 0; max-width: 420px; }
.agent-item { display: flex; gap: 10px; padding: 10px; border-radius: 8px; cursor: pointer; transition: background .15s; }
.agent-item:hover { background: #f5f7fa; }
.agent-item.active { background: #ecf5ff; }
.avatar { width: 34px; height: 34px; border-radius: 8px; background: #f0f2f5; display: flex; align-items: center; justify-content: center; font-size: 18px; flex: none; }
.meta { min-width: 0; }
.name { font-size: 14px; font-weight: 500; display: flex; align-items: center; gap: 6px; }
.desc { font-size: 12px; color: #909399; margin: 2px 0 6px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tags { display: flex; gap: 6px; flex-wrap: wrap; }
.form { padding-top: 4px; }
.name-row { display: flex; gap: 8px; width: 100%; }
.hint { font-size: 12px; color: #909399; line-height: 1.6; margin-top: 4px; }
.key-state.ok { color: #67c23a; }
.key-state.bad { color: #e6a23c; }
.mcp-panel { width: 100%; border: 1px solid #ebeef5; border-radius: 8px; padding: 12px; }
.mcp-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.muted { font-size: 12px; color: #909399; }
.mcp-item { display: flex; align-items: center; width: 100%; margin: 0 0 6px; }
.mcp-name { font-weight: 500; margin-right: 6px; }
.mcp-tag { margin-right: 8px; }
.mcp-desc { font-size: 12px; color: #909399; }
</style>
