import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { resolve } from 'node:path'
import { defineConfig } from 'vite'

// Same-origin /api keeps the HttpOnly refresh cookie working in dev and behind a reverse proxy in production.
export default defineConfig({
  plugins: [react(), tailwindcss()],
  // The staff app and the patient portal are separate pages, so no staff code is loaded for patients.
  build: { rollupOptions: { input: { main: resolve(__dirname, 'index.html'), portal: resolve(__dirname, 'portal/index.html') } } },
  server: { port: 5173, proxy: { '/api': 'http://localhost:8080' } },
  preview: { port: 4173, proxy: { '/api': 'http://localhost:8080' } },
})
