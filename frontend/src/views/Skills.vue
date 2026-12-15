<template>
  <div class="skill-page">
    <!-- 左：技能库 -->
    <el-card shadow="never" class="list-card">
      <template #header>
        <div class="head">
          <span>技能库</span>
          <div class="head-right">
            <el-select v-model="category" size="small" style="width: 110px" placeholder="全部">
              <el-option label="全部" value="" />
              <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
            </el-select>
            <el-button v-if="userStore.isAdmin" type="primary" size="small" @click="openCreate">新建</el-button>
          </div>
        </div>
      </template>

      <div v-loading="loading" class="skill-list">
        <div
          v-for="s in filtered"
          :key="s.id"
          class="skill-item"
          :class="{ active: current && current.id === s.id }"
          @click="select(s.id)"
        >
          <div class="skill-main">
            <div class="line1">
              <span class="name">{{ s.name }}</span>
              <el-tag size="small" effect="plain" :type="catType(s.category)">{{ s.category }}</el-tag>
            </div>
            <div class="desc">{{ s.description }}</div>
            <div class="line3">
              <span class="repo" v-if="s.sourceRepo">⌥ {{ s.sourceRepo }}</span>
              <span class="agents">
                <el-tag v-for="n in s.agentNames" :key="n" size="small" effect="plain" type="success" class="agent-chip">{{ n }}</el-tag>
                <span v-if="!s.agentNames || !s.agentNames.length" class="muted">未启用</span>
              </span>
            </div>
          </div>
        </div>
        <el-empty v-if="!loading && filtered.length === 0" description="没有匹配的技能" :image-size="80" />
      </div>
    </el-card>

    <!-- 右：技能详情 -->
    <el-card shadow="never" class="edit-card">
      <template #header>
        <div class="head">
          <span>{{ current ? current.name : '技能详情' }}</span>
          <div v-if="current && userStore.isAdmin">
            <el-button size="small" @click="reset">取消</el-button>
            <el-button size="small" type="primary" :loading="saving" @click="save">保存</el-button>
          </div>
        </div>
      </template>

      <el-empty v-if="!current" description="选择左侧一个技能查看详情" />

      <div v-else class="form">
        <el-form label-width="88px" label-position="left">
          <el-form-item label="名称">
            <div class="name-row">
              <el-input v-model="form.name" style="width: 220px" :disabled="!userStore.isAdmin" />
              <el-tag size="small" effect="plain">{{ form.keyName }}</el-tag>
            </div>
          </el-form-item>

          <el-form-item label="分类">
            <el-radio-group v-model="form.category" :disabled="!userStore.isAdmin">
              <el-radio-button v-for="c in categories" :key="c" :value="c" :label="c">{{ c }}</el-radio-button>
            </el-radio-group>
          </el-form-item>

          <el-form-item label="说明">
            <el-input v-model="form.description" type="textarea" :rows="2" :disabled="!userStore.isAdmin" />
          </el-form-item>

          <el-form-item label="使用说明">
            <el-input
              v-model="form.usageHint"
              type="textarea"
              :rows="4"
              :disabled="!userStore.isAdmin"
              placeholder="写给模型看：什么情况下用这个技能、按什么步骤做"
            />
            <div class="hint">这段文字会在该智能体执行任务时注入提示词，是技能真正生效的地方。</div>
          </el-form-item>

          <el-form-item label="来源">
            <div class="src-row">
              <el-input v-model="form.sourceRepo" placeholder="owner/repo" style="width: 200px" :disabled="!userStore.isAdmin" />
              <el-input v-model="form.sourcePath" placeholder="仓库内路径" style="width: 220px" :disabled="!userStore.isAdmin" />
              <el-link v-if="current.sourceUrl" :href="current.sourceUrl" target="_blank" type="primary">在 GitHub 查看 ↗</el-link>
            </div>
          </el-form-item>

          <el-form-item label="启用智能体">
            <div class="agent-panel">
              <div class="muted">勾选后，该智能体执行任务时会加载这个技能的方法论</div>
              <el-checkbox-group v-model="agentIds" :disabled="!userStore.isAdmin">
                <el-checkbox v-for="a in agents" :key="a.id" :value="a.id" :label="a.id">
                  <span class="agent-label">{{ a.icon }} {{ a.name }}</span>
                  <el-tag size="small" effect="plain" class="ml6">{{ a.modelName || '未绑定模型' }}</el-tag>
                </el-checkbox>
              </el-checkbox-group>
            </div>
          </el-form-item>

          <el-form-item label="SKILL.md">
            <div class="content-panel">
              <div class="content-head">
                <span class="muted">
                  启用后自动同步到 <code>~/.orca/skills/{{ form.keyName }}/SKILL.md</code>，Orca 原生可识别
                </span>
                <el-button size="small" text type="primary" @click="contentOpen = !contentOpen">
                  {{ contentOpen ? '收起' : '查看原文' }}
                </el-button>
              </div>
              <pre v-if="contentOpen" class="content">{{ current.content || '（该技能暂无原文，仅按使用说明注入）' }}</pre>
            </div>
          </el-form-item>
        </el-form>
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import api from '../api'
import { useUserStore } from '../stores/user'

const userStore = useUserStore()
const loading = ref(false)
const saving = ref(false)
const skills = ref<any[]>([])
const agents = ref<any[]>([])
const current = ref<any>(null)
const category = ref('')
const contentOpen = ref(false)
const form = ref<any>({})
const agentIds = ref<number[]>([])

const categories = ['需求', '研发', '审查', '测试', '通用']

const filtered = computed(() =>
  category.value ? skills.value.filter((s) => s.category === category.value) : skills.value
)

function catType(c: string) {
  return ({ 需求: 'warning', 研发: 'primary', 审查: 'danger', 测试: 'success', 通用: 'info' } as any)[c] || 'info'
}

async function load() {
  loading.value = true
  try {
    const [k, a]: any[] = await Promise.all([api.get('/skills/list'), api.get('/agents')])
    skills.value = k.data || []
    agents.value = a.data || []
    if (skills.value.length && !current.value) select(skills.value[0].id)
  } finally {
    loading.value = false
  }
}

async function select(id: number) {
  const res: any = await api.get(`/skills/${id}`)
  current.value = res.data
  form.value = {
    id: res.data.id,
    keyName: res.data.keyName,
    name: res.data.name,
    category: res.data.category,
    description: res.data.description,
    usageHint: res.data.usageHint,
    sourceRepo: res.data.sourceRepo,
    sourcePath: res.data.sourcePath
  }
  agentIds.value = [...(res.data.agentIds || [])]
  contentOpen.value = false
}

function reset() {
  if (current.value) select(current.value.id)
}

function openCreate() {
  current.value = { id: 0, content: '', sourceUrl: '' }
  form.value = {
    id: 0,
    keyName: '',
    name: '',
    category: '通用',
    description: '',
    usageHint: '',
    sourceRepo: '',
    sourcePath: ''
  }
  agentIds.value = []
  contentOpen.value = false
}

async function save() {
  if (!form.value.name) return ElMessage.warning('请填写名称')
  if (!form.value.keyName) return ElMessage.warning('请填写 keyName（英文标识，用作技能目录名）')
  if (!form.value.usageHint) return ElMessage.warning('请填写使用说明，否则技能无法生效')
  saving.value = true
  try {
    let id = form.value.id
    if (id) {
      await api.put(`/skills/${id}`, form.value)
    } else {
      const res: any = await api.post('/skills', form.value)
      id = res.data
    }
    // 同步「哪些智能体启用」
    const before: number[] = [...(current.value?.agentIds || [])]
    const after = agentIds.value
    const changed = new Set<number>([...before, ...after])
    for (const aid of changed) {
      const agent = agents.value.find((a) => a.id === aid)
      if (!agent) continue
      const nowHas = after.includes(aid)
      const hadBefore = before.includes(aid)
      if (nowHas === hadBefore) continue
      const ids: number[] = [...(agent.skillIds || [])]
      const next = nowHas ? [...ids, id] : ids.filter((x) => x !== id)
      await api.put(`/skills/agent/${aid}`, { skillIds: [...new Set(next)] })
    }
    ElMessage.success('已保存')
    current.value = null
    await load()
    await select(id)
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.skill-page { display: grid; grid-template-columns: 380px 1fr; gap: 16px; align-items: start; }
.list-card, .edit-card { min-height: calc(100vh - 120px); }
.head { display: flex; justify-content: space-between; align-items: center; }
.head-right { display: flex; align-items: center; gap: 8px; }
.skill-item { padding: 10px; border-radius: 8px; cursor: pointer; }
.skill-item:hover { background: #f5f7fa; }
.skill-item.active { background: #ecf5ff; }
.line1 { display: flex; align-items: center; gap: 8px; }
.name { font-weight: 600; }
.desc { font-size: 12px; color: #606266; margin: 4px 0 6px; line-height: 1.5; }
.line3 { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12px; }
.repo { color: #909399; }
.agent-chip { margin-right: 4px; }
.muted { color: #909399; font-size: 12px; }
.ml6 { margin-left: 6px; }
.name-row { display: flex; align-items: center; gap: 10px; }
.src-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.agent-panel { width: 100%; }
.agent-label { margin-right: 6px; }
.content-panel { width: 100%; }
.content-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px; }
.content { background: #f7f8fa; border: 1px solid #ebeef5; border-radius: 6px; padding: 12px; max-height: 420px; overflow: auto; font-size: 12px; line-height: 1.6; white-space: pre-wrap; }
.hint { font-size: 12px; color: #909399; line-height: 1.6; margin-top: 4px; }
</style>
