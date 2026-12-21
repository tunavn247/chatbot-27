/// <reference types="vitest/config" />
import { defineConfig } from 'vite'

// CF-61: một tệp IIFE tự chạy (`widget.js`), không phụ thuộc gì — nhúng bằng một thẻ <script>.
export default defineConfig({
  build: {
    target: 'es2020',
    outDir: 'dist/widget',
    emptyOutDir: true,
    lib: {
      entry: 'src/main.ts',
      formats: ['iife'],
      name: 'TunaChatWidget',
      fileName: () => 'widget.js',
    },
  },
  test: {
    environment: 'happy-dom',
    include: ['src/**/*.test.ts'],
  },
})
