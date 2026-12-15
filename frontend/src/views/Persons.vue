<template>
  <div>
    <el-card shadow="never">
      <template #header>
        <div class="table-header">
          <div class="filters">
            <el-select v-model="filterKind" placeholder="全部类型" clearable style="width: 140px" @change="load">
              <el-option label="真实员工" value="REAL" />
              <el-option label="虚拟员工" value="VIRTUAL" />
            </el-select>
          </div>
          <el-button type="primary" size="small" @click="openCreate">新建人员</el-button>
        </div>
      </template>
      <el-table :data="persons" v-loading="loading" size="small">
        <el-table-column prop="id" label="ID" width="60" />
        <el-table-column prop="name" label="姓名" width="120" />
        <el-table-column prop="kind" label="类型" width="100">
          <template #default="{ row }"><el-tag :type="row.kind === 'VIRTUAL' ? 'warning' : 'primary'" size="small">{{ row.kind === 'VIRTUAL' ? '虚拟员工' : '真实员工' }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="username" label="登录名" width="110" />
        <el-table-column label="负责人" width="90">
          <template #default="{ row }">
            <el-tag v-if="row.leader === 1" size="small" type="danger" effect="plain">负责人</el-tag>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column prop="gitlabUser" label="GitLab 用户" width="130" />
        <el-table-column prop="gitlabTokenRef" label="Token" width="100">
          <template #default="{ row }"><span v-if="row.gitlabTokenRef">{{ row.gitlabTokenRef }}</span><span v-else style="color:#c0c4cc">未配置</span></template>
        </el-table-column>
        <el-table-column label="操作" width="330">
          <template #default="{ row }">
            <el-button size="small" link @click="openGitlab(row)">配置 GitLab 账号</el-button>
            <el-button size="small" link @click="openEdit(row)">编辑</el-button>
            <el-button v-if="row.kind === 'REAL'" size="small" link @click="resetPassword(row)">重置密码</el-button>
            <el-button size="small" link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-model:current-page="page" :page-size="10" :total="total" layout="total, prev, pager, next" @current-change="load" style="margin-top: 12px; justify-content: flex-end" />
    </el-card>

    <el-dialog v-model="createVisible" title="新建人员" width="520px">
      <el-form :model="form" label-width="100px">
        <el-form-item label="姓名"><el-input v-model="form.name" /></el-form-item>
        <el-form-item label="类型">
          <el-radio-group v-model="form.kind">
            <el-radio-button value="REAL">真实员工（可登录）</el-radio-button>
            <el-radio-button value="VIRTUAL">虚拟员工</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.kind === 'REAL'" label="登录名"><el-input v-model="form.username" /></el-form-item>
        <el-form-item v-if="form.kind === 'REAL'" label="密码"><el-input v-model="form.password" type="password" show-password /></el-form-item>
        <el-form-item v-if="form.kind === 'REAL'" label="负责人">
          <el-switch v-model="form.leader" :active-value="1" :inactive-value="0" />
          <span class="hint">负责人可新建项目，并管理自己创建的项目</span>
        </el-form-item>
        <el-form-item label="GitLab 用户"><el-input v-model="form.gitlabUser" placeholder="对应 GitLab 用户名" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="createVisible = false">取消</el-button><el-button type="primary" @click="create">确定</el-button></template>
    </el-dialog>

    <el-dialog v-model="editVisible" title="编辑人员" width="520px">
      <el-form :model="editForm" label-width="100px">
        <el-form-item label="姓名"><el-input v-model="editForm.name" /></el-form-item>
        <el-form-item label="类型">
          <el-radio-group v-model="editForm.kind">
            <el-radio-button value="REAL">真实员工（可登录）</el-radio-button>
            <el-radio-button value="VIRTUAL">虚拟员工</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="editForm.kind === 'REAL'" label="登录名"><el-input v-model="editForm.username" /></el-form-item>
        <el-form-item v-if="editForm.kind === 'REAL'" label="负责人">
          <el-switch v-model="editForm.leader" :active-value="1" :inactive-value="0" />
          <span class="hint">负责人可新建项目，并管理自己创建的项目</span>
        </el-form-item>
        <el-form-item label="GitLab 用户"><el-input v-model="editForm.gitlabUser" placeholder="对应 GitLab 用户名" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="editVisible = false">取消</el-button><el-button type="primary" @click="saveEdit">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="tokenVisible" title="配置 GitLab 账号" width="480px">
      <div class="tip">提交 GitLab 用户名与个人访问令牌；令牌明文只存中心机密钥库，数据库仅保存引用名，身份归属到该人员。</div>
      <el-form :model="tokenForm" label-width="100px">
        <el-form-item label="GitLab 用户"><el-input v-model="tokenForm.gitlabUser" placeholder="对应 GitLab 用户名" /></el-form-item>
        <el-form-item label="Access Token"><el-input v-model="tokenForm.gitlabToken" type="password" show-password placeholder="个人访问令牌" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="tokenVisible = false">取消</el-button><el-button type="primary" @click="saveToken">保存</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../api'

const DEFAULT_PASSWORD = '83754648'

const persons = ref<any[]>([])
const loading = ref(false)
const page = ref(1)
const total = ref(0)
const filterKind = ref('')
const createVisible = ref(false)
const editVisible = ref(false)
const tokenVisible = ref(false)
const currentPerson = ref<any>({})
const form = ref({ name: '', kind: 'VIRTUAL', username: '', password: '', leader: 0, gitlabUser: '' })
const editForm = ref({ id: 0, name: '', kind: 'VIRTUAL', username: '', leader: 0, gitlabUser: '' })
const tokenForm = ref({ gitlabUser: '', gitlabToken: '' })

async function load() {
  loading.value = true
  try {
    const res: any = await api.get('/persons/page', { params: { kind: filterKind.value || undefined, current: page.value, size: 10 } })
    persons.value = res.data.records
    total.value = res.data.total
  } finally { loading.value = false }
}

function openCreate() {
  form.value = { name: '', kind: 'VIRTUAL', username: '', password: '', leader: 0, gitlabUser: '' }
  createVisible.value = true
}

async function create() {
  const body: any = { name: form.value.name, kind: form.value.kind, gitlabUser: form.value.gitlabUser }
  if (form.value.kind === 'REAL') {
    body.username = form.value.username
    body.password = form.value.password
    body.leader = String(form.value.leader)
  }
  await api.post('/persons', body)
  ElMessage.success('人员已创建')
  createVisible.value = false
  load()
}

function openEdit(row: any) {
  editForm.value = {
    id: row.id,
    name: row.name || '',
    kind: row.kind,
    username: row.username || '',
    leader: row.leader ?? 0,
    gitlabUser: row.gitlabUser || ''
  }
  editVisible.value = true
}

async function saveEdit() {
  const f = editForm.value
  if (!f.name.trim()) return ElMessage.warning('请填写姓名')
  if (f.kind === 'REAL' && !f.username.trim()) return ElMessage.warning('真实员工必须填写登录名')
  await api.put(`/persons/${f.id}`, {
    name: f.name,
    kind: f.kind,
    username: f.kind === 'REAL' ? f.username : '',
    leader: f.kind === 'REAL' ? String(f.leader) : '0',
    gitlabUser: f.gitlabUser
  })
  ElMessage.success('人员已更新')
  editVisible.value = false
  load()
}

async function resetPassword(row: any) {
  try {
    await ElMessageBox.confirm(`确定将「${row.name}」的密码重置为 ${DEFAULT_PASSWORD} 吗？`, '重置密码', {
      type: 'warning',
      confirmButtonText: '确定重置',
      cancelButtonText: '取消'
    })
  } catch { return }
  await api.post(`/persons/${row.id}/reset-password`)
  ElMessage.success(`密码已重置为 ${DEFAULT_PASSWORD}`)
}

function openGitlab(row: any) {
  currentPerson.value = row
  tokenForm.value = { gitlabUser: row.gitlabUser || '', gitlabToken: '' }
  tokenVisible.value = true
}

async function saveToken() {
  if (!tokenForm.value.gitlabToken) return ElMessage.warning('请输入 Access Token')
  await api.post(`/persons/${currentPerson.value.id}/token`, tokenForm.value)
  ElMessage.success('GitLab 账号与 Token 已保存到密钥库')
  tokenVisible.value = false
  load()
}

async function remove(row: any) {
  await api.delete(`/persons/${row.id}`)
  ElMessage.success('已删除')
  load()
}

onMounted(load)
</script>

<style scoped>
.table-header { display: flex; justify-content: space-between; align-items: center; }
.tip { font-size: 12px; color: #909399; margin-bottom: 16px; }
.hint { font-size: 12px; color: #909399; margin-left: 8px; }
.muted { color: #c0c4cc; font-size: 12px; }
</style>
