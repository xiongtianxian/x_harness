<template>
  <div class="page">
    <el-alert type="info" :closable="false" show-icon
      title="记忆是即时召回线索，不是第二套知识库：正文请写进 docs/（Git），记忆只存简短结论并指向文档；与需求契约冲突时以契约为准。"
      style="margin-bottom: 12px" />

    <el-tabs v-model="tab" @tab-change="onTabChange">
      <!-- 概览 -->
      <el-tab-pane label="概览" name="overview">
        <el-row :gutter="12" class="stats">
          <el-col :span="6"><el-card shadow="never"><div class="stat"><div class="label">待审核</div><div class="value">{{ stats.pending }}</div></div></el-card></el-col>
          <el-col :span="6"><el-card shadow="never"><div class="stat"><div class="label">有效项目记忆</div><div class="value">{{ stats.approved }}</div></div></el-card></el-col>
          <el-col :span="6"><el-card shadow="never"><div class="stat"><div class="label">我的个人记忆</div><div class="value">{{ stats.personal }}</div></div></el-card></el-col>
          <el-col :span="6"><el-card shadow="never" class="stat-card" @click="showConflicts"><div class="stat"><div class="label">疑似契约冲突</div><div class="value">{{ stats.conflict }}</div><div class="hint">点击查看</div></div></el-card></el-col>
        </el-row>

        <el-card shadow="never">
          <template #header><span>检索测试（召回预览）</span></template>
          <div class="filters">
            <el-select v-model="query.projectId" placeholder="选择项目" style="width: 220px" filterable>
              <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
            <el-input v-model="query.q" placeholder="输入任务描述/关键词" style="width: 300px" clearable />
            <el-input-number v-model="query.topK" :min="1" :max="20" />
            <el-switch v-model="query.includePersonal" active-text="含我的个人记忆" />
            <el-button type="primary" :loading="retrieving" @click="runRetrieve">检索</el-button>
          </div>
          <el-table :data="retrieved" size="small" empty-text="暂无召回结果">
            <el-table-column prop="score" label="相似度" width="80" />
            <el-table-column label="类型" width="90">
              <template #default="{ row }"><el-tag size="small" effect="plain">{{ typeLabel(row.memoryType) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="title" label="标题" width="180" show-overflow-tooltip />
            <el-table-column prop="content" label="结论" min-width="280" show-overflow-tooltip />
            <el-table-column prop="refDoc" label="关联文档" width="160" show-overflow-tooltip />
            <el-table-column prop="sourceType" label="来源" width="80" />
          </el-table>
        </el-card>
      </el-tab-pane>

      <!-- 待审核 -->
      <el-tab-pane label="待审核" name="pending">
        <el-card shadow="never">
          <template #header>
            <div class="head">
              <span>项目记忆提案（仅负责人/管理员可审核）</span>
              <el-button size="small" @click="loadPending">刷新</el-button>
            </div>
          </template>
          <el-table :data="pendingList" v-loading="loading" size="small" empty-text="暂无待审核提案">
            <el-table-column prop="title" label="标题" width="180" show-overflow-tooltip />
            <el-table-column prop="content" label="结论" min-width="260" show-overflow-tooltip />
            <el-table-column prop="tags" label="标签" width="150" />
            <el-table-column prop="refDoc" label="关联文档" width="150" show-overflow-tooltip />
            <el-table-column label="来源" width="110">
              <template #default="{ row }">{{ row.sourceType }}<span v-if="row.sourceTaskId"> #{{ row.sourceTaskId }}</span></template>
            </el-table-column>
            <el-table-column prop="createdAt" label="提交时间" width="160" />
            <el-table-column label="操作" width="200">
              <template #default="{ row }">
                <el-button size="small" link type="primary" @click="detail(row)">详情</el-button>
                <template v-if="canManage">
                  <el-button size="small" link type="success" @click="approve(row)">通过</el-button>
                  <el-button size="small" link type="danger" @click="reject(row)">驳回</el-button>
                </template>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>

      <!-- 项目记忆 -->
      <el-tab-pane label="项目记忆" name="project">
        <el-card shadow="never">
          <template #header>
            <div class="head">
              <span>项目记忆</span>
              <el-button type="primary" size="small" @click="openForm('PROJECT')">新增项目记忆</el-button>
            </div>
          </template>
          <div class="filters">
            <el-select v-model="filterProjectId" placeholder="全部项目" clearable style="width: 200px" @change="loadProjectMemories">
              <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
            <el-select v-model="filterStatus" placeholder="全部状态" clearable style="width: 140px" @change="loadProjectMemories">
              <el-option label="待审核" value="PENDING" /><el-option label="已生效" value="APPROVED" />
              <el-option label="已驳回" value="REJECTED" /><el-option label="已归档" value="ARCHIVED" /><el-option label="已失效" value="INVALID" />
            </el-select>
            <el-select v-model="filterSort" placeholder="排序" clearable style="width: 150px" @change="loadProjectMemories">
              <el-option label="最新优先" value="" />
              <el-option label="召回少 → 多" value="recallAsc" />
            </el-select>
            <el-switch v-model="filterConflict" active-text="仅看疑似冲突" @change="loadProjectMemories" />
            <el-button size="small" @click="loadProjectMemories">刷新</el-button>
          </div>
          <el-table :data="projectList" v-loading="loading" size="small" empty-text="暂无项目记忆">
            <el-table-column prop="title" label="标题" width="180" show-overflow-tooltip />
            <el-table-column label="状态" width="100">
              <template #default="{ row }"><el-tag size="small" :type="statusType(row.status)" effect="plain">{{ statusLabel(row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column label="版本" width="70"><template #default="{ row }">v{{ row.version }}</template></el-table-column>
            <el-table-column prop="content" label="结论" min-width="240" show-overflow-tooltip />
            <el-table-column prop="tags" label="标签" width="140" />
            <el-table-column prop="recallCount" label="召回" width="70" />
            <el-table-column label="冲突" width="80">
              <template #default="{ row }"><el-tag v-if="row.conflictFlag === 1" size="small" type="warning" effect="plain">疑似</el-tag><span v-else class="muted">—</span></template>
            </el-table-column>
            <el-table-column label="操作" :width="canManage ? 320 : 80">
              <template #default="{ row }">
                <el-button size="small" link @click="detail(row)">详情</el-button>
                <template v-if="canManage">
                  <el-button v-if="row.status === 'APPROVED'" size="small" link @click="openEdit(row)">编辑</el-button>
                  <el-button v-if="row.status === 'APPROVED' && row.conflictFlag === 1" size="small" link type="success" @click="resolveConflict(row)">无冲突</el-button>
                  <el-button v-if="row.status === 'APPROVED'" size="small" link type="warning" @click="markInvalid(row)">失效</el-button>
                  <el-button v-if="row.status === 'APPROVED'" size="small" link @click="archive(row)">归档</el-button>
                </template>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>

      <!-- 个人记忆 -->
      <el-tab-pane label="个人记忆" name="personal">
        <el-card shadow="never">
          <template #header>
            <div class="head">
              <span>我的个人记忆（仅自己可见）</span>
              <el-button type="primary" size="small" @click="openForm('PERSONAL')">新增个人记忆</el-button>
            </div>
          </template>
          <el-table :data="personalList" v-loading="loading" size="small" empty-text="还没有个人记忆">
            <el-table-column prop="title" label="标题" width="200" show-overflow-tooltip />
            <el-table-column label="状态" width="100">
              <template #default="{ row }"><el-tag size="small" :type="statusType(row.status)" effect="plain">{{ statusLabel(row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="content" label="结论" min-width="300" show-overflow-tooltip />
            <el-table-column prop="tags" label="标签" width="160" />
            <el-table-column prop="recallCount" label="召回" width="70" />
            <el-table-column prop="refDoc" label="关联文档" width="160" show-overflow-tooltip />
            <el-table-column label="操作" width="260">
              <template #default="{ row }">
                <el-button size="small" link @click="detail(row)">详情</el-button>
                <template v-if="row.status === 'PENDING'">
                  <!-- Agent 提交的个人记忆需要本人审核后才生效 -->
                  <el-button size="small" link type="success" @click="approve(row)">通过</el-button>
                  <el-button size="small" link type="danger" @click="reject(row)">驳回</el-button>
                </template>
                <template v-else>
                  <el-button size="small" link @click="openEdit(row)">编辑</el-button>
                  <el-button size="small" link type="danger" @click="remove(row)">删除</el-button>
                </template>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>

      <!-- 配置（仅管理员） -->
      <el-tab-pane v-if="userStore.isAdmin" label="配置" name="config">
        <el-card shadow="never">
          <template #header><span>记忆运行配置（仅管理员）</span></template>
          <el-form :model="configForm" label-width="150px" style="max-width: 620px">
            <el-form-item label="任务记忆保留天数">
              <el-input-number v-model="configForm.taskMemoryTtlDays" :min="1" :max="365" />
              <span class="muted" style="margin-left: 8px">过期后由定时任务自动清理</span>
            </el-form-item>
            <el-form-item label="默认召回条数">
              <el-input-number v-model="configForm.recallTopK" :min="1" :max="20" />
              <span class="muted" style="margin-left: 8px">任务执行前注入 prompt 的记忆上限</span>
            </el-form-item>
            <el-form-item label="自动审核">
              <el-switch v-model="configForm.autoApprove" />
              <span class="muted" style="margin-left: 8px">开启后项目记忆提案直接生效（保留审计记录）</span>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="savingConfig" @click="saveConfig">保存配置</el-button>
            </el-form-item>
          </el-form>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <!-- 新建 / 编辑 -->
    <el-dialog v-model="formVisible" :title="form.id ? '编辑记忆（生成新版本）' : (form.memoryType === 'PERSONAL' ? '新增个人记忆' : '新增项目记忆')" width="600px">
      <el-form :model="form" label-width="96px">
        <el-form-item v-if="form.memoryType === 'PROJECT'" label="所属项目">
          <el-select v-model="form.projectId" placeholder="选择项目" style="width: 100%" :disabled="!!form.id">
            <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="标题"><el-input v-model="form.title" maxlength="120" show-word-limit /></el-form-item>
        <el-form-item label="结论">
          <el-input v-model="form.content" type="textarea" :rows="5" maxlength="2000" show-word-limit
            placeholder="只写简短结论（≤2000 字）；完整设计/决策请写入 docs/，这里用「关联文档」指向它" />
        </el-form-item>
        <el-form-item label="标签"><el-input v-model="form.tags" placeholder="逗号分隔，如 架构,权限" /></el-form-item>
        <el-form-item label="关联文档"><el-input v-model="form.refDoc" placeholder="如 docs/auth-design.md" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveForm">保存</el-button>
      </template>
    </el-dialog>

    <!-- 详情 -->
    <el-dialog v-model="detailVisible" title="记忆详情" width="680px">
      <template v-if="detailData.memory">
        <div class="detail-head">
          <span class="dt">{{ detailData.memory.title }}</span>
          <el-tag size="small" :type="statusType(detailData.memory.status)" effect="plain">{{ statusLabel(detailData.memory.status) }}</el-tag>
          <el-tag size="small" effect="plain">v{{ detailData.memory.version }}</el-tag>
          <el-tag v-if="detailData.memory.conflictFlag === 1" size="small" type="warning" effect="plain">疑似契约冲突</el-tag>
        </div>
        <div class="detail-body">{{ detailData.memory.content }}</div>
        <div v-if="detailData.memory.refDoc" class="muted">关联文档：{{ detailData.memory.refDoc }}（正文以 Git 文档为准）</div>
        <div v-if="detailData.memory.conflictNote" class="conflict">⚠ {{ detailData.memory.conflictNote }}</div>
        <el-divider content-position="left">版本链</el-divider>
        <div v-for="v in detailData.versions" :key="v.id" class="version-row">
          <el-tag size="small" effect="plain">v{{ v.version }}</el-tag>
          <span class="vtitle">{{ v.title }}</span>
          <span class="muted">{{ statusLabel(v.status) }} · {{ v.createdAt }}</span>
        </div>
        <el-divider content-position="left">审计日志</el-divider>
        <div v-for="a in detailData.audits" :key="a.id" class="version-row">
          <el-tag size="small" type="info" effect="plain">{{ a.action }}</el-tag>
          <span class="vtitle">{{ a.remark || '' }}</span>
          <span class="muted">{{ a.createdAt }}</span>
        </div>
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
const canManage = computed(() => userStore.isAdmin || userStore.isLeader)
const tab = ref('overview')
const loading = ref(false)
const saving = ref(false)
const retrieving = ref(false)

const stats = ref<any>({ pending: 0, approved: 0, personal: 0, conflict: 0 })
const projects = ref<any[]>([])
const pendingList = ref<any[]>([])
const projectList = ref<any[]>([])
const personalList = ref<any[]>([])
const retrieved = ref<any[]>([])
const filterProjectId = ref<number | null>(null)
const filterStatus = ref('')
const filterSort = ref('')
const filterConflict = ref(false)
const configForm = ref({ taskMemoryTtlDays: 30, recallTopK: 5, autoApprove: false })
const savingConfig = ref(false)
const query = ref({ projectId: null as number | null, q: '', topK: 5, includePersonal: true })

const formVisible = ref(false)
const form = ref<any>(blank('PROJECT'))
const detailVisible = ref(false)
const detailData = ref<any>({ memory: null, versions: [], audits: [] })

function blank(type: string) {
  return { id: 0, memoryType: type, projectId: null as number | null, title: '', content: '', tags: '', refDoc: '' }
}

function typeLabel(t: string) {
  return t === 'PERSONAL' ? '个人' : t === 'PROJECT' ? '项目' : '任务'
}

function statusLabel(s: string) {
  return ({ PENDING: '待审核', APPROVED: '已生效', REJECTED: '已驳回', ARCHIVED: '已归档', INVALID: '已失效' } as any)[s] || s
}

function statusType(s: string) {
  if (s === 'APPROVED') return 'success'
  if (s === 'PENDING') return 'warning'
  if (s === 'REJECTED') return 'danger'
  return 'info'
}

async function loadStats() {
  try {
    const res: any = await api.get('/memory/stats')
    stats.value = res.data || {}
  } catch { /* 接口异常已由拦截器提示 */ }
}

async function loadPending() {
  loading.value = true
  try {
    const res: any = await api.get('/memory/list', { params: { memoryType: 'PROJECT', status: 'PENDING', size: 50 } })
    pendingList.value = res.data.records || []
  } catch { /* 已提示 */ } finally { loading.value = false }
}

async function loadProjectMemories() {
  loading.value = true
  try {
    const res: any = await api.get('/memory/list', {
      params: {
        memoryType: 'PROJECT', projectId: filterProjectId.value || undefined,
        status: filterStatus.value || undefined, sort: filterSort.value || undefined,
        conflictOnly: filterConflict.value || undefined, size: 50
      }
    })
    projectList.value = res.data.records || []
  } catch { /* 已提示 */ } finally { loading.value = false }
}

async function loadPersonal() {
  loading.value = true
  try {
    const res: any = await api.get('/memory/list', { params: { memoryType: 'PERSONAL', size: 50 } })
    personalList.value = res.data.records || []
  } catch { /* 已提示 */ } finally { loading.value = false }
}

function onTabChange(name: string) {
  if (name === 'pending') loadPending()
  if (name === 'project') loadProjectMemories()
  if (name === 'personal') loadPersonal()
  if (name === 'config') loadConfig()
}

/** 概览里的「疑似契约冲突」卡片：跳到项目记忆并只筛冲突项 */
function showConflicts() {
  tab.value = 'project'
  filterConflict.value = true
  loadProjectMemories()
}

/** 记忆运行配置（仅管理员可见） */
async function loadConfig() {
  try {
    const res: any = await api.get('/memory/config')
    const d = res.data || {}
    configForm.value = {
      taskMemoryTtlDays: d.taskMemoryTtlDays ?? 30,
      recallTopK: d.recallTopK ?? 5,
      autoApprove: d.autoApprove === 1
    }
  } catch { /* 已提示 */ }
}

async function saveConfig() {
  savingConfig.value = true
  try {
    await api.put('/memory/config', {
      taskMemoryTtlDays: configForm.value.taskMemoryTtlDays,
      recallTopK: configForm.value.recallTopK,
      autoApprove: configForm.value.autoApprove
    })
    ElMessage.success('配置已保存')
  } finally {
    savingConfig.value = false
  }
}

function openForm(type: string) {
  form.value = blank(type)
  formVisible.value = true
}

function openEdit(row: any) {
  form.value = {
    id: row.id, memoryType: row.memoryType, projectId: row.projectId,
    title: row.title, content: row.content, tags: row.tags || '', refDoc: row.refDoc || ''
  }
  formVisible.value = true
}

async function saveForm() {
  const f = form.value
  if (!f.title.trim()) return ElMessage.warning('请填写标题')
  if (!f.content.trim()) return ElMessage.warning('请填写结论')
  if (f.memoryType === 'PROJECT' && !f.projectId) return ElMessage.warning('请选择项目')
  saving.value = true
  try {
    if (f.id) {
      await api.put(`/memory/update/${f.id}`, { title: f.title, content: f.content, tags: f.tags, refDoc: f.refDoc })
    } else {
      await api.post('/memory/proposal', {
        memoryType: f.memoryType, projectId: f.projectId, title: f.title, content: f.content,
        tags: f.tags, refDoc: f.refDoc, sourceType: 'MANUAL'
      })
    }
    ElMessage.success(f.id ? '已生成新版本' : (f.memoryType === 'PROJECT' ? '提案已提交，等待负责人审核' : '已保存'))
    formVisible.value = false
    refreshCurrent()
  } finally { saving.value = false }
}

async function approve(row: any) {
  await api.put(`/memory/review/${row.id}`, { approve: true })
  ElMessage.success('已通过，记忆生效')
  refreshCurrent()
}

async function reject(row: any) {
  const { value } = await ElMessageBox.prompt('驳回原因', '驳回记忆提案', { inputPlaceholder: '说明为什么不采纳', confirmButtonText: '驳回', cancelButtonText: '取消' })
  await api.put(`/memory/review/${row.id}`, { approve: false, remark: value })
  ElMessage.success('已驳回')
  refreshCurrent()
}

async function markInvalid(row: any) {
  const { value } = await ElMessageBox.prompt('失效原因（可选）', '标记失效', { inputValue: '', confirmButtonText: '确认失效', cancelButtonText: '取消' })
  await api.put(`/memory/mark-invalid/${row.id}`, { remark: value })
  ElMessage.success('已标记失效')
  refreshCurrent()
}

async function archive(row: any) {
  await ElMessageBox.confirm(`归档记忆「${row.title}」？归档后不再被召回。`, '归档', { type: 'warning' })
  await api.put(`/memory/archive/${row.id}`, {})
  ElMessage.success('已归档')
  refreshCurrent()
}

/** 人工核对后确认与契约不冲突，清除冲突标记 */
async function resolveConflict(row: any) {
  const { value } = await ElMessageBox.prompt('核对说明（可选）', '确认与契约不冲突', {
    inputValue: '', confirmButtonText: '确认无冲突', cancelButtonText: '取消'
  })
  await api.put(`/memory/conflict/${row.id}`, { remark: value })
  ElMessage.success('已清除冲突标记')
  refreshCurrent()
}

async function remove(row: any) {
  await ElMessageBox.confirm(`删除个人记忆「${row.title}」？`, '删除', { type: 'warning' })
  await api.delete(`/memory/${row.id}`)
  ElMessage.success('已删除')
  refreshCurrent()
}

async function detail(row: any) {
  const res: any = await api.get(`/memory/detail/${row.id}`)
  const audits: any = await api.get(`/memory/audit/${row.id}`)
  detailData.value = { memory: res.data.memory, versions: res.data.versions || [], audits: audits.data || [] }
  detailVisible.value = true
}

async function runRetrieve() {
  if (!query.value.projectId) return ElMessage.warning('请选择项目')
  retrieving.value = true
  try {
    const res: any = await api.post('/memory/retrieve', {
      projectId: query.value.projectId, query: query.value.q,
      topK: query.value.topK, includePersonal: query.value.includePersonal
    })
    retrieved.value = res.data || []
  } finally { retrieving.value = false }
}

function refreshCurrent() {
  loadStats()
  if (tab.value === 'pending') loadPending()
  if (tab.value === 'project') loadProjectMemories()
  if (tab.value === 'personal') loadPersonal()
}

onMounted(async () => {
  await userStore.refreshPerms()
  await loadStats()
  try {
    const res: any = await api.get('/projects/list')
    projects.value = res.data || []
  } catch { /* 忽略 */ }
})
</script>

<style scoped>
.page { display: flex; flex-direction: column; gap: 12px; }
.stats { margin-bottom: 12px; }
.stat-card { cursor: pointer; }
.stat-card:hover { border-color: var(--el-color-primary-light-5); }
.stat .hint { color: var(--el-color-primary); font-size: 12px; margin-top: 4px; }
.stat .label { color: #6e7681; font-size: 13px; }
.stat .value { font-size: 26px; font-weight: 600; margin-top: 6px; }
.head { display: flex; justify-content: space-between; align-items: center; }
.filters { display: flex; gap: 8px; align-items: center; margin-bottom: 12px; flex-wrap: wrap; }
.muted { color: #9aa0a6; font-size: 12px; }
.detail-head { display: flex; gap: 8px; align-items: center; margin-bottom: 8px; }
.dt { font-weight: 600; font-size: 15px; }
.detail-body { white-space: pre-wrap; line-height: 1.7; background: #f7f9fb; border-radius: 6px; padding: 10px 12px; margin-bottom: 8px; }
.conflict { color: #c98a2b; font-size: 12px; margin-top: 6px; }
.version-row { display: flex; gap: 8px; align-items: center; padding: 4px 0; font-size: 12px; }
.vtitle { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
