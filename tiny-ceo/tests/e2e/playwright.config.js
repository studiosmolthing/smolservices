import { defineConfig, devices } from '@playwright/test';
export default defineConfig({
  timeout: 120_000,
  use: { channel: process.env.TINY_BROWSER_CHANNEL || undefined, baseURL: process.env.TINY_ORIGIN || 'http://localhost:8080', trace: 'retain-on-failure', screenshot: 'only-on-failure' },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'] } },
    { name: 'mobile', use: { ...devices['iPhone 13'], defaultBrowserType: 'chromium' } }
  ],
  workers: process.env.CI ? 1 : 2,
});
