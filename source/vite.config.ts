import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// NOX Web — GitHub Pages 프로젝트 페이지(https://cmtp0531-wq.github.io/nexus/) 기준 경로
export default defineConfig({
  plugins: [react()],
  base: '/nexus/',
  build: {
    outDir: 'dist',
    chunkSizeWarningLimit: 6000,
  },
})
