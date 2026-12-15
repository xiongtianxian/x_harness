<template>
  <div class="page">
    <el-alert type="info" :closable="false" show-icon>
      <template #title>
        系统模型全员可用；你自己添加的模型仅自己可见。API Key 属于每个人自己，请到
        <el-link type="primary" :underline="false" @click="$router.push('/profile')">个人中心 → 我的模型 Key</el-link>
        各自配置，任务执行时使用发起人的 Key。
      </template>
    </el-alert>

    <!-- 我的模型 -->
    <el-card shadow="never">
      <template #header>
        <div class="head">
          <span>我的模型<em class="sub">（仅自己可见）</em></span>
          <div class="actions">
            <el-button v-if="myList.length" size="small" :loading="testingAll" @click="testAll(myList)">测试全部</el-button>
            <el-button type="primary" size="small" @click="openCreate(false)">添加模型</el-button>
          </div>
        </div>
      </template>

      <el-table :data="myList" v-loading="loading" size="small" empty-text="还没有自己添加的模型，点击右上角「添加模型」">
        <el-table-column prop="name" label="模型" width="170" />
        <el-table-column prop="provider" label="服务商" width="120" />
        <el-table-column prop="modelKey" label="模型标识" min-width="200" show-overflow-tooltip />
        <el-table-column prop="apiBase" label="API Base" min-width="200" show-overflow-tooltip />
        <el-table-column label="连通性（我的 Key）" width="160">
          <template #default="{ row }">
            <el-tooltip v-if="probe[row.id]?.msg" :content="probe[row.id].msg" placement="top">
              <el-tag :type="probeType(row.id)" size="small" effect="plain">{{ probeLabel(row.id) }}</el-tag>
            </el-tooltip>
            <el-tag v-else :type="probeType(row.id)" size="small" effect="plain">{{ probeLabel(row.id) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="170">
          <template #default="{ row }">
            <el-button size="small" link :disabled="probe[row.id]?.state === 'running'" @click="runTest(row)">测试</el-button>
            <el-button size="small" link @click="edit(row)">编辑</el-button>
            <el-button size="small" link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 系统模型 -->
    <el-card shadow="never">
      <template #header>
        <div class="head">
          <span>系统模型<em class="sub">（全员可用，管理员维护）</em></span>
          <div class="actions">
            <el-button v-if="systemList.length" size="small" :loading="testingAll" @click="testAll(systemList)">测试全部</el-button>
            <el-button v-if="userStore.isAdmin" type="primary" size="small" @click="openCreate(true)">添加系统模型</el-button>
          </div>
        </div>
      </template>

      <el-table :data="systemList" v-loading="loading" size="small" empty-text="暂无系统模型">
        <el-table-column prop="name" label="模型" width="170">
          <template #default="{ row }">
            <span>{{ row.name }}</span>
            <el-tag v-if="row.builtin === 1" size="small" type="success" effect="plain" style="margin-left: 6px">内置</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="provider" label="服务商" width="120" />
        <el-table-column prop="modelKey" label="模型标识" min-width="200" show-overflow-tooltip />
        <el-table-column prop="apiBase" label="API Base" min-width="200" show-overflow-tooltip />
        <el-table-column label="连通性（我的 Key）" width="160">
          <template #default="{ row }">
            <el-tooltip v-if="probe[row.id]?.msg" :content="probe[row.id].msg" placement="top">
              <el-tag :type="probeType(row.id)" size="small" effect="plain">{{ probeLabel(row.id) }}</el-tag>
            </el-tooltip>
            <el-tag v-else :type="probeType(row.id)" size="small" effect="plain">{{ probeLabel(row.id) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" :width="userStore.isAdmin ? 170 : 80">
          <template #default="{ row }">
            <el-button size="small" link :disabled="probe[row.id]?.state === 'running'" @click="runTest(row)">测试</el-button>
            <template v-if="userStore.isAdmin">
              <el-button size="small" link @click="edit(row)">编辑</el-button>
              <el-button v-if="row.builtin !== 1" size="small" link type="danger" @click="remove(row)">删除</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="visible" :title="dialogTitle" width="520px">
      <el-form :model="form" label-width="96px">
        <el-form-item label="显示名"><el-input v-model="form.name" placeholder="如 DeepSeek-V3" /></el-form-item>
        <el-form-item label="服务商">
          <el-input v-model="form.provider" placeholder="如 DeepSeek" />
          <div class="hint">服务商决定注入哪个环境变量（DEEPSEEK_API_KEY / OPENAI_API_KEY …）</div>
        </el-form-item>
        <el-form-item label="模型标识">
          <el-input v-model="form.modelKey" placeholder="provider/model，如 deepseek/deepseek-chat" />
        </el-form-item>
        <el-form-item label="API Base">
          <el-input v-model="form.apiBase" placeholder="如 https://api.deepseek.com" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../api'
import { useUserStore } from '../stores/user'

const userStore = useUserStore()
const list = ref<any[]>([])
const loading = ref(false)
const visible = ref(false)
const form = ref<any>(blank())

/** 每个模型的连通性探测状态：idle 未测 / running 检测中 / ok 可用 / fail 不通 */
const probe = ref<Record<number, { state: string; msg?: string; ms?: number }>>({})
const testingAll = ref(false)

/** 自己添加的模型 vs 系统模型（ownerId 为空） */
const myList = computed(() => list.value.filter((m: any) => m.ownerId && m.ownerId === userStore.personId))
const systemList = computed(() => list.value.filter((m: any) => !m.ownerId))
const dialogTitle = computed(() => {
  if (form.value.id) return '编辑模型'
  return form.value.system ? '添加系统模型' : '添加模型'
})

function probeType(id: number) {
  const s = probe.value[id]?.state
  if (s === 'ok') return 'success'
  if (s === 'fail') return 'danger'
  if (s === 'running') return 'warning'
  return 'info'
}

function probeLabel(id: number) {
  const p = probe.value[id]
  if (!p || !p.state || p.state === 'idle') return '未测'
  if (p.state === 'running') return '检测中…'
  if (p.state === 'ok') return p.ms != null ? `可用 ${p.ms}ms` : '可用'
  return '不通'
}

async function runTest(row: any) {
  probe.value[row.id] = { state: 'running' }
  try {
    const res: any = await api.post(`/models/${row.id}/test`)
    const d = res.data || {}
    probe.value[row.id] = { state: d.ok ? 'ok' : 'fail', msg: d.message, ms: d.latencyMs }
    if (d.ok) ElMessage.success(`${row.name}：${d.message || '可用'}`)
    else ElMessage.warning(`${row.name}：${d.message || '测试失败'}`)
  } catch (e: any) {
    probe.value[row.id] = { state: 'fail', msg: e?.message || '请求失败' }
  }
  return probe.value[row.id].state === 'ok'
}

/** 串行跑，避免同时打多个服务商触发限流 */
async function testAll(rows: any[]) {
  testingAll.value = true
  try {
    for (const m of rows) await runTest(m)
    const ok = rows.filter(m => probe.value[m.id]?.state === 'ok').length
    ElMessage.info(`测试完成：${ok}/${rows.length} 可用（用的是你自己的 Key）`)
  } finally {
    testingAll.value = false
  }
}

function blank() {
  return { id: 0, name: '', provider: '', modelKey: '', apiBase: '', system: false }
}

async function load() {
  loading.value = true
  try {
    const res: any = await api.get('/models')
    list.value = res.data || []
  } finally {
    loading.value = false
  }
}

function openCreate(system: boolean) {
  form.value = { ...blank(), system }
  visible.value = true
}

function edit(row: any) {
  form.value = { ...row, system: false }
  visible.value = true
}

async function save() {
  const f = form.value
  if (!f.name.trim()) return ElMessage.warning('请填写显示名')
  if (!f.modelKey.trim()) return ElMessage.warning('请填写模型标识 provider/model')
  const body = { name: f.name.trim(), provider: f.provider, modelKey: f.modelKey.trim(), apiBase: f.apiBase }
  if (f.id) await api.put(`/models/${f.id}`, body)
  else await api.post('/models', body, { params: { system: !!f.system } })
  ElMessage.success('已保存')
  visible.value = false
  load()
}

async function remove(row: any) {
  await ElMessageBox.confirm(`确认删除模型「${row.name}」？`, '提示', { type: 'warning' })
  await api.delete(`/models/${row.id}`)
  ElMessage.success('已删除')
  delete probe.value[row.id]
  load()
}

onMounted(load)
</script>

<style scoped>
.page { display: flex; flex-direction: column; gap: 16px; }
.head { display: flex; justify-content: space-between; align-items: center; }
.actions { display: flex; align-items: center; }
.sub { font-style: normal; font-size: 12px; font-weight: 400; color: #909399; margin-left: 6px; }
.hint { font-size: 12px; color: #909399; line-height: 1.6; margin-top: 4px; }
</style>
