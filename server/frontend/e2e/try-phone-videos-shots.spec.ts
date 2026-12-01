import path from 'node:path'

import { expect, test, type Page } from '@playwright/test'

import { createEngine } from '../src/test/engine'
import { sampleContent } from '../src/test/engine-demo'

/**
 * The /try "LEGION on the phone" picker in a real browser, fake engine, invented clips:
 *
 *     TRY_VIDEOS_SHOTS=<dir> TRY_VIDEOS_LABEL=before|after npx playwright test e2e/try-phone-videos-shots.spec.ts
 */
const OUT = process.env.TRY_VIDEOS_SHOTS ?? path.join(process.cwd(), 'test-results', 'try-phone-videos')
const LABEL = process.env.TRY_VIDEOS_LABEL ?? 'after'

async function open(page: Page) {
  const engine = createEngine({ signedIn: false })
  engine.demo.session = { role: 'recruiter', expires_at: new Date(Date.now() + 3_600_000).toISOString(), ref: '' }
  engine.demo.content = {
    ...sampleContent(),
    phone: {
      title: 'LEGION on the phone',
      intro: 'Cut from one recording.',
      clips: [
        { title: 'Wake word and barge-in', body: 'Say the name, ask, and interrupt it.', video: '/fake-media/a.mp4' },
        { title: 'Morning briefing', body: 'One phrase runs a procedure.', video: '/fake-media/b.mp4' },
        { title: 'Car check over OBD', body: 'The dongle reads trouble codes.', video: '/fake-media/c.mp4' },
      ],
    },
  }
  await page.route('**/api/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    let reply: { status: number; body?: unknown }
    try {
      reply = engine.handle(request.method(), url.pathname, url.searchParams, undefined)
    } catch {
      reply = { status: 204 }
    }
    await route.fulfill({
      status: reply.status,
      contentType: 'application/json',
      body: reply.body === undefined ? '' : JSON.stringify(reply.body),
    })
  })
  await page.route('**/fake-media/*', (route) => route.fulfill({ status: 404, body: '' }))
  await page.goto('/try')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
}

for (const [name, size] of [['desktop', { width: 1280, height: 800 }], ['phone', { width: 390, height: 844 }]] as const) {
  test(`phone videos ${LABEL} ${name}`, async ({ page }) => {
    await page.setViewportSize(size)
    await open(page)
    const section = page.locator('#phone')
    await section.locator('.rc-player').scrollIntoViewIfNeeded()
    await page.evaluate(() => {
      const r = document.querySelector('#phone .rc-player')!.getBoundingClientRect()
      window.scrollBy(0, r.top - 80)
    })
    await page.screenshot({ path: path.join(OUT, `${LABEL}-${name}.png`) })
    if (LABEL === 'after') {
      const y0 = await page.evaluate(() => window.scrollY)
      const top0 = await section.locator('.rc-player').evaluate((e) => e.getBoundingClientRect().top)
      await section.getByRole('tab', { name: /Car check over OBD/ }).click()
      await expect(section.getByRole('tab', { name: /Car check over OBD/ })).toHaveAttribute('aria-selected', 'true')
      expect(await page.evaluate(() => window.scrollY)).toBe(y0)
      expect(await section.locator('.rc-player').evaluate((e) => e.getBoundingClientRect().top)).toBe(top0)
      await page.screenshot({ path: path.join(OUT, `${LABEL}-${name}-switched.png`) })
    }
  })
}
