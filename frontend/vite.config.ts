import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

const rootDir = path.dirname(fileURLToPath(import.meta.url));
const devApiTarget = process.env.VITE_DEV_API_TARGET ?? 'http://127.0.0.1:80';

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '@': path.resolve(rootDir, 'src'),
    },
  },
  server: {
    host: '0.0.0.0',
    port: 5173,
    proxy: {
      '/api': {
        target: devApiTarget,
        changeOrigin: false,
      },
      // Seed catalog images are served by backend-java static resources.
      '/seed': {
        target: devApiTarget,
        changeOrigin: false,
      },
    },
  },
  build: {
    sourcemap: false,
  },
});
