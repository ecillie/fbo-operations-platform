import react from '@vitejs/plugin-react';
import { loadEnv } from 'vite';
import { defineConfig } from 'vitest/config';

import { validatePublicEnv } from './build/env.ts';

export default defineConfig(({ mode }) => {
  // Vite's default root and env directory: the package directory the scripts run in.
  const envDir = '.';
  // Runs for dev, build and test, before Vite puts any variable into the bundle.
  validatePublicEnv(loadEnv(mode, envDir, 'VITE_'));
  // Not a VITE_ variable, so it never reaches the browser.
  const target = loadEnv(mode, envDir, 'FBO_DEV_').FBO_DEV_API_TARGET || 'http://127.0.0.1:8080';

  return {
    plugins: [react()],
    server: {
      // The backend's default allowed origin names this port. strictPort stops Vite from moving
      // to another one, but does not detect a process on 5173 at a different local address.
      port: 5173,
      strictPort: true,
      // changeOrigin stays off and Origin is forwarded untouched: the backend checks it.
      // /login/oauth2 is the sign-in callback, so that its cookie and redirect land in the app.
      proxy: { '/api': { target }, '/auth': { target }, '/login/oauth2': { target } },
    },
    test: {
      environment: 'jsdom',
      include: ['src/**/*.test.{ts,tsx}', 'build/**/*.test.ts'],
      setupFiles: ['./src/shared/testing/setup.ts'],
      // On a busy computer, a test that renders a whole page can take longer than the default 5 s.
      testTimeout: 20_000,
      coverage: {
        // Naming the sources also reports the files that no test imports.
        include: ['src/**/*.{ts,tsx}', 'build/**/*.ts'],
        exclude: [
          'src/api/generated/**',
          'src/shared/testing/**',
          'src/app/testing/**',
          '**/*.test.{ts,tsx}',
          '**/*.d.ts',
        ],
        reporter: ['text'],
        // Total coverage across the included sources; the run fails below either floor.
        thresholds: { lines: 80, branches: 75 },
      },
    },
  };
});
