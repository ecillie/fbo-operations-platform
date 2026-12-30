// `pnpm demo:data`: fills the running local app with demo data. Unlike the browser tests' config, it
// has no webServer, so it never starts or resets the local stack.
import { defineConfig, devices } from '@playwright/test';

const address = process.env.FBO_DEMO_URL || 'http://localhost:5173';

// Checked while the config loads, so nothing is opened or signed in for another host.
if (
  !URL.canParse(address) ||
  !['localhost', '127.0.0.1', '[::1]'].includes(new URL(address).hostname)
) {
  throw new Error(`Demo data goes only to a local app, not to FBO_DEMO_URL=${address}`);
}

export default defineConfig({
  testDir: '.',
  testMatch: 'demoData.ts',
  // Apart from the browser tests' output, which a run would otherwise delete.
  outputDir: '../../test-results/demo',
  workers: 1,
  forbidOnly: true,
  retries: 0,
  timeout: 120_000,
  reporter: [['list']],
  use: {
    baseURL: address,
    actionTimeout: 15_000,
    navigationTimeout: 15_000,
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
});
