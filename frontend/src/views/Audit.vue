<template>
  <div>
    <el-card shadow="never">
      <template #header>
        <div class="table-header"><span>MySQL MCP SQL 审计日志</span><el-button size="small" @click="load">刷新</el-button></div>
      </template>
      <el-table :data="logs" v-loading="loading" size="small">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="projectId" label="项目ID" width="90" />
        <el-table-column prop="taskId" label="任务ID" width="90" />
        <el-table-column prop="actorId" label="执行人ID" width="90" />
        <el-table-column prop="sqlText" label="SQL" min-width="300" show-overflow-tooltip />
        <el-table-column prop="affectedRows" label="影响行数" width="90" />
        <el-table-column label="结果" width="90">
          <template #default="{ row }"><el-tag :type="row.success ? 'success' : 'danger'" size="small">{{ row.success ? '成功' : '失败' }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="createdAt" label="时间" width="170" />
      </el-table>
      <el-pagination v-model:current-page="page" :page-size="20" :total="total" layout="total, prev, pager, next" @current-change="load" style="margin-top: 12px; justify-content: flex-end" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import api from '../api'

const logs = ref<any[]>([])
const loading = ref(false)
const page = ref(1)
const total = ref(0)

async function load() {
  loading.value = true
  try { const res: any = await api.get('/audit/mcp', { params: { current: page.value, size: 20 } }); logs.value = res.data.records; total.value = res.data.total } finally { loading.value = false }
}
onMounted(load)
</script>

<style scoped>
.table-header { display: flex; justify-content: space-between; align-items: center; }
</style>
