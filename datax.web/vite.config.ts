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
  return { plugins: [react()], server, preview: server }
})
