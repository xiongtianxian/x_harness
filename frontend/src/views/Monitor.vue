<template>
  <div>
    <el-row :gutter="16" class="stats">
      <el-col :span="8">
        <el-card shadow="never"><div class="stat"><div class="label">运行中任务</div><div class="value">{{ runningCount }}</div></div></el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never"><div class="stat"><div class="label">排队任务</div><div class="value">{{ queuedCount }}</div></div></el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never"><div class="stat"><div class="label">活跃项目</div><div class="value">{{ activeProjectCount }}</div></div></el-card>
      </el-col>
    </el-row>

    <div class="toolbar">
      <span class="realtime"><el-icon><Connection /></el-icon> {{ connected ? '实时连线中' : '连接断开，重试中...' }}</span>
      <div class="toolbar-right">
        <el-tag size="small" :type="executorMode === 'stub' ? 'info' : 'success'" effect="plain">
          执行器：{{ executorLabel }}
        </el-tag>
        <el-button size="small" @click="load">刷新</el-button>
      </div>
    </div>

    <el-card v-for="p in projects" :key="p.projectId" shadow="never" class="project-card">
      <template #header>
        <div class="project-header">
          <span><el-icon><Folder /></el-icon> {{ p.projectName }}</span>
          <el-tag size="small" type="info">{{ runningOf(p) }} 个执行中 · {{ queuedOf(p) }} 个排队</el-tag>
        </div>
      </template>
      <div v-for="t in p.tasks" :key="t.id" class="task-row">
        <div class="task-info">
          <div class="task-title">#{{ t.id }} {{ t.prompt }}</div>
          <div class="task-meta">
            {{ t.assigneeKind === 'VIRTUAL' ? '虚拟员工' : '真实员工' }} · {{ t.assigneeName }}
            · 分支 {{ t.branchName }}
            <span v-if="t.status === 'RUNNING'">· 已运行 {{ formatDuration(t.durationMs) }}</span>
          </div>
        </div>
        <el-tag :type="t.status === 'RUNNING' ? 'primary' : 'warning'" size="small">{{ t.status }}</el-tag>
        <el-button size="small" @click="openTask(t.id)">日志</el-button>
      </div>
      <el-empty v-if="p.tasks.length === 0" description="无任务" :image-size="40" />
    </el-card>

    <el-empty v-if="projects.length === 0" description="当前没有正在执行或排队的任务" />

    <el-drawer v-model="logVisible" :title="`任务 #${currentTaskId} 日志`" size="45%">
      <div class="logs">
        <div v-for="(l, i) in logs" :key="i" :class="['log-line', l.level.toLowerCase()]">
          <span class="log-level">{{ l.level }}</span> {{ l.content }}
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import api from '../api'

interface Task { id: number; prompt: string; status: string; branchName: string; assigneeName: string; assigneeKind: string; durationMs: number }
interface ProjectGroup { projectId: number; projectName: string; tasks: Task[] }

const projects = ref<ProjectGroup[]>([])
const runningCount = ref(0)
const queuedCount = ref(0)
const activeProjectCount = ref(0)
const connected = ref(false)
const logVisible = ref(false)
const currentTaskId = ref(0)
const logs = ref<any[]>([])
const executorMode = ref('stub')
const executorLabel = ref('桩（模拟）')
let es: EventSource | null = null

async function loadExecutor() {
  try {
    const res: any = await api.get('/monitor/executor')
    executorMode.value = res.data.mode
    executorLabel.value = res.data.mode === 'orca' ? 'Orca' : res.data.mode === 'cli' ? 'CLI' : res.data.mode === 'http' ? '远端 HTTP' : '桩（模拟）'
  } catch { /* 忽略 */ }
}

async function load() {
  const res: any = await api.get('/monitor/running')
  projects.value = res.data.projects
  runningCount.value = res.data.runningCount
  queuedCount.value = res.data.queuedCount
  activeProjectCount.value = res.data.activeProjectCount
}

function connect() {
  const token = localStorage.getItem('xharness_token') || ''
  es = new EventSource('/api/monitor/stream?clientId=monitor-' + Date.now() + '&token=' + encodeURIComponent(token))
  es.onopen = () => { connected.value = true }
  es.onerror = () => { connected.value = false }
  es.addEventListener('status', () => { load() })
}

async function openTask(id: number) {
  currentTaskId.value = id
  const res: any = await api.get(`/tasks/${id}/logs`)
  logs.value = res.data
  logVisible.value = true
}

function runningOf(p: ProjectGroup) { return p.tasks.filter(t => t.status === 'RUNNING').length }
function queuedOf(p: ProjectGroup) { return p.tasks.filter(t => t.status === 'QUEUED').length }
function formatDuration(ms: number) {
  if (!ms) return '0s'
  const s = Math.floor(ms / 1000)
  return s >= 60 ? `${Math.floor(s / 60)}m${s % 60}s` : `${s}s`
}

onMounted(() => { load(); loadExecutor(); connect() })
onUnmounted(() => { es?.close() })
</script>

<style scoped>
.stats { margin-bottom: 16px; }
.stat .label { color: #909399; font-size: 13px; }
.stat .value { font-size: 28px; font-weight: 600; margin-top: 6px; }
.toolbar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.toolbar-right { display: flex; align-items: center; gap: 10px; }
.realtime { font-size: 13px; color: #67c23a; }
.project-card { margin-bottom: 16px; }
.project-header { display: flex; justify-content: space-between; align-items: center; }
.task-row { display: flex; align-items: center; gap: 12px; padding: 12px 0; border-top: 1px solid #f0f0f0; }
.task-info { flex: 1; min-width: 0; }
.task-title { font-weight: 500; }
.task-meta { font-size: 12px; color: #909399; margin-top: 4px; }
.logs { background: #1d1e1f; color: #dcdada; padding: 12px; border-radius: 4px; font-family: monospace; font-size: 12px; max-height: 70vh; overflow: auto; }
.log-line { margin-bottom: 4px; line-height: 1.5; word-break: break-all; }
.log-level { display: inline-block; width: 60px; color: #7a7a7a; }
.log-line.success .log-level { color: #67c23a; }
.log-line.error .log-level { color: #f56c6c; }
</style>
