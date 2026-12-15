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
          // Stands in for the Gateway, which doesn't set X-Provider-Id yet (M2-02). Keep it here and out of
          // src/: a header sent by the app itself would let any visitor pose as any provider.
          headers: env.DEV_PROVIDER_ID ? { 'X-Provider-Id': env.DEV_PROVIDER_ID } : undefined,
        },
      },
    },
    test: {
      environment: 'jsdom',
      setupFiles: ['./src/test/setup.ts'],
      include: ['src/**/*.test.{ts,tsx}'],
    },
  }
})
