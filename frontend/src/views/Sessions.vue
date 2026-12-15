<template>
  <div>
    <el-card shadow="never">
      <template #header>
        <div class="table-header">
          <span>会话列表（一人 × 一项目 × 一个分支）</span>
          <div class="head-actions">
            <el-switch v-model="includeClosed" active-text="含已关闭" size="small" @change="reload" />
            <el-button type="primary" size="small" @click="openCreate">新建会话</el-button>
          </div>
        </div>
      </template>
      <el-table :data="sessions" v-loading="loading" size="small">
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column prop="projectName" label="项目" width="140" />
        <el-table-column prop="personName" label="人员" width="120" />
        <el-table-column prop="personKind" label="类型" width="90">
          <template #default="{ row }"><el-tag :type="row.personKind === 'VIRTUAL' ? 'warning' : 'primary'" size="small">{{ row.personKind === 'VIRTUAL' ? '虚拟' : '真实' }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="branchName" label="个人分支" min-width="180" show-overflow-tooltip />
        <el-table-column label="智能体团队" min-width="220">
          <template #default="{ row }">
            <span class="team-cell">
              <span v-for="(a, i) in row.team || []" :key="a.id" class="team-pill" :class="{ lead: i === 0 }">
                {{ a.icon }} {{ a.name }}
                <em>{{ a.roleLabel }}</em>
                <i class="key" :class="{ ok: a.keyConfigured }" :title="a.keyConfigured ? '你的 Key 已配置' : '你的 Key 未配置'"></i>
              </span>
              <span v-if="!(row.team || []).length" class="muted">未绑定</span>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="任务" width="140">
          <template #default="{ row }"><span style="color:var(--wms-primary)">{{ row.runningTasks }}</span> 运行 / {{ row.queuedTasks }} 排队</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="90">
          <template #default="{ row }"><el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">{{ row.status }}</el-tag></template>
        </el-table-column>
        <el-table-column label="操作" width="200">
          <template #default="{ row }">
            <el-button size="small" link @click="viewTasks(row)">任务</el-button>
            <el-button size="small" link @click="showMergeStatus(row)">合并状态</el-button>
            <el-button v-if="row.status === 'ACTIVE'" size="small" link type="danger" @click="close(row)">关闭</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-model:current-page="page" :page-size="10" :total="total" layout="total, prev, pager, next" @current-change="load" style="margin-top: 12px; justify-content: flex-end" />
    </el-card>

    <el-dialog v-model="visible" title="新建会话" width="520px">
      <div class="tip">会话 = 一人 × 一项目 × 一个个人分支。同一会话下任务严格串行执行。</div>
      <el-form :model="form" label-width="100px">
        <el-form-item label="项目"><el-select v-model="form.projectId" placeholder="选择项目" style="width:100%"><el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" /></el-select></el-form-item>
        <el-form-item label="人员"><el-select v-model="form.personId" placeholder="选择人员" style="width:100%" filterable><el-option v-for="p in persons" :key="p.id" :label="`${p.name} (${p.kind === 'VIRTUAL' ? '虚拟' : '真实'})`" :value="p.id" /></el-select></el-form-item>
        <el-form-item label="智能体团队">
          <el-select v-model="form.agentIds" multiple placeholder="按顺序选择，第一个为主控" style="width:100%">
            <el-option v-for="a in agents" :key="a.id" :label="`${a.icon || '🤖'} ${a.name} · ${a.modelName || '未绑定模型'}`" :value="a.id" />
          </el-select>
          <div class="field-hint">选择顺序即协作顺序；每个智能体使用自己绑定的模型与 Key</div>
        </el-form-item>
        <el-form-item label="个人分支"><el-input v-model="form.branchName" placeholder="留空自动生成 agent/{personId}/p{projectId}" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="visible = false">取消</el-button><el-button type="primary" @click="create">确定</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../api'
import { useUserStore } from '../stores/user'

const router = useRouter()
const userStore = useUserStore()
const sessions = ref<any[]>([])
const projects = ref<any[]>([])
const persons = ref<any[]>([])
const agents = ref<any[]>([])
const loading = ref(false)
const includeClosed = ref(false)
const page = ref(1)
const total = ref(0)
const visible = ref(false)
const form = ref({ projectId: null as number | null, personId: null as number | null, agentIds: [] as number[], branchName: '' })

async function load() {
  loading.value = true
  try {
    const res: any = await api.get('/sessions/page', {
      params: { current: page.value, size: 10, includeClosed: includeClosed.value }
    })
    sessions.value = res.data.records
    total.value = res.data.total
  } finally { loading.value = false }
}
function reload() { page.value = 1; load() }
/** 默认智能体团队：内置「通用智能体」 */
function defaultAgentIds() {
  const a = agents.value.find((x: any) => x.name === '通用智能体' && x.builtin === 1)
    || agents.value.find((x: any) => x.name === '通用智能体')
  return a ? [a.id] : []
}

function openCreate() {
  // 执行员工默认选自己（真实员工登录人）
  const self = persons.value.some(p => p.id === userStore.personId) ? userStore.personId : null
  form.value = { projectId: null, personId: self, agentIds: defaultAgentIds(), branchName: '' }
  visible.value = true
}
async function create() {
  if (!form.value.agentIds.length) return ElMessage.warning('请至少选择一个智能体')
  await api.post('/sessions', form.value)
  ElMessage.success('会话已创建'); visible.value = false; load()
}
async function close(row: any) { await api.post(`/sessions/${row.id}/close`); ElMessage.success('已关闭'); load() }

/** 分支相对主干的合并状态：提醒及时线下合并，保证团队上下文统一 */
async function showMergeStatus(row: any) {
  const res: any = await api.get(`/sessions/${row.id}/merge-status`)
  const d = res.data || {}
  if (!d.available) {
    ElMessage.info(d.message || '暂无分支状态')
    return
  }
  const tip = d.merged
    ? '该分支没有待合并提交。'
    : '还有提交未合入主干，请尽快在 GitLab 合并，其他人才能看到最新上下文。'
  await ElMessageBox.alert(
    `<div>分支：<b>${d.branch}</b></div>
     <div>主干基线：${d.base}</div>
     <div>领先主干 <b>${d.ahead}</b> 个提交，落后主干 <b>${d.behind}</b> 个提交</div>
     <div style="margin-top:6px">${tip}</div>`,
    '分支合并状态',
    { dangerouslyUseHTMLString: true, type: d.merged ? 'success' : 'warning' }
  )
}
function viewTasks(row: any) { router.push({ path: '/tasks', query: { sessionId: String(row.id) } }) }

onMounted(async () => {
  load()
  const [p, ps, a] = await Promise.all([api.get('/projects/list'), api.get('/persons/list'), api.get('/agents')])
  projects.value = p.data; persons.value = ps.data; agents.value = a.data
})
</script>

<style scoped>
.table-header { display: flex; justify-content: space-between; align-items: center; }
.head-actions { display: flex; align-items: center; gap: 12px; }
.tip { font-size: 12px; color: #909399; margin-bottom: 16px; }
.field-hint { font-size: 11px; color: #a7abb3; margin-top: 4px; }
.team-cell { display: flex; flex-wrap: wrap; gap: 4px; }
.team-pill {
  font-size: 11px; color: #4e5969; background: #f5f7fa; border: 1px solid #e5e6eb;
  border-radius: 999px; padding: 0 8px; display: inline-flex; align-items: center; gap: 4px;
}
.team-pill.lead { background: #eef5ff; border-color: #c7ddff; }
.team-pill em { font-style: normal; color: #8a9099; }
.team-pill .key { width: 6px; height: 6px; border-radius: 50%; background: #f56c6c; display: inline-block; }
.team-pill .key.ok { background: #67c23a; }
.muted { color: #b3b8c0; font-size: 12px; }
</style>
