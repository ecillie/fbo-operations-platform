import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  server: {
    // The backend's default allowed origin names this port.
    port: 5173,
    strictPort: true,
  },
  test: {
    environment: 'jsdom',
    include: ['src/**/*.test.{ts,tsx}'],
    setupFiles: ['./src/shared/testing/setup.ts'],
    coverage: {
      // Naming the sources also reports the files that no test imports.
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/api/generated/**', 'src/shared/testing/**', '**/*.test.{ts,tsx}', '**/*.d.ts'],
      reporter: ['text'],
    },
  },
});
