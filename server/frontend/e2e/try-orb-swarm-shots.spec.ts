import fs from 'node:fs'
import path from 'node:path'

import { expect, test, type Browser, type Page } from '@playwright/test'

import type { DemoContent } from '../src/api/demo'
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

const LOREM = 'Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore.'

/** The invented page with every kind of section (no media files: posters and videos 404). */
function fullContent(): DemoContent {
  const parts = (n: number, label: string) => Array.from({ length: n }, (_, i) => ({ title: `${label} part ${i + 1}`, body: LOREM }))
  return {
    ...sampleContent(),
    projects: [1, 2, 3].map((n) => ({ title: `Fake project ${n}`, line: LOREM, href: '#legion' })),
    legion: { title: 'Fake system', intro: LOREM, diagram_svg: '', diagram_caption: '', parts: parts(6, 'Fake') },
    phone: {
      title: 'Fake phone',
      intro: LOREM,
      clips: Array.from({ length: 7 }, (_, i) => ({ title: `Fake clip ${i + 1}`, body: LOREM, video: `/fake-media/clip-${i + 1}.mp4`, poster: '/fake-media/poster.png' })),
    },
    project_sections: [
      { id: 'fake-ops', title: 'Fake operations', intro: LOREM, parts: parts(4, 'Ops') },
      { id: 'fake-hardware', title: 'Fake hardware', intro: LOREM, parts: parts(5, 'Hardware') },
    ],
  }
}

async function open(page: Page, full = false) {
  const engine: Engine = createEngine({ signedIn: false, assistant: { companionName: 'Alfred', engine: 'cascade' } })
  engine.demo.session = { role: 'recruiter', expires_at: new Date(Date.now() + 3_600_000).toISOString(), ref: 'acme' }
  engine.demo.content = full ? fullContent() : sampleContent()
  await page.route('**/fake-media/**', (route) => route.fulfill({ status: 404, body: '' }))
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

/**
 * Beside the sections the orb changes side as each section crosses the middle of the screen
 * (ticket #546): it flies across as a swarm, and straight back if the reader turns back. Timed at
 * 1440 x 900 @2x and filmed.
 */
test('orb swarm across the page at desk', async ({ browser }) => {
  test.setTimeout(240_000)
  fs.mkdirSync(OUT, { recursive: true })
  const size = SIZES[0]
  const context = await browser.newContext({ viewport: { width: size.width, height: size.height }, deviceScaleFactor: size.scale })
  await context.addInitScript(TIMING)
  const page = await context.newPage()
  await open(page, true)
  // Where each of the first two sections takes over: its top just above the middle of the screen.
  const [right, left] = await page.evaluate(() =>
    ['projects', 'legion'].map((id) => {
      const el = document.getElementById(id)!
      return Math.round(el.getBoundingClientRect().top + window.scrollY - window.innerHeight / 2 + 40)
    }),
  )
  const jump = (to: number) => page.evaluate((v) => window.scrollTo({ top: v, behavior: 'instant' }), to)
  const spot = () => page.evaluate(() => document.querySelector<HTMLElement>('[data-stage="side"] canvas')?.dataset.spot ?? null)
  await jump(right)
  await page.waitForTimeout(4000)
  const numbers: Record<string, unknown> = { size, right, left, before: await spot() }
  await jump(left)
  numbers.across = await measure(page, 2500)
  numbers.after = await spot()
  await page.waitForTimeout(2500)
  numbers.settled = await measure(page, 1000)
  fs.writeFileSync(path.join(OUT, 'desk-across-numbers.json'), JSON.stringify(numbers, null, 1))
  console.log('across', JSON.stringify(numbers))
  expect(numbers.before).toBe('side-right')
  expect(numbers.after).toBe('side-left')
  await jump(right)
  await page.waitForTimeout(4000)
  const across = await filmstrip(page, 'across', () => jump(left).then(() => undefined), 12, 250)
  await compose(browser, path.join(OUT, 'desk-strip-across.png'), across, 4)
  await page.waitForTimeout(3000)
  const back = await filmstrip(
    page,
    'across-back',
    async () => {
      await jump(right)
      await page.waitForTimeout(600)
      await jump(left)
    },
    10,
    250,
  )
  await compose(browser, path.join(OUT, 'desk-strip-across-back.png'), back, 5)
  await context.close()
})

/**
 * Every place the orb's anchor changes on the page (ticket #546): the page by the wheel, top to
 * bottom and back, logging each change of the orb's place, side, pin and rest; then every element
 * that scrolls sideways, scrolled to its end, to see whether any moves the orb. `<size>-map.json`.
 */
for (const size of [SIZES[0], { ...SIZES[1], width: 390, height: 844, cpu: 1 }]) {
  test(`orb anchor map at ${size.tag}`, async ({ browser }) => {
    test.setTimeout(240_000)
    fs.mkdirSync(OUT, { recursive: true })
    const context = await browser.newContext({
      viewport: { width: size.width, height: size.height },
      deviceScaleFactor: 1,
      isMobile: size.mobile,
      hasTouch: size.mobile,
    })
    const page = await context.newPage()
    await open(page, true)
    const look = () =>
      page.evaluate(() => {
        const side = document.querySelector<HTMLElement>('[data-stage="side"]')
        const button = document.querySelector<HTMLElement>('[data-stage="dock-orb"]')
        const r = button?.getBoundingClientRect()
        const canvas = document.querySelector<HTMLElement>('[data-stage="side"] canvas')
        return {
          y: Math.round(window.scrollY),
          shown: side?.dataset.shown ?? null,
          side: side?.dataset.side ?? null,
          pinned: side?.dataset.pinned ?? null,
          rest: side?.dataset.rest ?? null,
          key: canvas?.dataset.spot ?? null,
          orb: r ? [Math.round(r.left + r.width / 2), Math.round(r.top + r.height / 2), Math.round(r.width)] : null,
        }
      })
    const sections = await page.evaluate(() =>
      Array.from(document.querySelectorAll<HTMLElement>('[data-orb-side]')).map((s) => ({
        id: s.id || s.getAttribute('aria-label') || s.className.slice(0, 30),
        side: s.dataset.orbSide,
        pinned: s.dataset.pinned ?? null,
      })),
    )
    const events: unknown[] = []
    let last = ''
    const note = async (why: string) => {
      const now = await look()
      // A change worth a line: anything but the scroll itself (and the stage orb riding with it).
      const sig = JSON.stringify({ ...now, y: 0, orb: now.shown === 'true' ? now.orb : null })
      if (sig !== last) events.push({ why, ...now })
      last = sig
    }
    await page.mouse.move(size.width / 2, 200)
    await note('top')
    for (let step = 0; step < 300; step++) {
      await page.mouse.wheel(0, 160)
      await page.waitForTimeout(40)
      await note('down')
      const now = await page.evaluate(() => ({ y: window.scrollY, max: document.documentElement.scrollHeight - window.innerHeight }))
      if (now.y >= now.max - 1) break
    }
    for (let step = 0; step < 300; step++) {
      await page.mouse.wheel(0, -160)
      await page.waitForTimeout(40)
      await note('up')
      if ((await page.evaluate(() => window.scrollY)) <= 0) break
    }
    // Everything that scrolls sideways: scrolled to its end, does the orb move?
    const sideways = await page.evaluate(() =>
      Array.from(document.querySelectorAll<HTMLElement>('body *'))
        .filter((el) => el.scrollWidth > el.clientWidth + 2 && ['auto', 'scroll'].includes(getComputedStyle(el).overflowX))
        .map((el, i) => {
          el.dataset.sidewaysProbe = String(i)
          return { i, what: `${el.tagName.toLowerCase()}.${Array.from(el.classList).join('.')}`, label: el.getAttribute('aria-label') }
        }),
    )
    const swipes: unknown[] = []
    for (const s of sideways) {
      await page.evaluate((i) => document.querySelector(`[data-sideways-probe="${i}"]`)!.scrollIntoView({ block: 'center' }), s.i)
      await page.waitForTimeout(600)
      const a = await look()
      await page.evaluate((i) => {
        const el = document.querySelector<HTMLElement>(`[data-sideways-probe="${i}"]`)!
        el.scrollLeft = el.scrollWidth
      }, s.i)
      await page.waitForTimeout(600)
      const b = await look()
      swipes.push({ ...s, orbBefore: a, orbAfter: b, moved: JSON.stringify(a.orb) !== JSON.stringify(b.orb) || a.key !== b.key })
    }
    fs.writeFileSync(path.join(OUT, `${size.tag}-map.json`), JSON.stringify({ size, sections, events, swipes }, null, 1))
    console.log(size.tag, 'sections', sections.length, 'events', events.length, 'sideways', sideways.length)
    await context.close()
  })
}
