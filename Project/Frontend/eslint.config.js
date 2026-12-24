import js from '@eslint/js'
import globals from 'globals'
import reactHooks from 'eslint-plugin-react-hooks'
import reactRefresh from 'eslint-plugin-react-refresh'
import tseslint from 'typescript-eslint'
import { defineConfig, globalIgnores } from 'eslint/config'

export default defineConfig([
  globalIgnores(['dist']),
  {
    files: ['**/*.{ts,tsx}'],
    extends: [
      js.configs.recommended,
      tseslint.configs.recommended,
      reactHooks.configs.flat.recommended,
      reactRefresh.configs.vite,
    ],
    languageOptions: {
      globals: globals.browser,
    },
  },

  // Layer rules (2.5-2.6-frontend.md §5). An import path matches when it contains the folder as a whole
  // segment, for example '../services/profileApi.mock' matches services. Test files follow the same rules.
  {
    // Feature UI renders only: data comes through hooks/ and headless/.
    files: ['src/features/*/ui/**/*.{ts,tsx}'],
    rules: {
      'no-restricted-imports': ['error', { patterns: [
        { regex: '(^|/)(services|stores)(/|$)', message: 'ui/ may import only hooks/, headless/ and components/common/. Reach services and stores through a hook.' },
      ] }],
    },
  },
  {
    // Shared components know nothing about features, pages, the app shell, services or stores.
    files: ['src/components/common/**/*.{ts,tsx}'],
    rules: {
      'no-restricted-imports': ['error', { patterns: [
        { regex: '(^|/)(services|stores)(/|$)', message: 'components/common may not import services/ or stores/. Pass data in through props.' },
        { regex: '(^|/)(features|pages|app)(/|$)', message: 'components/common must not depend on features/, pages/ or app/.' },
      ] }],
    },
  },
  {
    // Services talk HTTP only: no React layers and no stores.
    files: ['src/features/*/services/**/*.{ts,tsx}', 'src/services/**/*.{ts,tsx}'],
    rules: {
      'no-restricted-imports': ['error', { patterns: [
        { regex: '(^|/)(ui|hooks|headless|stores|components|pages|app)(/|$)', message: 'services/ may import only services/http/httpClient and types.' },
      ] }],
    },
  },
])
