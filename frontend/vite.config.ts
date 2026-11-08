import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

/**
 * 后端没有任何 CORS 配置，所以浏览器只能请求同源地址。
 * 开发时由 Vite 代理 /api 到网关；生产时由 Nginx 反向代理，保持同源。
 */
const gateway = process.env.VITE_GATEWAY || 'http://127.0.0.1:8080'

const proxy = {
  '/api': {
    target: gateway,
    changeOrigin: true,
    // 不要 rewrite：后端路径本身就以 /api 开头
  },
}

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    host: true,
    proxy,
  },
  // vite preview 也要能代理，否则预览构建产物时接口全 404
  preview: {
    port: 4173,
    proxy,
  },
})
