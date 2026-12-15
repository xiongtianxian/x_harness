import { createRouter, createWebHistory } from 'vue-router'
import { ElMessage } from 'element-plus'
import Layout from '../layout/index.vue'
import { useUserStore } from '../stores/user'

const routes = [
  { path: '/login', name: 'Login', component: () => import('../views/Login.vue') },
  {
    path: '/',
    component: Layout,
    redirect: '/monitor',
    children: [
      { path: 'monitor', name: 'Monitor', component: () => import('../views/Monitor.vue'), meta: { title: '任务监控' } },
      { path: 'projects', name: 'Projects', component: () => import('../views/Projects.vue'), meta: { title: '项目管理' } },
      { path: 'persons', name: 'Persons', component: () => import('../views/Persons.vue'), meta: { title: '人员管理', admin: true } },
      { path: 'agents', name: 'Agents', component: () => import('../views/Agents.vue'), meta: { title: '智能体' } },
      { path: 'skills', name: 'Skills', component: () => import('../views/Skills.vue'), meta: { title: '技能库' } },
      { path: 'memory', name: 'Memory', component: () => import('../views/Memory.vue'), meta: { title: '记忆管理' } },
      { path: 'mcp-servers', name: 'McpServers', component: () => import('../views/McpServers.vue'), meta: { title: 'MCP Servers' } },
      { path: 'models', name: 'Models', component: () => import('../views/Models.vue'), meta: { title: '模型' } },
      { path: 'sessions', name: 'Sessions', component: () => import('../views/Sessions.vue'), meta: { title: '会话管理' } },
      { path: 'tasks', name: 'Tasks', component: () => import('../views/Tasks.vue'), meta: { title: '任务对话' } },
      { path: 'usage', name: 'Usage', component: () => import('../views/Usage.vue'), meta: { title: '用量统计' } },
      { path: 'profile', name: 'Profile', component: () => import('../views/Profile.vue'), meta: { title: '个人中心' } },
      { path: 'audit', name: 'Audit', component: () => import('../views/Audit.vue'), meta: { title: 'SQL 审计', admin: true } }
    ]
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.beforeEach(async (to) => {
  const token = localStorage.getItem('xharness_token')
  if (to.path !== '/login' && !token) return '/login'
  if (to.path === '/login' && token) return '/'
  // 管理员页面：先按登录缓存判断，缓存过期则实时刷新一次
  if (to.meta.admin) {
    const store = useUserStore()
    if (!store.isAdmin) await store.refreshPerms()
    if (!store.isAdmin) {
      ElMessage.warning('仅管理员可访问该页面')
      return '/monitor'
    }
  }
  return true
})

export default router
