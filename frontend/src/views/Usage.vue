<template>
  <el-card shadow="never">
    <template #header>
      <div class="head">
        <span>Token 用量</span>
        <div class="actions">
          <el-radio-group v-if="isAdmin" v-model="scope" size="small" @change="load">
            <el-radio-button label="me">我的用量</el-radio-button>
            <el-radio-button label="all">全平台</el-radio-button>
          </el-radio-group>
          <el-radio-group v-model="days" size="small" @change="load">
            <el-radio-button :label="7">近 7 天</el-radio-button>
            <el-radio-button :label="30">近 30 天</el-radio-button>
            <el-radio-button :label="0">全部</el-radio-button>
          </el-radio-group>
        </div>
      </div>
    </template>

    <div class="stats">
      <div class="stat">
        <div class="label">总 token</div>
        <div class="value">{{ num(summary.totalTokens) }}</div>
        <div class="sub">输入 {{ num(summary.inputTokens) }} · 输出 {{ num(summary.outputTokens) }}</div>
      </div>
      <div class="stat">
        <div class="label">调用次数</div>
        <div class="value">{{ num(summary.calls) }}</div>
        <div class="sub">一次协作的每个阶段各计 1 次</div>
      </div>
      <div class="stat">
        <div class="label">涉及模型</div>
        <div class="value">{{ summary.models ?? 0 }}</div>
        <div class="sub">按模型标识去重</div>
      </div>
      <div class="stat">
        <div class="label">{{ scope === 'all' ? '使用人数' : '统计范围' }}</div>
        <div class="value">{{ scope === 'all' ? (summary.persons ?? 0) : rangeLabel }}</div>
        <div class="sub">{{ scope === 'all' ? '按任务发起人归集' : '仅统计你自己' }}</div>
      </div>
    </div>

    <el-alert
      v-if="report.uncollected"
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      :title="`另有 ${report.uncollected} 个已完成阶段没有 token 记录（v5 之前的历史任务），未计入上表`"
    />

    <el-table
      v-if="scope === 'me'"
      :data="myModels"
      v-loading="loading"
      size="small"
      empty-text="还没有用量记录，跑一个任务后这里就会有数据"
    >
      <el-table-column prop="modelName" label="模型" min-width="180">
        <template #default="{ row }">
          <span>{{ row.modelName }}</span>
          <div class="muted mono">{{ row.modelKey }}</div>
        </template>
      </el-table-column>
      <el-table-column label="调用次数" width="110" align="right">
        <template #default="{ row }">{{ num(row.calls) }}</template>
      </el-table-column>
      <el-table-column label="输入 token" width="130" align="right">
        <template #default="{ row }">{{ num(row.inputTokens) }}</template>
      </el-table-column>
      <el-table-column label="输出 token" width="130" align="right">
        <template #default="{ row }">{{ num(row.outputTokens) }}</template>
      </el-table-column>
      <el-table-column label="合计" width="130" align="right">
        <template #default="{ row }"><b>{{ num(row.totalTokens) }}</b></template>
      </el-table-column>
      <el-table-column label="最近使用" width="160">
        <template #default="{ row }">{{ fmtTime(row.lastUsedAt) }}</template>
      </el-table-column>
    </el-table>

    <el-table
      v-else
      :data="report.rows"
      v-loading="loading"
      size="small"
      row-key="personId"
      empty-text="还没有任何用量记录"
    >
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="expand">
            <el-table :data="row.models" size="small">
              <el-table-column prop="modelName" label="模型" min-width="180">
                <template #default="{ row: m }">
                  <span>{{ m.modelName }}</span>
                  <div class="muted mono">{{ m.modelKey }}</div>
                </template>
              </el-table-column>
              <el-table-column label="调用" width="90" align="right">
                <template #default="{ row: m }">{{ num(m.calls) }}</template>
              </el-table-column>
              <el-table-column label="输入" width="120" align="right">
                <template #default="{ row: m }">{{ num(m.inputTokens) }}</template>
              </el-table-column>
              <el-table-column label="输出" width="120" align="right">
                <template #default="{ row: m }">{{ num(m.outputTokens) }}</template>
              </el-table-column>
              <el-table-column label="合计" width="120" align="right">
                <template #default="{ row: m }"><b>{{ num(m.totalTokens) }}</b></template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="personName" label="用户" min-width="160">
        <template #default="{ row }">{{ row.personName }}</template>
      </el-table-column>
      <el-table-column label="模型数" width="90" align="right">
        <template #default="{ row }">{{ row.models.length }}</template>
      </el-table-column>
      <el-table-column label="调用次数" width="110" align="right">
        <template #default="{ row }">{{ num(row.calls) }}</template>
      </el-table-column>
      <el-table-column label="输入 token" width="130" align="right">
        <template #default="{ row }">{{ num(row.inputTokens) }}</template>
      </el-table-column>
      <el-table-column label="输出 token" width="130" align="right">
        <template #default="{ row }">{{ num(row.outputTokens) }}</template>
      </el-table-column>
      <el-table-column label="合计" width="130" align="right">
        <template #default="{ row }"><b>{{ num(row.totalTokens) }}</b></template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import api from '../api'
import { useUserStore } from '../stores/user'

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)
const scope = ref<'me' | 'all'>('me')
const days = ref(30)
const loading = ref(false)
const report = ref<any>({ summary: {}, rows: [] })

const summary = computed(() => report.value.summary || {})
const myModels = computed(() => report.value.rows?.[0]?.models || [])
const rangeLabel = computed(() => (days.value === 0 ? '全部时间' : `近 ${days.value} 天`))

function num(v: any) {
  if (v === null || v === undefined) return '0'
  return Number(v).toLocaleString('zh-CN')
}

function fmtTime(v: string) {
  if (!v) return '-'
  return String(v).replace('T', ' ').slice(0, 16)
}

async function load() {
  loading.value = true
  try {
    const url = scope.value === 'all' ? '/usage/overview' : '/usage/my'
    const res: any = await api.get(url, { params: { days: days.value } })
    report.value = res.data || { summary: {}, rows: [] }
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.head { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.stat { border: 1px solid var(--wms-border); border-radius: 8px; padding: 12px 14px; background: var(--wms-surface); }
.stat .label { font-size: 12px; color: var(--wms-text-secondary); }
.stat .value { font-size: 22px; font-weight: 600; margin: 4px 0 2px; color: var(--wms-text); }
.stat .sub { font-size: 11px; color: var(--wms-text-secondary); }
.muted { font-size: 11px; color: var(--wms-text-secondary); }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.expand { padding: 6px 16px 10px 48px; }
@media (max-width: 1100px) {
  .stats { grid-template-columns: repeat(2, 1fr); }
}
</style>
