import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig(({ mode }) => {
  const { DATAX_API_URL } = loadEnv(mode, '.', 'DATAX_')
  const target = DATAX_API_URL || 'http://127.0.0.1:8090'
  const server = {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: { '/api': { target, changeOrigin: true } },
  }
  return {
    plugins: [react()],
    // Vite 8 提高了默认浏览器版本，保留原有的 Vite 6 构建目标。
    build: { target: ['es2020', 'edge88', 'firefox78', 'chrome87', 'safari14'] },
    server,
    preview: server,
  }
})
