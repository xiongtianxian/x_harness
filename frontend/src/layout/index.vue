<template>
  <el-container class="layout">
    <el-aside width="210px" class="aside">
      <div class="logo">X-Harness</div>
      <el-menu :default-active="route.path" router class="menu">
        <el-menu-item index="/monitor"><el-icon><DataLine /></el-icon><span>任务监控</span></el-menu-item>
        <el-menu-item index="/tasks"><el-icon><ChatLineRound /></el-icon><span>任务对话</span></el-menu-item>
        <el-menu-item index="/usage"><el-icon><TrendCharts /></el-icon><span>用量统计</span></el-menu-item>
        <el-menu-item index="/sessions"><el-icon><ChatDotRound /></el-icon><span>会话管理</span></el-menu-item>
        <el-menu-item index="/projects"><el-icon><Folder /></el-icon><span>项目管理</span></el-menu-item>
        <el-menu-item v-if="userStore.isAdmin" index="/persons"><el-icon><User /></el-icon><span>人员管理</span></el-menu-item>
        <el-menu-item index="/agents"><el-icon><MagicStick /></el-icon><span>智能体</span></el-menu-item>
        <el-menu-item index="/skills"><el-icon><Reading /></el-icon><span>技能库</span></el-menu-item>
        <el-menu-item index="/memory"><el-icon><Notebook /></el-icon><span>记忆管理</span></el-menu-item>
        <el-menu-item index="/mcp-servers"><el-icon><Connection /></el-icon><span>MCP Servers</span></el-menu-item>
        <el-menu-item index="/models"><el-icon><Cpu /></el-icon><span>模型</span></el-menu-item>
        <el-menu-item v-if="userStore.isAdmin" index="/audit"><el-icon><Document /></el-icon><span>SQL 审计</span></el-menu-item>
        <el-menu-item index="/profile"><el-icon><UserFilled /></el-icon><span>个人中心</span></el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <span class="title">{{ route.meta.title }}</span>
        <div class="user">
          <el-badge :value="unread" :hidden="!unread" :max="99">
            <el-button text class="bell" @click="openNotify"><el-icon><Bell /></el-icon></el-button>
          </el-badge>
          <span class="who" @click="router.push('/profile')" title="个人中心">{{ userStore.name }}</span>
          <el-button size="small" text @click="logout">退出</el-button>
        </div>
      </el-header>
      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>

    <el-drawer v-model="notifyVisible" title="通知" size="380px" @open="loadNotifications">
      <div class="notify-head">
        <el-switch v-model="unreadOnly" active-text="只看未读" @change="loadNotifications" />
        <el-button size="small" text type="primary" @click="markAllRead">全部已读</el-button>
      </div>
      <div v-if="!notifications.length" class="notify-empty">暂无通知</div>
      <div v-for="n in notifications" :key="n.id" class="notify-item" :class="{ unread: n.readFlag === 0 }" @click="openNotification(n)">
        <div class="n-title">{{ n.title }}</div>
        <div class="n-content">{{ n.content }}</div>
        <div class="n-time">{{ n.createdAt }}</div>
      </div>
    </el-drawer>
  </el-container>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '../stores/user'
import api from '../api'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const unread = ref(0)
const notifyVisible = ref(false)
const unreadOnly = ref(false)
const notifications = ref<any[]>([])
let timer: any = null

async function loadUnread() {
  try {
    const res: any = await api.get('/notifications/unread-count')
    unread.value = Number(res.data || 0)
  } catch { /* 静默 */ }
}

async function loadNotifications() {
  try {
    const res: any = await api.get('/notifications', { params: { unreadOnly: unreadOnly.value, size: 50 } })
    notifications.value = res.data?.records || []
  } catch { /* 静默 */ }
}

function openNotify() {
  notifyVisible.value = true
}

async function openNotification(n: any) {
  if (n.readFlag === 0) {
    try { await api.put(`/notifications/${n.id}/read`) } catch { /* 忽略 */ }
    n.readFlag = 1
    loadUnread()
  }
  if (n.link) {
    notifyVisible.value = false
    router.push(n.link)
  }
}

async function markAllRead() {
  await api.put('/notifications/read-all')
  loadUnread()
  loadNotifications()
}

onMounted(() => {
  loadUnread()
  timer = setInterval(loadUnread, 60_000)
})
onUnmounted(() => { if (timer) clearInterval(timer) })

function logout() {
  userStore.logout()
  router.push('/login')
}
</script>

<style scoped>
.layout { height: 100vh; background: var(--wms-bg); }
.aside {
  display: flex;
  flex-direction: column;
  background: var(--wms-surface);
  border-right: 1px solid var(--wms-border);
}
.logo {
  height: 56px;
  display: flex;
  align-items: center;
  padding: 0 var(--wms-space-4);
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.5px;
  color: var(--wms-text);
  border-bottom: 1px solid var(--wms-divider);
}
.menu { flex: 1; overflow-y: auto; padding-top: var(--wms-space-2); }
.header {
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--wms-surface);
  border-bottom: 1px solid var(--wms-border);
  padding: 0 var(--wms-space-6);
}
.title { font-size: 14px; font-weight: 500; color: var(--wms-text); }
.user { display: flex; align-items: center; gap: var(--wms-space-3); font-size: 12px; color: var(--wms-text-secondary); }
.bell { color: var(--wms-text-secondary); }
.notify-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.notify-empty { color: #9aa0a6; font-size: 12px; text-align: center; padding: 24px 0; }
.notify-item { padding: 10px 0; border-bottom: 1px solid var(--wms-divider); cursor: pointer; }
.notify-item.unread .n-title { font-weight: 600; }
.n-title { font-size: 13px; color: var(--wms-text); }
.n-content { font-size: 12px; color: var(--wms-text-secondary); margin-top: 2px; }
.n-time { font-size: 11px; color: #9aa0a6; margin-top: 4px; }
.user .who { cursor: pointer; }
.user .who:hover { color: var(--wms-brand-600, #409eff); }
.main { background: var(--wms-bg); padding: var(--wms-space-4); overflow-y: auto; }
</style>
