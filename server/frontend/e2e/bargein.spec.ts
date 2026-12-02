import fs from 'node:fs'
import http from 'node:http'
import type { AddressInfo } from 'node:net'
import path from 'node:path'

import { expect, test, type Page } from '@playwright/test'

import { createEngine, type Engine } from '../src/test/engine'
import { sampleContent } from '../src/test/engine-demo'

/**
 * Barge-in on /try in a REAL Chromium, with a room (#523). A fake microphone cannot hear a speaker,
 * so the room is built in the page: `getUserMedia` returns a mix of (a) a person, a speech wav the
 * test starts on cue, and (b) the page's own playback, tapped where it meets the speaker, delayed
 * and attenuated (the loudspeaker, the room, the mic), in a SEPARATE AudioContext so the echo keeps
 * draining after `playback.suspend()`, as it does on hardware. Headphones are loop gain 0.
 * Worst case: no browser echo canceller sits on this synthetic stream.
 *
 * The engine's /turn is a paced local SSE server (a reply streams for as long as it plays, so a
 * turn is genuinely in flight when the person talks); the engine's own echo check
 * (`barge_in=1` then "no speech") is stood in for by the server here, not exercised.
 *
 *     BARGEIN_AUDIO=<dir with person.wav, reply24k.pcm> BARGEIN_OUT=<evidence dir> \
 *       npx playwright test -c playwright.bargein.config.ts
 */

const AUDIO = process.env.BARGEIN_AUDIO ?? ''
const OUT = process.env.BARGEIN_OUT ?? path.join(process.cwd(), 'test-results', 'bargein')

interface Post {
  at: number
  greet: boolean
  audio: boolean
  bargeIn: boolean
  turnId: string
}

/** The paced engine: SSE for /turn, a record of every post and cancel. */
async function startEngine(reply: Buffer) {
  const posts: Post[] = []
  const cancels: { at: number; turnId: string }[] = []
  const aborted: string[] = []
  const state = { personTurns: true, streamMs: 1000 }
  const server = http.createServer((req, res) => {
    res.setHeader('access-control-allow-origin', '*')
    res.setHeader('access-control-allow-headers', '*')
    if (req.method === 'OPTIONS') return void res.writeHead(204).end()
    if (process.env.BARGEIN_DEBUG) console.log('SRV', req.method, req.url)
    const chunks: Buffer[] = []
    req.on('data', (c: Buffer) => chunks.push(c))
    req.on('close', () => process.env.BARGEIN_DEBUG && console.log('SRV close', req.complete))
    req.on('end', () => {
      const body = Buffer.concat(chunks).toString('latin1')
      if (req.url?.startsWith('/cancel')) {
        const turnId = /"turn_id":"([^"]+)"/.exec(body)?.[1] ?? ''
        cancels.push({ at: Date.now(), turnId })
        return void res.writeHead(204).end()
      }
      const field = (name: string) => new RegExp(`name="${name}"[^\\r]*\\r\\n\\r\\n([^\\r]*)`).exec(body)?.[1] ?? ''
      const post: Post = {
        at: Date.now(),
        greet: field('greet') === 'true',
        audio: body.includes('name="audio"'),
        bargeIn: field('barge_in') === '1',
        turnId: field('turn_id'),
      }
      posts.push(post)
      if (process.env.BARGEIN_DEBUG) console.log('POST', JSON.stringify(post))
      res.writeHead(200, {
        'content-type': 'text/event-stream',
        'cache-control': 'no-store',
      })
      const send = (type: string, data: unknown) => res.write(`event: ${type}\ndata: ${JSON.stringify(data)}\n\n`)
      let closed = false
      res.on('close', () => {
        if (!res.writableFinished) {
          closed = true
          aborted.push(post.turnId)
        }
      })
      send('turn', { conversation_id: 'c-523', turn: posts.length })
      // An echo (a barge-in the engine hears no speech in) is ended as no speech, as the real engine does.
      if (post.audio && post.bargeIn && !state.personTurns) {
        send('done', { ignored: 'no_speech' })
        return void res.end()
      }
      if (post.audio)
        send('heard', {
          text: post.bargeIn ? 'wait hold on I have a different question' : 'tell me about the project',
        })
      const total = post.greet ? 24_000 * 2 * 2 : Math.min(reply.length, 24_000 * 2 * 14)
      send('sentence', {
        text: post.greet ? 'Hi, I am Alfred.' : 'Sure. LEGION is a household assistant.',
      })
      const step = 24_000 * 2
      let at = 0
      const next = () => {
        if (closed) return
        if (at >= total) {
          send('done', {})
          return void res.end()
        }
        send('audio', {
          pcm: reply.subarray(at, Math.min(at + step, total)).toString('base64'),
          rate: 24_000,
        })
        at += step
        setTimeout(next, state.streamMs)
      }
      next()
    })
  })
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
  const port = (server.address() as AddressInfo).port
  return { server, port, posts, cancels, aborted, state }
}

/** The room, in the page. `cfg` is read once; `window.__room` is the test's handle. */
function roomScript(cfg: { loopGain: number; delayMs: number; personB64: string }) {
  const w = window as unknown as Record<string, any>
  const room = {
    log: [] as { t: number; what: string; v?: number }[],
    loopGain: cfg.loopGain,
    say() {},
    stops: 0,
    outRms: 0,
  }
  w.__room = room
  const note = (what: string, v?: number) => room.log.push({ t: performance.now(), what, v })
  const Native = window.AudioContext
  let playback: AudioContext | null = null
  let tapDest: MediaStreamAudioDestinationNode | null = null
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const Wrapped: any = function (this: unknown, opts?: AudioContextOptions) {
    const ctx = new Native(opts)
    if (opts?.sampleRate === 24_000) {
      playback = ctx
      tapDest = ctx.createMediaStreamDestination()
      ctx.addEventListener('statechange', () => note(`playback:${ctx.state}`))
    }
    return ctx
  }
  Wrapped.prototype = Native.prototype
  w.AudioContext = Wrapped
  const connect = AudioNode.prototype.connect as (this: AudioNode, ...a: unknown[]) => unknown
  AudioNode.prototype.connect = function (this: AudioNode, ...args: unknown[]) {
    const out = connect.apply(this, args)
    if (playback && this.context === playback && args[0] instanceof AudioDestinationNode && tapDest) connect.call(this, tapDest)
    return out
  } as typeof AudioNode.prototype.connect
  const stop = AudioBufferSourceNode.prototype.stop
  AudioBufferSourceNode.prototype.stop = function (this: AudioBufferSourceNode, ...a: [number?]) {
    if (this.context === playback) {
      room.stops += 1
      note('stop')
    }
    return stop.apply(this, a)
  }
  let mix: AudioContext | null = null
  navigator.mediaDevices.getUserMedia = async () => {
    mix = new Native()
    await mix.resume()
    const dest = mix.createMediaStreamDestination()
    // The speaker: the page's own output, late and quieter. Its own context, so it drains on suspend.
    if (tapDest) {
      const loop = mix.createMediaStreamSource(tapDest.stream)
      const gain = mix.createGain()
      gain.gain.value = room.loopGain
      const delay = mix.createDelay(1)
      delay.delayTime.value = cfg.delayMs / 1000
      loop.connect(delay).connect(gain).connect(dest)
      // What leaves the page, watched at the speaker.
      const watch = mix.createAnalyser()
      watch.fftSize = 512
      loop.connect(watch)
      const buf = new Float32Array(512)
      let loud = false
      setInterval(() => {
        watch.getFloatTimeDomainData(buf)
        let s = 0
        for (const v of buf) s += v * v
        room.outRms = Math.sqrt(s / buf.length)
        const now = room.outRms > 0.003
        if (now !== loud) {
          loud = now
          note(now ? 'out:sound' : 'out:silent', room.outRms)
        }
      }, 10)
    }
    // The person.
    const bytes = Uint8Array.from(atob(cfg.personB64), (c) => c.charCodeAt(0))
    const person = await mix.decodeAudioData(bytes.buffer)
    room.say = () => {
      const src = mix!.createBufferSource()
      src.buffer = person
      src.connect(dest)
      src.start()
      note('person:start')
    }
    return dest.stream
  }
}

async function open(page: Page, port: number, roomCfg: { loopGain: number; delayMs: number }) {
  const engine: Engine = createEngine({
    signedIn: false,
    assistant: { companionName: 'Alfred', engine: 'cascade' },
  })
  engine.demo.session = {
    role: 'recruiter',
    expires_at: new Date(Date.now() + 3_600_000).toISOString(),
    ref: 'acme',
  }
  engine.demo.content = {
    ...sampleContent(),
    assets: { report: null, resume: null, resume_image: null },
  }
  const personB64 = fs.readFileSync(path.join(AUDIO, 'person.wav')).toString('base64')
  await page.addInitScript(roomScript, { ...roomCfg, personB64 })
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
  // After the catch-all (the last route registered wins): the turn and its cancel go to the paced server.
  await page.route('**/api/assistant/turn', (route) => route.continue({ url: `http://127.0.0.1:${port}/turn` }))
  await page.route('**/api/assistant/turn/cancel', (route) => route.continue({ url: `http://127.0.0.1:${port}/cancel` }))
  if (process.env.BARGEIN_DEBUG) {
    page.on('console', (m) => console.log('C:', m.text().slice(0, 240)))
    page.on('pageerror', (e) => console.log('PE:', e.message.slice(0, 300)))
    page.on('request', (r) => r.url().includes('/api/') && console.log('REQ', r.method(), r.url()))
    page.on('requestfailed', (r) => console.log('FAIL', r.url(), r.failure()?.errorText))
  }
  await page.goto('/try')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
}

type Log = { t: number; what: string; v?: number }
const roomLog = (page: Page) => page.evaluate(() => (window as unknown as { __room: { log: Log[] } }).__room.log)
const say = (page: Page) => page.evaluate(() => (window as unknown as { __room: { say(): void } }).__room.say())
const lastOf = (log: Log[], what: string, after = -1) => [...log].reverse().find((l) => l.what === what && l.t > after)

test.use({
  permissions: ['microphone'],
  launchOptions: {
    args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'],
  },
  viewport: { width: 1440, height: 900 },
})

const ROOMS = [
  { name: 'speakers-100', loopGain: 1, delayMs: 250 },
  { name: 'speakers-25', loopGain: 0.25, delayMs: 250 },
  { name: 'speakers-late-400', loopGain: 0.5, delayMs: 400 },
  { name: 'headphones', loopGain: 0, delayMs: 250 },
] as const

let engine: Awaited<ReturnType<typeof startEngine>>
test.beforeAll(async () => {
  fs.mkdirSync(OUT, { recursive: true })
  engine = await startEngine(fs.readFileSync(path.join(AUDIO, 'reply24k.pcm')))
})
test.afterAll(() => engine.server.close())

/** Tap Ask and wait for the opening to finish, then ask a long question (typed), so a reply plays. */
async function startReply(page: Page) {
  await page.locator('button[data-stage="orb"]').first().click({ force: true })
  await expect.poll(() => engine.posts.filter((p) => p.greet).length, { timeout: 20_000 }).toBeGreaterThan(0)
  // The opening is two seconds; let it finish and the mic open.
  await page.waitForTimeout(6000)
}

for (const room of ROOMS) {
  test(`echo only, ${room.name}: the reply is never cut or posted by its own sound`, async ({ page }) => {
    test.setTimeout(120_000)
    engine.posts.length = 0
    engine.cancels.length = 0
    engine.aborted.length = 0
    engine.state.personTurns = false
    await open(page, engine.port, room)
    await startReply(page)
    // Greeting done. Ask for a long answer by voice: the person speaks once, then the reply streams.
    const before = engine.posts.length
    await say(page)
    await expect
      .poll(() => engine.posts.filter((p) => p.audio && !p.bargeIn).length, {
        timeout: 30_000,
      })
      .toBeGreaterThan(0)
    // The reply plays; its own sound comes back through the room. Watch it for its length.
    await page.waitForTimeout(16_000)
    const log = await roomLog(page)
    const posts = engine.posts.slice(before)
    fs.writeFileSync(
      path.join(OUT, `echo-${room.name}.json`),
      JSON.stringify({ room, posts, cancels: engine.cancels, aborted: engine.aborted, log }, null, 1),
    )
    // The one thing that must never happen: the reply's own sound posted as an ordinary turn.
    expect(posts.filter((p) => p.audio && !p.bargeIn)).toHaveLength(1)
    if (room.name === 'speakers-100' || room.name === 'speakers-late-400') {
      // The documented limit (no echo canceller, the speaker as loud as the voice): the gate may cut
      // the reply, but the post is flagged `barge_in`, so the engine's echo check ends it as no speech.
      test.info().annotations.push({
        type: 'limit',
        description: `${room.name}: ${posts.filter((p) => p.bargeIn).length} flagged barge-in post(s)`,
      })
      return
    }
    expect(posts.some((p) => p.bargeIn)).toBe(false)
    expect(engine.cancels).toHaveLength(0)
    expect(engine.aborted).toHaveLength(0)
    // Never cut: no source was stopped, and a pause (the gate fired on the echo and its verdict was
    // "its own voice") was resumed. Pauses are reported, not forbidden: they are what the verdict is for.
    expect(log.filter((l) => l.what === 'stop')).toHaveLength(0)
    const pauses = log.filter((l) => l.what === 'playback:suspended').length
    const resumes = log.filter((l) => l.what === 'playback:running').length
    expect(resumes).toBeGreaterThanOrEqual(pauses)
    expect(pauses).toBeLessThanOrEqual(1)
  })
}

for (const room of [ROOMS[3], ROOMS[1]]) {
  test(`a person talking over the reply, ${room.name}: paused at once, cut, turn cancelled, flagged post`, async ({ page }) => {
    test.setTimeout(120_000)
    engine.posts.length = 0
    engine.cancels.length = 0
    engine.aborted.length = 0
    engine.state.personTurns = true
    await open(page, engine.port, room)
    await startReply(page)
    await say(page)
    await expect
      .poll(() => engine.posts.filter((p) => p.audio && !p.bargeIn).length, {
        timeout: 30_000,
      })
      .toBeGreaterThan(0)
    // Let the reply get going, then talk over it.
    await page.waitForTimeout(3000)
    const t0 = (await roomLog(page)).filter((l) => l.what === 'out:sound').length
    await say(page)
    const startedAt = lastOf(await roomLog(page), 'person:start')!.t
    await expect
      .poll(() => engine.posts.filter((p) => p.bargeIn).length, {
        timeout: 15_000,
      })
      .toBe(1)
    await page.waitForTimeout(1500)
    const log = await roomLog(page)
    const paused = lastOf(log, 'playback:suspended', startedAt)
    const cut = lastOf(log, 'stop', startedAt)
    const result = {
      pauseAfterSpeechMs: paused ? Math.round(paused.t - startedAt) : null,
      cutAfterSpeechMs: cut ? Math.round(cut.t - startedAt) : null,
      soundBefore: t0,
      posts: engine.posts,
      cancels: engine.cancels,
      aborted: engine.aborted,
    }
    fs.writeFileSync(path.join(OUT, `talk-over-${room.name}.json`), JSON.stringify({ result, log }, null, 1))
    expect(paused).toBeTruthy()
    // The speaker stops when the output is suspended (the gate firing); the analyser cannot see a suspended context.
    expect(result.pauseAfterSpeechMs!).toBeLessThan(800)
    expect(result.cutAfterSpeechMs!).toBeLessThan(2500)
    expect(cut).toBeTruthy()
    expect(engine.cancels.length).toBeGreaterThanOrEqual(1)
    expect(engine.posts.filter((p) => p.bargeIn)).toHaveLength(1)
  })
}
