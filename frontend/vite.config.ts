import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: process.env.VITE_BACKEND_PROXY_TARGET ?? 'http://localhost:8080',
        // 保留浏览器 Host 和开发端口，供 Skill 下载校验同源地址。
        changeOrigin: false,
      },
    },
  },
  preview: {
    port: 4173,
  },
})
