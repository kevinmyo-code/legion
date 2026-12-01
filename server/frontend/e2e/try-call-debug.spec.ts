import fs from 'node:fs'
import path from 'node:path'

import { expect, test, type Page } from '@playwright/test'

import { createEngine, type Engine } from '../src/test/engine'
import { sampleContent } from '../src/test/engine-demo'

/**
 * The live debug and audit panel beside the store-rep call (ticket 522) in a REAL browser, for
 * LOOKING: wide, and at a phone's width where it starts collapsed. The engine's routes answer from
 * invented data here (the log below is made up; this is the panel's own rendering, not a live call):
 *
 *     DEBUG_OUT=<dir>  npx playwright test e2e/try-call-debug.spec.ts
 */

if (process.env.STORY_BASE_URL) test.use({ baseURL: process.env.STORY_BASE_URL })

const OUT = process.env.DEBUG_OUT ?? path.join(process.cwd(), 'test-results', 'call-debug')
const LOREM = 'Lorem ipsum dolor sit amet, consectetur adipiscing elit.'

const SHOP = {
  active: true,
  shop_name: 'Larkspur & Pine',
  products: [{ sku: 'LP-PK40', name: 'Ridgeline 40L Daypack', category: 'packs', price_cents: 12900, in_stock: 14, blurb: '' }],
  orders: [],
  callback: 'off',
}

const TURN = (n: number, heard: string, said: string, tools: unknown[], over: object = {}) => ({
  n,
  kind: 'turn',
  status: 'done',
  status_words: 'answered',
  at: '12-01 09:00:03.000',
  spoken: true,
  heard,
  heard_typed: false,
  said,
  stages: {
    audio_ms: 2100,
    stt_ms: 410,
    model_first_token_ms: 520,
    model_total_ms: 1500,
    first_sentence_ms: 1200,
    tts_first_audio_ms: 1700,
    first_sound_ms: 350,
    turn_ms: 2600,
  },
  browser: { reply_ms: 1300, first_audio_ms: 900 },
  model: 'gemini-flash',
  rounds: [
    { model: 'gemini-flash', first_token_ms: 520, total_ms: 800, prompt_tokens: 4500, cached_tokens: 3900, output_tokens: 20 },
    { model: 'gemini-flash', first_token_ms: 300, total_ms: 700, prompt_tokens: 4700, cached_tokens: 4200, output_tokens: 44 },
  ],
  tokens: { prompt: 9200, cached: 8100, output: 64 },
  tools,
  guards: [{ name: 'money_dropped', count: 1 }],
  fillers: [
    { kind: 'acknowledgement', at_ms: 120, line: null },
    { kind: 'lookup line', at_ms: 300, line: 'One moment.' },
  ],
  interrupted: false,
  addressed: null,
  ...over,
})

const LOG = {
  state: 'ok',
  cursor: 'c:9',
  conversation_id: 'abcdef12-0000-0000-0000-000000000000',
  started_at: '2026-12-01T09:00:00Z',
  updated_at: '2026-12-01T09:00:09Z',
  open: false,
  route: 'cascade: speech-to-text, then the text model with tools, then text-to-speech',
  model: 'gemini-flash',
  end_reason: 'visitor closed the call',
  not_measured: [
    'Speech-to-text runs once on the whole utterance on this engine, so there are no streamed partials: the final transcript is shown.',
    'Voice barge-in is switched off in this build: a tap or typing cuts a reply, and the cut is listed under events. No reaction time is measured for it.',
    'Time spent in the browser before the audio is sent (detecting the end of speech) is not timed.',
  ],
  totals: { turns: 2, tool_calls: 3, refusals: 1, guards_fired: 2, median_first_sound_ms: 350 },
  turns: [
    TURN(1, 'I need a daypack for weekend hikes.', 'The Ridgeline 40 litre daypack is $129.00, and 14 are in stock.', [
      { id: 'c1', name: 'shop_lookup', args: { query: 'daypack' }, at: 't', ok: true, outcome: 'ok', ms: 38, result: 'LP-PK40 Ridgeline 40L Daypack, $129.00, 14 in stock.', refused: false, source: 'shop', source_words: 'the made-up shop (invented data)' },
    ]),
    TURN(2, 'Show my cars.', 'Sorry, that is not something I can do here.', [
      { id: 'c2', name: 'read_records', args: { table: 'vehicles' }, at: 't', ok: false, outcome: 'refused', ms: 4, result: 'That is not available here.', refused: true, source: 'household', source_words: "this visit's throwaway household (invented data)" },
      { id: 'c3', name: 'shop_quote', args: { items: [{ sku: 'LP-PK40', qty: 1 }] }, at: 't', ok: true, outcome: 'ok', ms: 61, result: 'Quote: $129.00 plus shipping.', refused: false, source: 'shop', source_words: 'the made-up shop (invented data)' },
    ], { status: 'cancelled', status_words: 'cut off', interrupted: true, guards: [] }),
  ],
  events: [
    { at: '12-01 09:00:06.000', kind: 'interrupted', detail: 'source: tap' },
    { at: '12-01 09:00:09.000', kind: 'session_end', detail: 'visitor closed the call' },
  ],
  in_flight: null,
}

async function open(page: Page) {
  const engine: Engine = createEngine({ signedIn: false, assistant: { companionName: 'Alfred', engine: 'cascade' } })
  engine.demo.session = { role: 'recruiter', expires_at: new Date(Date.now() + 3_600_000).toISOString(), ref: 'acme' }
  engine.demo.content = {
    ...sampleContent(),
    project_sections: [
      { id: 'fake-store', title: 'Fake store rep', intro: LOREM, parts: [{ title: 'Fake check', body: LOREM }], theme: 'shop', orb_mark: 'larkspur', widget: 'store_rep' },
    ],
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
    await route.fulfill({ status: reply.status, contentType: 'application/json', body: reply.body === undefined ? '' : JSON.stringify(reply.body) })
  })
  const json = (body: unknown) => ({ status: 200, contentType: 'application/json', body: JSON.stringify(body) })
  await page.route('**/api/demo/shop/state', (route) => route.fulfill(json(SHOP)))
  await page.route('**/api/demo/call-debug**', (route) => route.fulfill(json(LOG)))
  await page.goto('/try')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  await page.evaluate(() => document.fonts.ready)
  await page.waitForTimeout(600)
}

for (const size of [
  { name: 'desk', width: 1440, height: 900, collapsed: false },
  { name: 'phone-384', width: 384, height: 800, collapsed: true },
] as const) {
  test(`the call debug panel at ${size.width} x ${size.height}`, async ({ browser }) => {
    fs.mkdirSync(OUT, { recursive: true })
    const context = await browser.newContext({ viewport: { width: size.width, height: size.height }, deviceScaleFactor: size.width < 900 ? 2 : 1 })
    const page = await context.newPage()
    await open(page)
    const panel = page.getByTestId('call-debug')
    await panel.scrollIntoViewIfNeeded()
    await expect(panel).toHaveJSProperty('open', !size.collapsed)
    // The page's mood and mark change as the section arrives: let them settle before looking.
    await page.waitForTimeout(2200)
    await page.screenshot({ path: path.join(OUT, `${size.name}-1-before-a-call.png`) })
    if (size.collapsed) await panel.getByText('Call debug and audit').click()
    await page.getByRole('button', { name: 'Show the last call on this visit' }).click()
    await expect(page.getByText('Tool calls (2)').first()).toBeVisible()
    await expect(page.getByText('End of call: visitor closed the call.')).toBeVisible()
    await panel.scrollIntoViewIfNeeded()
    await page.screenshot({ path: path.join(OUT, `${size.name}-2-panel-top.png`) })
    await panel.screenshot({ path: path.join(OUT, `${size.name}-3-panel-full.png`) })
    // The page never grows sideways because of a table.
    const overflowX = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
    expect(overflowX).toBe(0)
    await context.close()
  })
}
