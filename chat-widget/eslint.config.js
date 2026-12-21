import js from '@eslint/js'
import { defineConfig, globalIgnores } from 'eslint/config'
import globals from 'globals'
import tseslint from 'typescript-eslint'

export default defineConfig([
  globalIgnores(['dist', 'node_modules']),
  {
    files: ['**/*.ts'],
    extends: [js.configs.recommended, tseslint.configs.recommended],
    languageOptions: { ecmaVersion: 2024, globals: globals.browser },
    rules: {
      '@typescript-eslint/no-unused-vars': ['error', { argsIgnorePattern: '^_', varsIgnorePattern: '^_' }],
      // Không bao giờ dựng HTML từ chuỗi — câu trả lời của trợ lý là dữ liệu không tin cậy.
      'no-restricted-properties': [
        'error',
        { property: 'innerHTML', message: 'Dùng textContent / DOM API.' },
        { property: 'outerHTML', message: 'Dùng textContent / DOM API.' },
        { property: 'insertAdjacentHTML', message: 'Dùng DOM API.' },
      ],
    },
  },
])
