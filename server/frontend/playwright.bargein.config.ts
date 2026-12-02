import { defineConfig } from '@playwright/test'

/**
 * The barge-in room run (#523), `e2e/bargein.spec.ts`. Its own port and never a reused server, so it
 * cannot test another tree's build (`playwright.config.ts` reuses 4173). The /try demo has barge-in
 * on (`DEMO_VOICE_BARGE_IN` in `src/assistant/deps.ts`); nothing is forced here.
 */
export default defineConfig({
  testDir: './e2e',
  testMatch: process.env.BARGEIN_MATCH ?? 'bargein.spec.ts',
  workers: 1,
  reporter: 'list',
  use: { baseURL: 'http://127.0.0.1:4573', serviceWorkers: 'block' },
  webServer: {
    command: 'npm run build && npm run preview -- --host 127.0.0.1 --port 4573 --strictPort',
    url: 'http://127.0.0.1:4573',
    reuseExistingServer: Boolean(process.env.BARGEIN_REUSE),
    timeout: 240_000,
  },
})
