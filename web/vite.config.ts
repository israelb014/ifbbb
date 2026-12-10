import { defineConfig } from 'vite';
import preact from '@preact/preset-vite';

export default defineConfig({
  base: './',
  plugins: [preact()],
  server: { port: 4317, fs: { allow: ['..'] } },
  preview: { port: 4317 },
  build: { target: 'es2020', assetsInlineLimit: 0, chunkSizeWarningLimit: 400 },
  test: { environment: 'node', include: ['test/**/*.test.ts'] },
} as any);
