/// <reference types="vitest/config" />
import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

// https://vite.dev/config/
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', '')

  return {
    devtools: {
      // Remove this `apply` property to enable devtools for build as well
      apply: 'serve',
    },
    plugins: [react()],
    server: {
      // `npm run dev` only. Used when VITE_USE_MOCK_API=false; set these in .env.local.
      proxy: {
        '/api': {
          target: env.DEV_API_TARGET || 'http://localhost:8080', // the Gateway
          changeOrigin: true,
        },
      },
    },
    test: {
      environment: 'jsdom',
      setupFiles: ['./src/test/setup.ts'],
      include: ['src/**/*.test.{ts,tsx}'],
      // Dates in tests read the same on every machine and in CI ("1 Dec 2026"), whatever its time zone.
      env: { TZ: 'UTC' },
    },
  }
})
