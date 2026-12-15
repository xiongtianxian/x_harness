<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>MCP Servers</span>
        <el-button v-if="canManage" type="primary" size="small" @click="openCreate">添加 MCP Server</el-button>
      </div>
    </template>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="MCP 是可复用的工具服务：注册一次，被任意智能体勾选后即在该智能体执行任务时注入。管理员与项目负责人可配置，普通用户只读。"
      style="margin-bottom: 12px"
    />

    <el-table :data="list" v-loading="loading" size="small">
      <el-table-column prop="name" label="名称" width="180">
        <template #default="{ row }">
          <span>{{ row.name }}</span>
          <el-tag v-if="row.builtin === 1" size="small" type="success" effect="plain" style="margin-left: 6px">内置</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="type" label="类型" width="90" />
      <el-table-column label="启动方式 / 地址" min-width="260">
        <template #default="{ row }">
          <span v-if="row.type === 'STDIO'">{{ row.command }} {{ row.argsJson || '' }}</span>
          <span v-else class="url">{{ row.url }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="scope" label="作用域" width="100" />
      <el-table-column prop="description" label="说明" min-width="200" show-overflow-tooltip />
      <el-table-column label="操作" width="180">
        <template #default="{ row }">
          <el-button
            v-if="canManage"
            size="small"
            link
            :loading="testingId === row.id"
            @click="testRow(row)"
          >测试连接</el-button>
          <template v-if="canManage && row.builtin !== 1">
            <el-button size="small" link @click="edit(row)">编辑</el-button>
            <el-button size="small" link type="danger" @click="remove(row)">删除</el-button>
          </template>
          <span v-if="!canManage || row.builtin === 1" class="muted">只读</span>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="visible" :title="form.id ? '编辑 MCP Server' : '添加 MCP Server'" width="560px">
      <el-form :model="form" label-width="96px">
        <el-form-item label="名称"><el-input v-model="form.name" placeholder="如 mysql / playwright / filesystem" /></el-form-item>
        <el-form-item label="说明"><el-input v-model="form.description" /></el-form-item>
        <el-form-item label="类型">
          <el-radio-group v-model="form.type">
            <el-radio value="STDIO">STDIO（本地进程）</el-radio>
            <el-radio value="SSE">SSE（远程端点）</el-radio>
          </el-radio-group>
        </el-form-item>
        <template v-if="form.type === 'STDIO'">
          <el-form-item label="命令"><el-input v-model="form.command" placeholder="如 npx / uvx" /></el-form-item>
          <el-form-item label="参数">
            <el-input v-model="form.argsJson" type="textarea" :rows="2" placeholder='JSON 数组，如 ["-y","@playwright/mcp@latest"]' />
          </el-form-item>
        </template>
        <template v-else>
          <el-form-item label="地址">
            <el-input v-model="form.url" placeholder="如 http://localhost:8080/api/mcp/{projectId}/sse" />
          </el-form-item>
        </template>
        <el-form-item label="作用域">
          <el-select v-model="form.scope" style="width: 200px">
            <el-option label="全局" value="GLOBAL" />
            <el-option label="项目级" value="PROJECT" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.scope === 'PROJECT'" label="所属项目">
          <el-select v-model="form.projectId" style="width: 260px" placeholder="选择项目">
            <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :loading="testing" @click="testConn">测试连接</el-button>
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, h } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../api'
import { useUserStore } from '../stores/user'

const userStore = useUserStore()
/** 管理员与项目负责人可配置 MCP，普通用户只读 */
const canManage = computed(() => userStore.isAdmin || userStore.isLeader)
const list = ref<any[]>([])
const projects = ref<any[]>([])
const loading = ref(false)
const visible = ref(false)
const testing = ref(false)
const testingId = ref<number | null>(null)
const form = ref<any>(blank())

function blank() {
  return { id: 0, name: '', description: '', type: 'STDIO', command: '', argsJson: '', url: '', scope: 'GLOBAL', projectId: undefined }
}

async function load() {
  loading.value = true
  try {
    const res: any = await api.get('/mcp-servers')
    list.value = res.data || []
  } finally {
    loading.value = false
  }
}

function openCreate() {
  form.value = blank()
  visible.value = true
}

function edit(row: any) {
  form.value = { ...row }
  visible.value = true
}

async function save() {
  if (!form.value.name) return ElMessage.warning('请填写名称')
  if (form.value.scope === 'PROJECT' && !form.value.projectId) return ElMessage.warning('项目级 MCP 必须选择所属项目')
  if (form.value.id) await api.put(`/mcp-servers/${form.value.id}`, form.value)
  else await api.post('/mcp-servers', form.value)
  ElMessage.success('已保存')
  visible.value = false
  load()
}

/** 用当前表单配置测试连通性（不保存） */
async function testConn() {
  if (form.value.type === 'STDIO' && !form.value.command) return ElMessage.warning('请填写启动命令')
  if (form.value.type !== 'STDIO' && !form.value.url) return ElMessage.warning('请填写地址')
  testing.value = true
  try {
    const res: any = await api.post('/mcp-servers/test', form.value)
    const d = res.data || {}
    if (d.ok) {
      ElMessage.success(`连接成功${d.latencyMs != null ? '（' + d.latencyMs + 'ms）' : ''}：${d.message || ''}`)
    } else {
      ElMessage.error(`连接失败：${d.message || '未知错误'}`)
    }
  } finally {
    testing.value = false
  }
}

/** 测试列表中某条已保存 MCP 的连通性 */
async function testRow(row: any) {
  testingId.value = row.id
  try {
    const res: any = await api.post('/mcp-servers/test', row)
    const d = res.data || {}
    if (d.ok) {
      ElMessage.success(`${row.name} 连接成功${d.latencyMs != null ? '（' + d.latencyMs + 'ms）' : ''}：${d.message || ''}`)
    } else {
      ElMessageBox.alert(
        h('div', { style: 'white-space: pre-line; line-height: 1.8' }, String(d.message || '未知错误')),
        `${row.name} 连接失败`,
        { type: 'warning' }
      )
    }
  } finally {
    testingId.value = null
  }
}

async function remove(row: any) {
  await ElMessageBox.confirm(`确认删除 MCP「${row.name}」？`, '提示', { type: 'warning' })
  await api.delete(`/mcp-servers/${row.id}`)
  ElMessage.success('已删除')
  load()
}

onMounted(async () => {
  await userStore.refreshPerms()
  await load()
  try {
    const p: any = await api.get('/projects/list')
    projects.value = p.data || []
  } catch { /* 忽略 */ }
})
</script>

<style scoped>
.head { display: flex; justify-content: space-between; align-items: center; }
.url { font-family: Consolas, monospace; font-size: 12px; }
.muted { font-size: 12px; color: #c0c4cc; }
</style>
