<template>
  <div>
    <el-card shadow="never">
      <template #header>
        <div class="table-header">
          <span>项目列表</span>
          <el-button v-if="canManage" type="primary" size="small" @click="openCreate">新建项目</el-button>
        </div>
      </template>
      <el-table :data="projects" v-loading="loading" size="small">
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column prop="name" label="项目名" width="140" />
        <el-table-column prop="repoUrl" label="GitLab 地址" min-width="200" show-overflow-tooltip />
        <el-table-column prop="workDir" label="工作目录" min-width="180" show-overflow-tooltip />
        <el-table-column prop="docPath" label="文档目录" width="100" />
        <el-table-column label="MCP" width="80">
          <template #default="{ row }"><el-tag :type="row.dbMcpEnabled ? 'success' : 'info'" size="small">{{ row.dbMcpEnabled ? '启用' : '关闭' }}</el-tag></template>
        </el-table-column>
        <el-table-column label="操作" width="310">
          <template #default="{ row }">
            <el-button size="small" link @click="openContract(row)">契约</el-button>
            <el-button v-if="canEditRow(row)" size="small" link @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canEditRow(row)" size="small" link @click="openMembers(row)">成员</el-button>
            <template v-if="userStore.isAdmin">
              <el-button size="small" link @click="openDb(row)">业务库</el-button>
              <el-button size="small" link type="danger" @click="remove(row)">删除</el-button>
            </template>
            <span v-if="!canManage" style="color:#c0c4cc;font-size:12px">只读</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="createVisible" :title="form.id ? '编辑项目' : '新建项目'" width="560px">
      <el-form :model="form" label-width="100px">
        <el-form-item label="项目名"><el-input v-model="form.name" /></el-form-item>
        <el-form-item label="GitLab 地址"><el-input v-model="form.repoUrl" placeholder="https://gitlab.xxx.com/group/repo.git" /></el-form-item>
        <el-form-item label="默认分支"><el-input v-model="form.defaultBranch" placeholder="main" /></el-form-item>
        <el-form-item label="文档目录">
          <el-input v-model="form.docPath" placeholder="如 docs/ 或 ai/business_docs/" />
          <div class="field-hint">项目文档归档目录；契约里另有约定时以契约为准。留空默认 docs/</div>
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="createVisible = false">取消</el-button><el-button type="primary" @click="saveProject">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="contractVisible" :title="`需求契约 · ${contractProject?.name || ''}`" width="720px">
      <div class="contract-tip">需求契约是业务唯一真值；记忆与文档与之冲突时以契约为准。每次保存都会生成新版本。</div>
      <el-input v-model="contractForm.title" placeholder="契约标题，如 XX 项目需求契约" style="margin-bottom: 8px" :disabled="!contractEditable" />
      <el-input v-model="contractForm.content" type="textarea" :rows="12" :disabled="!contractEditable"
        placeholder="结构化描述：目标、范围、业务规则、约束、验收标准…" />
      <el-divider content-position="left">历史版本</el-divider>
      <div v-if="!contractData.versions.length" class="muted">还没有契约版本</div>
      <div v-for="v in contractData.versions" :key="v.id" class="contract-version">
        <el-tag size="small" :type="v.status === 'ACTIVE' ? 'success' : 'info'" effect="plain">v{{ v.version }} · {{ v.status }}</el-tag>
        <span class="cv-title">{{ v.title }}</span>
        <span class="muted">{{ v.createdAt }}</span>
      </div>
      <template #footer>
        <el-button @click="contractVisible = false">关闭</el-button>
        <el-button v-if="contractEditable" type="primary" :loading="contractSaving" @click="saveContract">发布新版本</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="dbVisible" title="业务库配置（内置 MySQL MCP）" width="560px">
      <el-form :model="dbForm" label-width="100px">
        <el-form-item label="JDBC URL"><el-input v-model="dbForm.dbUrl" placeholder="jdbc:mysql://host:3306/db" /></el-form-item>
        <el-form-item label="库名"><el-input v-model="dbForm.dbName" /></el-form-item>
        <el-form-item label="账号"><el-input v-model="dbForm.dbUser" /></el-form-item>
        <el-form-item label="密码"><el-input v-model="dbForm.dbPassword" type="password" show-password placeholder="留空表示不修改" /></el-form-item>
        <el-form-item label="启用 MCP"><el-switch v-model="dbMcpEnabled" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="testDb">测试连接</el-button>
        <el-button @click="dbVisible = false">取消</el-button>
        <el-button type="primary" @click="saveDb">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="memberVisible" title="项目成员" width="560px">
      <div class="member-add">
        <el-select v-model="memberForm.personId" placeholder="选择人员" style="width: 220px" filterable>
          <el-option v-for="p in allPersons" :key="p.id" :label="`${p.name} (${p.kind === 'VIRTUAL' ? '虚拟' : '真实'})`" :value="p.id" />
        </el-select>
        <el-select v-model="memberForm.role" style="width: 130px">
          <el-option label="DEVELOPER" value="DEVELOPER" />
          <el-option label="OWNER" value="OWNER" />
          <el-option label="VIEWER" value="VIEWER" />
        </el-select>
        <el-button type="primary" @click="addMember">添加</el-button>
      </div>
      <el-table :data="members" size="small">
        <el-table-column prop="personId" label="人员ID" width="90" />
        <el-table-column prop="role" label="角色" width="120" />
        <el-table-column label="操作"><template #default="{ row }"><el-button size="small" link type="danger" @click="removeMember(row)">移除</el-button></template></el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../api'
import { useUserStore } from '../stores/user'

const userStore = useUserStore()
const projects = ref<any[]>([])
const allPersons = ref<any[]>([])
const members = ref<any[]>([])
const loading = ref(false)
const createVisible = ref(false)
const dbVisible = ref(false)
const memberVisible = ref(false)
const dbMcpEnabled = ref(false)
const currentProject = ref<any>({})
const form = ref({ id: 0, name: '', repoUrl: '', defaultBranch: 'main', docPath: '' })
const dbForm = ref({ dbUrl: '', dbName: '', dbUser: '', dbPassword: '', dbMcpEnabled: 1 })
const memberForm = ref({ personId: null as number | null, role: 'DEVELOPER' })

/** 管理员与负责人可以新建项目 */
const canManage = computed(() => userStore.isAdmin || userStore.isLeader)
/** 编辑/成员：管理员，或该项目创建人 */
function canEditRow(row: any) {
  return userStore.isAdmin || row.ownerId === userStore.personId
}

/* ---------- 需求契约 ---------- */
const contractVisible = ref(false)
const contractProject = ref<any>(null)
const contractEditable = ref(false)
const contractSaving = ref(false)
const contractForm = ref({ title: '', content: '' })
const contractData = ref<any>({ latest: null, versions: [] })

async function openContract(row: any) {
  contractProject.value = row
  contractEditable.value = canEditRow(row)
  try {
    const res: any = await api.get(`/projects/${row.id}/contract`)
    contractData.value = res.data || { latest: null, versions: [] }
    const c = contractData.value.latest
    contractForm.value = { title: c?.title || `${row.name} 需求契约`, content: c?.content || '' }
  } catch {
    contractData.value = { latest: null, versions: [] }
    contractForm.value = { title: `${row.name} 需求契约`, content: '' }
  }
  contractVisible.value = true
}

async function saveContract() {
  if (!contractForm.value.title.trim()) return ElMessage.warning('请填写契约标题')
  if (!contractForm.value.content.trim()) return ElMessage.warning('请填写契约内容')
  contractSaving.value = true
  try {
    await api.post(`/projects/${contractProject.value.id}/contract`, contractForm.value)
    ElMessage.success('契约已发布新版本')
    const row = contractProject.value
    await openContract(row)
  } finally {
    contractSaving.value = false
  }
}

async function load() {
  loading.value = true
  try {
    const res: any = await api.get('/projects/page', { params: { current: 1, size: 100 } })
    projects.value = res.data.records
  } finally { loading.value = false }
}

function openCreate() {
  form.value = { id: 0, name: '', repoUrl: '', defaultBranch: 'main', docPath: '' }
  createVisible.value = true
}

function openEdit(row: any) {
  form.value = {
    id: row.id,
    name: row.name || '',
    repoUrl: row.repoUrl || '',
    defaultBranch: row.defaultBranch || 'main',
    docPath: row.docPath || ''
  }
  createVisible.value = true
}

async function saveProject() {
  const f = form.value
  if (!f.name.trim()) return ElMessage.warning('请填写项目名')
  if (!f.repoUrl.trim()) return ElMessage.warning('请填写 GitLab 地址')
  if (f.id) await api.put(`/projects/${f.id}`, f)
  else await api.post('/projects', f)
  ElMessage.success(f.id ? '项目已更新' : '项目已创建')
  createVisible.value = false
  load()
}

async function remove(row: any) {
  await ElMessageBox.confirm(`确认删除项目「${row.name}」？`, '提示', { type: 'warning' })
  await api.delete(`/projects/${row.id}`)
  ElMessage.success('已删除')
  load()
}

function openDb(row: any) {
  currentProject.value = row
  dbForm.value = {
    dbUrl: row.dbUrl || '', dbName: row.dbName || '', dbUser: row.dbUser || '',
    dbPassword: '', dbMcpEnabled: row.dbMcpEnabled || 0
  }
  dbMcpEnabled.value = !!row.dbMcpEnabled
  dbVisible.value = true
}

async function saveDb() {
  await api.put(`/projects/${currentProject.value.id}/db-config`, {
    ...dbForm.value, dbMcpEnabled: dbMcpEnabled.value ? 1 : 0
  })
  ElMessage.success('业务库配置已保存')
  dbVisible.value = false
  load()
}

async function testDb() {
  const payload = { ...dbForm.value, dbMcpEnabled: dbMcpEnabled.value ? 1 : 0 }
  const res: any = await api.post(`/projects/${currentProject.value.id}/db-config/test`, payload)
  if (res.data.success) ElMessage.success(`连接成功，${res.data.version || ''}`)
  else ElMessage.error(`连接失败: ${res.data.error}`)
}

async function openMembers(row: any) {
  currentProject.value = row
  const res: any = await api.get(`/projects/${row.id}/members`)
  members.value = res.data
  memberVisible.value = true
}

async function addMember() {
  if (!memberForm.value.personId) { ElMessage.warning('请选择人员'); return }
  await api.post(`/projects/${currentProject.value.id}/members`, memberForm.value)
  ElMessage.success('成员已添加')
  const res: any = await api.get(`/projects/${currentProject.value.id}/members`)
  members.value = res.data
}

async function removeMember(row: any) {
  await api.delete(`/projects/${currentProject.value.id}/members/${row.personId}`)
  const res: any = await api.get(`/projects/${currentProject.value.id}/members`)
  members.value = res.data
}

onMounted(async () => {
  await userStore.refreshPerms()
  load()
  const res: any = await api.get('/persons/list')
  allPersons.value = res.data
})
</script>

<style scoped>
.table-header { display: flex; justify-content: space-between; align-items: center; }
.member-add { display: flex; gap: 8px; margin-bottom: 16px; }
.contract-tip { font-size: 12px; color: #6e7681; margin-bottom: 10px; line-height: 1.6; }
.contract-version { display: flex; align-items: center; gap: 8px; padding: 4px 0; font-size: 12px; }
.cv-title { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.muted { color: #9aa0a6; font-size: 12px; }
.field-hint { font-size: 11px; color: #a7abb3; line-height: 1.5; margin-top: 4px; }
</style>
