import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

// https://vite.dev/config/
export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  server: {
    host: '0.0.0.0',
    port: 5173,
    proxy: {
      // 保留浏览器 Host，供 Spring 校验同源 WebSocket 握手。
      '^/api/(task/logs/live|terminal/host)([?]|$)': {
        target: 'http://localhost:8080',
        changeOrigin: false,
        ws: true
      },
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        // Web 终端 WebSocket（/api/terminal）也走同一代理
        ws: true
      }
    }
  }
})
