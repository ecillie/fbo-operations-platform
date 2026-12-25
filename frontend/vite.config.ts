import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react()],
  server: {
    // The backend's default allowed origin names this port.
    port: 5173,
    strictPort: true,
  },
});
