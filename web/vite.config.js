import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    host: true,
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://localhost:18080',
        configure(proxy) {
          proxy.on('proxyReq', (proxyReq) => {
            // 控制台和 /api 对浏览器是同源；转发 Origin 会让网关按跨域拒绝局域网地址。
            proxyReq.removeHeader('origin')
          })
        }
      }
    }
  },
  test: {
    environment: 'node',
    exclude: ['**/node_modules/**', '**/e2e/**', '**/dist/**']
  }
})
