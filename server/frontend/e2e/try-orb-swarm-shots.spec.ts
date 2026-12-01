import fs from 'node:fs'
import path from 'node:path'

import { expect, test, type Browser, type Page } from '@playwright/test'

import { createEngine, type Engine } from '../src/test/engine'
import { sampleContent } from '../src/test/engine-demo'

/**
 * The /try orb's swarm (ticket #532, prototype C) in a REAL browser, for looking and timing:
 *   - frame intervals and the time spent in animation-frame callbacks, at rest and while the
 *     points fly, at 1440 x 900 @2x and at 384 x 832 @3x with the CPU slowed 4x;
 *   - filmstrips of the flight down, a reversal mid-flight, and the reduced-motion crossfade.
 * Headless Chromium ticks at 60 Hz and rasterises canvas in software, so its numbers are not a
 * headed browser's: read them against each other, not against a display's refresh. Fake engine,
 * invented content.
 *
 *     ORB_OUT=<dir> ORB_BASE_URL=<url> npx playwright test e2e/try-orb-swarm-shots.spec.ts
 */

if (process.env.ORB_BASE_URL) test.use({ baseURL: process.env.ORB_BASE_URL })

const OUT = process.env.ORB_OUT ?? path.join(process.cwd(), 'test-results', 'try-orb-swarm')

interface Size {
  tag: string
  width: number
  height: number
  scale: number
  cpu: number
  mobile: boolean
}

const SIZES: Size[] = [
  { tag: 'desk', width: 1440, height: 900, scale: 2, cpu: 1, mobile: false },
  { tag: 'phone', width: 384, height: 832, scale: 3, cpu: 4, mobile: true },
]

/** Times every animation-frame callback and the interval between frames, until read. */
const TIMING = `
(() => {
  const raf = window.requestAnimationFrame.bind(window)
  const w = window
  w.__orbTiming = { on: false, work: [], frames: [], frameWork: 0, last: 0 }
  window.requestAnimationFrame = (cb) => raf((now) => {
    const t0 = performance.now()
    try { cb(now) } finally { if (w.__orbTiming.on) w.__orbTiming.frameWork += performance.now() - t0 }
  })
  const tick = (now) => {
    const s = w.__orbTiming
    if (s.on) {
      if (s.last) { s.frames.push(now - s.last); s.work.push(s.frameWork) }
      s.frameWork = 0
      s.last = now
    }
    raf(tick)
  }
  raf(tick)
})()
`

async function open(page: Page) {
  const engine: Engine = createEngine({ signedIn: false, assistant: { companionName: 'Alfred', engine: 'cascade' } })
  engine.demo.session = { role: 'recruiter', expires_at: new Date(Date.now() + 3_600_000).toISOString(), ref: 'acme' }
  engine.demo.content = sampleContent()
  await page.route('**/api/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    let reply: { status: number; body?: unknown }
    try {
      reply = engine.handle(request.method(), url.pathname, url.searchParams, undefined)
    } catch {
      reply = { status: 204 }
    }
    await route.fulfill({ status: reply.status, contentType: 'application/json', body: reply.body === undefined ? '' : JSON.stringify(reply.body) })
  })
  await page.goto('/try')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  await page.evaluate(() => document.fonts.ready)
  await page.waitForTimeout(800)
}

/**
 * A scroll just past where the orb leaves (`orb-flight.ts`: 30% of the stage's travel), as a reader's
 * wheel reaches it: the stage's orb is still on screen as its points go. `ORB_PAST=1` scrolls well
 * past the stage instead (where the flight before #532 had landed).
 */
async function restY(page: Page): Promise<number> {
  const past = process.env.ORB_PAST === '1'
  return page.evaluate((far) => {
    const stage = document.querySelector('[data-stage="orb"]')!.closest('section')!
    const travel = Math.max(360, stage.getBoundingClientRect().bottom + window.scrollY - window.innerHeight * 0.4)
    return Math.round(far ? travel + 80 : travel * 0.35)
  }, past)
}

async function measure(page: Page, ms: number) {
  await page.evaluate(() => {
    const s = (window as unknown as { __orbTiming: { on: boolean; work: number[]; frames: number[]; last: number; frameWork: number } }).__orbTiming
    Object.assign(s, { on: true, work: [], frames: [], last: 0, frameWork: 0 })
  })
  await page.waitForTimeout(ms)
  return page.evaluate(() => {
    const s = (window as unknown as { __orbTiming: { on: boolean; work: number[]; frames: number[] } }).__orbTiming
    s.on = false
    const stats = (values: number[]) => {
      const sorted = values.slice().sort((a, b) => a - b)
      const at = (q: number) => sorted[Math.min(sorted.length - 1, Math.floor(q * sorted.length))] ?? 0
      const mean = values.reduce((a, b) => a + b, 0) / Math.max(1, values.length)
      return { n: values.length, mean: +mean.toFixed(2), p95: +at(0.95).toFixed(2), max: +(sorted[sorted.length - 1] ?? 0).toFixed(2) }
    }
    const interval = stats(s.frames)
    return {
      fps: +(1000 / Math.max(1, interval.mean)).toFixed(1),
      interval,
      over18: s.frames.filter((f) => f > 18).length,
      work: stats(s.work),
    }
  })
}

/** Shots every `every` ms after `act`, then one picture of them side by side. */
async function filmstrip(page: Page, name: string, act: () => Promise<void>, count: number, every: number) {
  const frames: Buffer[] = []
  const t0 = Date.now()
  await act()
  const stamps: number[] = []
  for (let i = 0; i < count; i++) {
    const due = t0 + i * every
    const wait = due - Date.now()
    if (wait > 0) await page.waitForTimeout(wait)
    stamps.push(Date.now() - t0)
    frames.push(await page.screenshot({ scale: 'css' }))
  }
  return { name, frames, stamps }
}

async function compose(browser: Browser, file: string, strip: { frames: Buffer[]; stamps: number[] }, columns: number) {
  const page = await browser.newPage()
  await page.setContent('<canvas id="c"></canvas>')
  await page.evaluate(
    async ({ images, stamps, columns }) => {
      const loaded = await Promise.all(
        images.map(
          (src) =>
            new Promise<HTMLImageElement>((resolve) => {
              const img = new Image()
              img.onload = () => resolve(img)
              img.src = src
            }),
        ),
      )
      const k = Math.min(1, 480 / loaded[0].width)
      const w = Math.round(loaded[0].width * k)
      const h = Math.round(loaded[0].height * k)
      const rows = Math.ceil(loaded.length / columns)
      const canvas = document.getElementById('c') as HTMLCanvasElement
      canvas.width = columns * w
      canvas.height = rows * (h + 22)
      const ctx = canvas.getContext('2d')!
      ctx.fillStyle = '#fff'
      ctx.fillRect(0, 0, canvas.width, canvas.height)
      ctx.font = '14px sans-serif'
      loaded.forEach((img, i) => {
        const x = (i % columns) * w
        const y = Math.floor(i / columns) * (h + 22)
        ctx.fillStyle = '#000'
        ctx.fillText(`${stamps[i]} ms`, x + 6, y + 16)
        ctx.drawImage(img, x, y + 22, w, h)
        ctx.strokeStyle = '#999'
        ctx.strokeRect(x + 0.5, y + 22.5, w - 1, h - 1)
      })
    },
    { images: strip.frames.map((b) => `data:image/png;base64,${b.toString('base64')}`), stamps: strip.stamps, columns },
  )
  await page.locator('#c').screenshot({ path: file })
  await page.close()
}

for (const size of SIZES) {
  test(`orb swarm at ${size.tag}`, async ({ browser }) => {
    test.setTimeout(240_000)
    fs.mkdirSync(OUT, { recursive: true })
    const context = await browser.newContext({
      viewport: { width: size.width, height: size.height },
      deviceScaleFactor: size.scale,
      isMobile: size.mobile,
      hasTouch: size.mobile,
    })
    await context.addInitScript(TIMING)
    const page = await context.newPage()
    await open(page)
    const y = await restY(page)
    const jump = (to: number) => page.evaluate((v) => window.scrollTo({ top: v, behavior: 'instant' }), to)

    // Timing, with the CPU slowed where the size says so.
    const cdp = await context.newCDPSession(page)
    await cdp.send('Emulation.setCPUThrottlingRate', { rate: size.cpu })
    const numbers: Record<string, unknown> = { size, restY: y }
    numbers.settledTop = await measure(page, 1500)
    await jump(y)
    numbers.flightDown = await measure(page, 2500)
    await page.waitForTimeout(2500)
    numbers.settledRest = await measure(page, 1500)
    await jump(0)
    numbers.flightUp = await measure(page, 2500)
    await cdp.send('Emulation.setCPUThrottlingRate', { rate: 1 })
    numbers.points = await page.evaluate(() => {
      const canvas = document.querySelector('[data-stage="side"] canvas')
      return { points: canvas?.getAttribute('data-points') ?? null, flyers: canvas?.getAttribute('data-flyers') ?? null }
    })
    fs.writeFileSync(path.join(OUT, `${size.tag}-numbers.json`), JSON.stringify(numbers, null, 1))
    console.log(size.tag, JSON.stringify(numbers))

    // Pictures, unthrottled (a screenshot under a slowed CPU takes longer than the flight).
    await page.waitForTimeout(2500)
    await page.screenshot({ path: path.join(OUT, `${size.tag}-0-top.png`) })
    const down = await filmstrip(page, 'down', () => jump(y), 12, 250)
    await page.waitForTimeout(1500)
    await page.screenshot({ path: path.join(OUT, `${size.tag}-1-rest.png`) })
    await compose(browser, path.join(OUT, `${size.tag}-strip-down.png`), down, 4)
    await jump(0)
    await page.waitForTimeout(3000)
    const reverse = await filmstrip(
      page,
      'reverse',
      async () => {
        await jump(y)
        await page.waitForTimeout(700)
        await jump(0)
      },
      10,
      250,
    )
    await compose(browser, path.join(OUT, `${size.tag}-strip-reverse.png`), reverse, 5)
    await context.close()

    // Reduced motion: nothing travels.
    const still = await browser.newContext({
      viewport: { width: size.width, height: size.height },
      deviceScaleFactor: size.scale,
      isMobile: size.mobile,
      hasTouch: size.mobile,
      reducedMotion: 'reduce',
    })
    const quiet = await still.newPage()
    await open(quiet)
    const qy = await restY(quiet)
    const reduced = await filmstrip(quiet, 'reduced', () => quiet.evaluate((v) => window.scrollTo({ top: v, behavior: 'instant' }), qy).then(() => undefined), 8, 120)
    await compose(browser, path.join(OUT, `${size.tag}-strip-reduced.png`), reduced, 4)
    await still.close()
  })
}
