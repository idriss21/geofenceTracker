import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import path from 'node:path';

// Same-origin console: in dev the Vite dev server proxies /api to the backend
// so the browser never calls another host. In production nginx does the same.
export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: { '@': path.resolve(__dirname, 'src') },
  },
  server: {
    port: 5173,
    strictPort: false,
    proxy: {
      '/api': { target: 'http://localhost:8081', changeOrigin: false },
      '/health': { target: 'http://localhost:8081', changeOrigin: false },
    },
  },
  build: {
    target: 'es2020',
    sourcemap: false,
    // Load the map library in its own chunk so the initial app bundle stays
    // small (target: < 300 KB gzip excluding the map library).
    rollupOptions: {
      output: {
        manualChunks: {
          leaflet: ['leaflet'],
          react: ['react', 'react-dom', 'react-redux', '@reduxjs/toolkit'],
        },
      },
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    css: false,
    include: ['src/**/*.{test,spec}.{ts,tsx}'],
    exclude: ['node_modules', 'dist'],
  },
});
