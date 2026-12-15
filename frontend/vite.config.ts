import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 1990,
    proxy: {
      '/api': {
        target: 'http://localhost:1989',
        changeOrigin: true
      }
    }
  }
})
