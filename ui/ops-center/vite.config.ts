import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      // Em desenvolvimento, /api vai para o ops-control publicado em 127.0.0.1:8090.
      '/api': 'http://127.0.0.1:8090',
    },
  },
  test: {
    environment: 'jsdom',
  },
});
