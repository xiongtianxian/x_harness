<template>
  <div class="login-page">
    <el-card class="login-card">
      <h2 class="title">X-Harness</h2>
      <p class="subtitle">多人协作 AI 开发平台</p>
      <el-form @keyup.enter="doLogin">
        <el-form-item>
          <el-input v-model="username" placeholder="用户名" size="large" :prefix-icon="User" />
        </el-form-item>
        <el-form-item>
          <el-input v-model="password" type="password" placeholder="密码" size="large" :prefix-icon="Lock" show-password />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" size="large" style="width:100%" :loading="loading" @click="doLogin">登录</el-button>
        </el-form-item>
      </el-form>
      <p class="hint">默认账号 admin / admin123</p>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { User, Lock } from '@element-plus/icons-vue'
import { useUserStore } from '../stores/user'

const router = useRouter()
const userStore = useUserStore()
const username = ref('admin')
const password = ref('admin123')
const loading = ref(false)

async function doLogin() {
  loading.value = true
  try {
    await userStore.login(username.value, password.value)
    router.push('/')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page { height: 100vh; display: flex; align-items: center; justify-content: center; background: var(--wms-bg); }
.login-card { width: 380px; border-radius: var(--wms-radius-dialog); box-shadow: var(--wms-shadow-dialog); }
.title { text-align: center; margin: 0; font-size: 20px; font-weight: 600; color: var(--wms-text); }
.subtitle { text-align: center; color: var(--wms-text-secondary); font-size: 13px; margin: var(--wms-space-2) 0 var(--wms-space-6); }
.hint { text-align: center; color: var(--wms-text-disabled); font-size: 12px; margin: var(--wms-space-4) 0 0; }
</style>
