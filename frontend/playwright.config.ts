import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: 'e2e',
  // Every spec shares one API and one database.
  workers: 1,
  forbidOnly: true,
  // A failed assertion is never rerun: docs/testing.md.
  retries: 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    baseURL: 'http://localhost:5173',
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    // DELETES THE LOCAL DEVELOPMENT DATABASE: see the script.
    command: 'bash e2e/stack.sh',
    // The preview answers before the API does, so only the script knows when both are up.
    wait: { stdout: /stack\.sh: ready/ },
    stdout: 'pipe',
    // Covers both builds, the containers and the migration.
    timeout: 600_000,
    // The script stops the API and the preview from its exit trap, which SIGKILL would skip.
    gracefulShutdown: { signal: 'SIGTERM', timeout: 60_000 },
  },
});
