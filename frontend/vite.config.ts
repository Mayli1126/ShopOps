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
        changeOrigin: true,
        // Strip browser cross-port Origin/Referer in local Vite dev proxy so nginx/Spring
        // treats proxied calls as same-origin without weakening backend CORS or CSRF rules.
        configure: (proxy) => {
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.removeHeader('origin');
            proxyReq.removeHeader('referer');
          });
        },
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
