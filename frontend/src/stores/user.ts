import { defineStore } from 'pinia'
import { ref } from 'vue'
import api from '../api'

export const useUserStore = defineStore('user', () => {
  const token = ref(localStorage.getItem('xharness_token') || '')
  const name = ref(localStorage.getItem('xharness_name') || '')
  const personId = ref<number>(Number(localStorage.getItem('xharness_pid') || 0))
  const isAdmin = ref(localStorage.getItem('xharness_admin') === '1')
  const isLeader = ref(localStorage.getItem('xharness_leader') === '1')

  async function login(username: string, password: string) {
    const res: any = await api.post('/auth/login', { username, password })
    const d = res.data
    token.value = d.token
    name.value = d.name
    personId.value = d.personId
    isAdmin.value = !!d.admin
    isLeader.value = !!d.leader
    localStorage.setItem('xharness_token', d.token)
    localStorage.setItem('xharness_name', d.name)
    localStorage.setItem('xharness_pid', String(d.personId))
    localStorage.setItem('xharness_admin', isAdmin.value ? '1' : '0')
    localStorage.setItem('xharness_leader', isLeader.value ? '1' : '0')
  }

  /** 实时刷新权限（负责人标记可能在登录后被管理员改过），并同步本地缓存 */
  async function refreshPerms() {
    try {
      const res: any = await api.get('/profile')
      const d = res.data || {}
      if (typeof d.admin === 'boolean') isAdmin.value = d.admin
      if (typeof d.leader === 'boolean') isLeader.value = d.leader
      localStorage.setItem('xharness_admin', isAdmin.value ? '1' : '0')
      localStorage.setItem('xharness_leader', isLeader.value ? '1' : '0')
    } catch { /* 取不到时沿用登录态 */ }
  }

  function logout() {
    token.value = ''
    name.value = ''
    personId.value = 0
    isAdmin.value = false
    isLeader.value = false
    localStorage.removeItem('xharness_token')
    localStorage.removeItem('xharness_name')
    localStorage.removeItem('xharness_pid')
    localStorage.removeItem('xharness_admin')
    localStorage.removeItem('xharness_leader')
  }

  return { token, name, personId, isAdmin, isLeader, login, refreshPerms, logout }
})
