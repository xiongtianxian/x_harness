<template>
  <div class="profile-page" v-loading="loading">
    <!-- 账号 + GitLab -->
    <el-card shadow="never" class="account-card">
      <template #header>
        <div class="head">
          <span>账号与 GitLab</span>
          <el-tag v-if="profile" size="small" :type="profile.admin ? 'danger' : 'info'" effect="plain">
            {{ profile.admin ? '管理员' : (profile.kind === 'VIRTUAL' ? '虚拟员工' : '普通用户') }}
          </el-tag>
        </div>
      </template>

      <div class="identity">
        <div class="avatar">{{ (profile?.name || '?').slice(0, 1) }}</div>
        <div class="who">
          <div class="name">{{ profile?.name }}</div>
          <div class="muted">{{ profile?.username ? '@' + profile.username : '无登录名' }} · ID {{ profile?.personId }}</div>
        </div>
      </div>

      <el-form label-width="110px" label-position="left" class="gitlab-form">
        <el-form-item label="GitLab 用户名">
          <el-input v-model="gitlabUser" placeholder="如 zhangsan" clearable />
        </el-form-item>
        <el-form-item label="Access Token">
          <div class="token-row">
            <el-input
              v-model="gitlabToken"
              type="password"
              show-password
              :placeholder="profile?.gitlabTokenConfigured ? '已配置，留空则保持不变' : '粘贴 GitLab 个人访问令牌'"
            />
            <el-tag v-if="profile?.gitlabTokenConfigured" size="small" type="success" effect="plain">已绑定</el-tag>
            <el-tag v-else size="small" type="info" effect="plain">未绑定</el-tag>
          </div>
          <div class="hint">
            令牌只写入中心机密钥库（DB 只存引用），用于以你的身份拉取/推送个人分支。
            需要 scope：<code>read_repository</code>、<code>write_repository</code>。
            保存时会先用该令牌检测 GitLab 连通性，检测不通过不会保存。
          </div>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" size="small" :loading="savingGitlab" @click="saveGitlab">保存</el-button>
          <el-button v-if="profile?.gitlabTokenConfigured" size="small" @click="clearGitlab">解除绑定</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 我的模型 Key -->
    <el-card shadow="never" class="key-card">
      <template #header>
        <div class="head">
          <span>我的模型 Key</span>
          <span class="muted">
            已配置 {{ keyedCount }} / {{ keys.length }} —— 智能体执行时用的是你自己的账号，平台不提供共享 Key
            <span v-if="profile?.admin" class="admin-note">（管理员同样需要配置）</span>
          </span>
        </div>
      </template>

      <el-table :data="keys" size="small" v-loading="keysLoading">
        <el-table-column label="模型" width="180">
          <template #default="{ row }">
            <div class="model-cell">
              <span class="model-name">{{ row.name }}</span>
              <span class="muted small">{{ row.provider }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="modelKey" label="模型标识" min-width="190" show-overflow-tooltip />
        <el-table-column label="我的 Key" width="150">
          <template #default="{ row }">
            <el-tag v-if="row.hasKey" size="small" type="success" effect="plain">{{ row.keyHint }}</el-tag>
            <el-tag v-else size="small" type="info" effect="plain">未配置</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="连通性" width="140">
          <template #default="{ row }">
            <el-tooltip v-if="probe[row.modelId]?.msg" :content="probe[row.modelId].msg" placement="top">
              <el-tag :type="probeType(row.modelId)" size="small" effect="plain">{{ probeLabel(row.modelId) }}</el-tag>
            </el-tooltip>
            <el-tag v-else :type="probeType(row.modelId)" size="small" effect="plain">{{ probeLabel(row.modelId) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="余额" width="200">
          <template #default="{ row }">
            <el-tooltip v-if="balance[row.modelId]?.msg" :content="balance[row.modelId].msg" placement="top">
              <span class="balance-cell">{{ balanceText(row.modelId) }}</span>
            </el-tooltip>
            <span v-else class="balance-cell">{{ balanceText(row.modelId) }}</span>
            <el-button
              size="small"
              link
              type="primary"
              :disabled="!row.hasKey || balance[row.modelId]?.state === 'running'"
              @click="queryBalance(row)"
            >查询</el-button>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="openKey(row)">{{ row.hasKey ? '更换' : '配置' }}</el-button>
            <el-button size="small" link :disabled="!row.hasKey || probe[row.modelId]?.state === 'running'" @click="runTest(row)">
              测试
            </el-button>
            <el-button v-if="row.hasKey" size="small" link type="danger" @click="removeKey(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-alert
        v-if="keyedCount === 0"
        type="warning"
        :closable="false"
        show-icon
        style="margin-top: 12px"
        title="你还没有配置任何模型 Key。未配置时提交任务会直接失败——请至少为团队里用到的模型各配一把。"
      />
    </el-card>

    <el-dialog v-model="keyVisible" :title="`配置 ${keyTarget?.name || ''} 的 API Key`" width="480px">
      <div class="hint" style="margin-bottom: 12px">
        该 Key 只属于你的账号，其他人看不到，也不会被他人使用。写入后请点「测试」确认可用。
      </div>
      <el-input v-model="keyInput" type="password" show-password placeholder="粘贴你自己在该服务商申请的 API Key" />
      <template #footer>
        <el-button @click="keyVisible = false">取消</el-button>
        <el-button type="primary" :loading="keySaving" @click="saveKey">保存并测试</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../api'

const loading = ref(false)
const profile = ref<any>(null)
const keys = ref<any[]>([])
const keysLoading = ref(false)

const gitlabUser = ref('')
const gitlabToken = ref('')
const savingGitlab = ref(false)

const keyVisible = ref(false)
const keyTarget = ref<any>(null)
const keyInput = ref('')
const keySaving = ref(false)

const probe = ref<Record<number, { state: string; msg?: string; ms?: number }>>({})
/** 余额查询结果：modelId -> 状态与展示文本（手动触发，不随页面加载自动请求） */
const balance = ref<Record<number, { state: string; text?: string; msg?: string }>>({})
const keyedCount = computed(() => keys.value.filter(k => k.hasKey).length)

function balanceText(id: number) {
  const b = balance.value[id]
  if (!b || !b.state || b.state === 'idle') return '—'
  if (b.state === 'running') return '查询中…'
  if (b.state === 'ok') return b.text || '—'
  if (b.state === 'unsupported') return '不支持查询'
  return '查询失败'
}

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

async function loadProfile() {
  loading.value = true
  try {
    const res: any = await api.get('/profile')
    profile.value = res.data
    gitlabUser.value = res.data?.gitlabUser || ''
  } finally {
    loading.value = false
  }
}

async function loadKeys() {
  keysLoading.value = true
  try {
    const res: any = await api.get('/profile/keys')
    keys.value = res.data || []
  } finally {
    keysLoading.value = false
  }
}

async function saveGitlab() {
  if (!gitlabUser.value.trim() && !gitlabToken.value.trim()) {
    return ElMessage.warning('请填写 GitLab 用户名或访问令牌')
  }
  savingGitlab.value = true
  try {
    await api.put('/profile/gitlab', {
      gitlabUser: gitlabUser.value.trim(),
      gitlabToken: gitlabToken.value.trim()
    })
    gitlabToken.value = ''
    ElMessage.success('GitLab 账号已连通并保存')
    await loadProfile()
  } finally {
    savingGitlab.value = false
  }
}

async function clearGitlab() {
  await ElMessageBox.confirm('解除后将以平台默认身份访问 GitLab，确认解除？', '提示', { type: 'warning' })
  await api.delete('/profile/gitlab')
  ElMessage.success('已解除绑定')
  await loadProfile()
}

function openKey(row: any) {
  keyTarget.value = row
  keyInput.value = ''
  keyVisible.value = true
}

async function saveKey() {
  const v = keyInput.value.trim()
  if (!v) return ElMessage.warning('请粘贴 API Key')
  keySaving.value = true
  try {
    await api.put(`/profile/keys/${keyTarget.value.modelId}`, { token: v })
    keyVisible.value = false
    keyInput.value = ''
    ElMessage.success('已保存，正在测试连通性')
    // Key 变了，旧的余额结果作废，等用户重新查询
    balance.value[keyTarget.value.modelId] = { state: 'idle' }
    await loadKeys()
    await loadProfile()
    await runTest(keyTarget.value)
  } finally {
    keySaving.value = false
  }
}

async function runTest(row: any) {
  const id = row.modelId
  probe.value[id] = { state: 'running' }
  try {
    const res: any = await api.post(`/profile/keys/${id}/test`)
    const d = res.data || {}
    probe.value[id] = { state: d.ok ? 'ok' : 'fail', msg: d.message, ms: d.latencyMs }
    if (d.ok) ElMessage.success(`${row.name}：${d.message || '可用'}`)
    else ElMessage.warning(`${row.name}：${d.message || '测试失败'}`)
  } catch (e: any) {
    probe.value[id] = { state: 'fail', msg: e?.message || '请求失败' }
  }
}

/** 用当前账号配置的 Key 查询该模型在服务商的余额 */
async function queryBalance(row: any) {
  const id = row.modelId
  balance.value[id] = { state: 'running' }
  try {
    const res: any = await api.post(`/profile/keys/${id}/balance`)
    const d = res.data || {}
    if (!d.supported) {
      balance.value[id] = { state: 'unsupported', msg: d.message }
      ElMessage.info(`${row.name}：${d.message || '该服务商不支持余额查询'}`)
      return
    }
    const text = d.amount ? `${d.amount} ${d.currency || ''}`.trim() : '—'
    const ok = !!d.amount
    balance.value[id] = { state: ok ? 'ok' : 'fail', text, msg: d.message }
    if (ok) ElMessage.success(`${row.name}：${d.message || text}`)
    else ElMessage.warning(`${row.name}：${d.message || '未返回余额'}`)
  } catch (e: any) {
    balance.value[id] = { state: 'fail', msg: e?.message || '查询失败' }
  }
}

async function removeKey(row: any) {
  await ElMessageBox.confirm(`删除你在 ${row.name} 上的 Key？删除后该模型的智能体将无法用你的账号执行。`, '提示', {
    type: 'warning'
  })
  await api.delete(`/profile/keys/${row.modelId}`)
  ElMessage.success('已删除')
  probe.value[row.modelId] = { state: 'idle' }
  balance.value[row.modelId] = { state: 'idle' }
  await loadKeys()
  await loadProfile()
}

onMounted(async () => {
  await Promise.all([loadProfile(), loadKeys()])
})
</script>

<style scoped>
.profile-page { display: flex; flex-direction: column; gap: 16px; }
.head { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.identity { display: flex; align-items: center; gap: 12px; margin-bottom: 16px; }
.avatar {
  width: 44px; height: 44px; border-radius: 10px; background: var(--wms-brand-50, #ecf5ff);
  display: flex; align-items: center; justify-content: center; font-size: 18px; font-weight: 600;
  color: var(--wms-brand-600, #409eff); flex: none;
}
.who .name { font-size: 15px; font-weight: 600; }
.muted { font-size: 12px; color: #909399; }
.small { font-size: 11px; }
.gitlab-form { max-width: 620px; }
.token-row { display: flex; align-items: center; gap: 8px; width: 100%; }
.hint { font-size: 12px; color: #909399; line-height: 1.7; margin-top: 4px; }
.admin-note { color: #e6a23c; }
.model-cell { display: flex; flex-direction: column; line-height: 1.4; }
.model-name { font-weight: 500; }
.balance-cell { font-size: 12px; color: #4e5969; margin-right: 6px; }
</style>
