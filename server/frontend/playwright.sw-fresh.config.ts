import { defineConfig } from '@playwright/test'

/**
 * The deploy-freshness run (#548), `e2e/sw-fresh.spec.ts`. It builds and serves its own two
 * builds, so there is no webServer here.
 */
export default defineConfig({
  testDir: './e2e',
  testMatch: 'sw-fresh.spec.ts',
  workers: 1,
  reporter: 'list',
  timeout: 240_000,
})
