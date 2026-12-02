import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, test, vi } from 'vitest'

import { AssistantProvider, useAssistant } from '@/assistant/assistant-context'
import type { CascadeDeps, TurnStart } from '@/assistant/cascade-client'
import type { SseEvent } from '@/assistant/sse'
import { AudioError } from '@/assistant/audio'
import { FakeAudio, settle } from '@/test/fake-live'

import { StoreRepSection } from './store-rep-section'

/**
 * The store-rep demo as a section of /try (Kevin, 2026-11-22): one control that switches the visit
 * to the store rep and talks in the same tap (the greeting waits for the switch), the after-call
 * card in the section when a store-rep conversation ends, and the shop's own mark. Invented shop,
 * invented call.
 */

const STATE = {
  active: false,
  shop_name: 'Larkspur & Pine',
  products: [
    { sku: 'LP-PK40', name: 'Ridgeline 40L Daypack', category: 'packs', price_cents: 12900, in_stock: 14, blurb: '' },
  ],
  orders: [],
  callback: 'off',
}

const CARD = {
  outcome: 'browsing',
  outcome_words: 'No sale',
  summary: ['1 visitor turn.'],
  transcript: [{ who: 'visitor', text: 'Hi', typed: true, at: '11-22 10:00:00.000' }],
  turns: [],
  median_first_audio_ms: null,
  first_audio_samples: 0,
  record: { record_type: 'call', outcome: 'browsing' },
}

afterEach(() => {
  vi.unstubAllGlobals()
  hold = null
})

let hold: Promise<void> | null = null

function serve(state: typeof STATE, log: string[]) {
  let current = state
  vi.stubGlobal('fetch', async (input: Request) => {
    const { pathname } = new URL(input.url)
    log.push(`${input.method} ${pathname}`)
    const json = (body: unknown) =>
      new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })
    if (pathname === '/api/demo/shop/state') return json(current)
    if (pathname === '/api/demo/shop/scenario') {
      // The switch takes a while: the greeting must not go before it lands.
      await new Promise((resolve) => setTimeout(resolve, 60))
      if (hold) await hold
      log.push('scenario switched')
      const body = (await input.json()) as { active: boolean }
      current = { ...current, active: body.active }
      return json(current)
    }
    if (pathname === '/api/demo/shop/call-card') return json(CARD)
    return new Response('{}', { status: 501 })
  })
}

function Send() {
  const { client, state } = useAssistant()
  return (
    <>
      <button onClick={() => client.send('Thanks, that will be all.')}>send</button>
      <button onClick={() => client.send('And one more thing.')}>send more</button>
      <button onClick={() => client.reset()}>reset</button>
      <button onClick={() => void client.startVoice()}>orb tap</button>
      <button onClick={() => client.stopVoice()}>close</button>
      <span data-testid="activity">{state.activity}</span>
    </>
  )
}

/** What the stream says to each turn in order (the last repeats): `end` closes the conversation. */
interface Reply {
  text: string
  end: boolean
}
const HANG = '<hang>'
const ONE_REPLY: Reply[] = [{ text: 'Thanks for shopping.', end: true }]

function mount(log: string[], audio = new FakeAudio(), replies: Reply[] = ONE_REPLY) {
  let asked = 0
  async function* answer(): AsyncGenerator<SseEvent> {
    const reply = replies[Math.min(asked++, replies.length - 1)]
    yield { type: 'turn', data: { conversation_id: 'c-1', turn: 0 } }
    // A turn that has begun and says nothing yet: the call is live with no lines.
    if (reply.text === HANG) await new Promise(() => {})
    if (reply.text) yield { type: 'sentence', data: { text: reply.text } }
    yield { type: 'done', data: { status: 'done', final_text: reply.text, end: reply.end } }
  }
  const deps: CascadeDeps = {
    startTurn: async (request): Promise<TurnStart> => {
      log.push(request.greet ? 'TURN greet' : 'TURN')
      return { ok: true, events: answer() }
    },
    cancelTurn: () => {},
    audio: () => audio,
    now: () => Date.now(),
    utcOffsetMinutes: () => 0,
  }
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <AssistantProvider voiceFirst={{ prepare: async () => true }} cascadeDeps={deps}>
        <Send />
        <StoreRepSection />
      </AssistantProvider>
    </QueryClientProvider>,
  )
}

describe('StoreRepSection', () => {
  test('"Talk to the store rep" switches the visit and talks in the same tap; the greeting waits for the switch', async () => {
    const log: string[] = []
    serve(STATE, log)
    mount(log)
    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Talk to the store rep' }))
      await new Promise((resolve) => setTimeout(resolve, 150))
      await settle()
    })
    const switched = log.indexOf('scenario switched')
    const greeted = log.indexOf('TURN greet')
    expect(switched).toBeGreaterThanOrEqual(0)
    expect(greeted).toBeGreaterThan(switched)
    // On: the way back shows.
    expect(await screen.findByRole('button', { name: 'Back to the LEGION guide' })).toBeInTheDocument()
  })

  test('the mic opens in the tap, before the switch lands', async () => {
    const log: string[] = []
    let release: () => void = () => {}
    hold = new Promise<void>((resolve) => (release = resolve))
    serve(STATE, log)
    const audio = new FakeAudio()
    mount(log, audio)
    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Talk to the store rep' }))
      await new Promise((resolve) => setTimeout(resolve, 100))
    })
    expect(audio.micOpen).toBe(true)
    expect(log).not.toContain('scenario switched')
    expect(log).not.toContain('TURN greet')
    await act(async () => {
      release()
      await new Promise((resolve) => setTimeout(resolve, 50))
      await settle()
    })
    expect(log).toContain('TURN greet')
  })

  test.each(['orb tap', 'close'])('a %s while the switch lands cancels the rep greeting', async (control) => {
    const log: string[] = []
    let release: () => void = () => {}
    hold = new Promise<void>((resolve) => (release = resolve))
    serve(STATE, log)
    mount(log)
    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Talk to the store rep' }))
      await new Promise((resolve) => setTimeout(resolve, 100))
    })
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: control }))
      await settle()
    })
    await act(async () => {
      release()
      await new Promise((resolve) => setTimeout(resolve, 50))
      await settle()
    })
    expect(log).toContain('scenario switched')
    expect(log).not.toContain('TURN greet')
  })

  test('a blocked mic during the switch leaves no thinking orb behind', async () => {
    const log: string[] = []
    let release: () => void = () => {}
    hold = new Promise<void>((resolve) => (release = resolve))
    serve(STATE, log)
    const audio = new FakeAudio()
    audio.failWith = new AudioError('denied', 'blocked')
    mount(log, audio)
    await act(async () => {
      fireEvent.click(await screen.findByRole('button', { name: 'Talk to the store rep' }))
      await new Promise((resolve) => setTimeout(resolve, 100))
    })
    await act(async () => {
      release()
      await new Promise((resolve) => setTimeout(resolve, 50))
      await settle()
    })
    expect(log).not.toContain('TURN greet')
    expect(screen.getByTestId('activity')).toHaveTextContent('idle')
  })

  test('"Talk to the store rep" is busy until the switch lands: a double click switches once and still greets', async () => {
    const log: string[] = []
    let release: () => void = () => {}
    hold = new Promise<void>((resolve) => (release = resolve))
    serve(STATE, log)
    mount(log)
    const talk = await screen.findByRole('button', { name: 'Talk to the store rep' })
    await act(async () => {
      fireEvent.click(talk)
      fireEvent.click(talk)
      await new Promise((resolve) => setTimeout(resolve, 100))
    })
    expect(talk).toBeDisabled()
    await act(async () => {
      release()
      await new Promise((resolve) => setTimeout(resolve, 50))
      await settle()
    })
    expect(log.filter((l) => l === 'POST /api/demo/shop/scenario')).toHaveLength(1)
    expect(log).toContain('TURN greet')
    expect(talk).not.toBeDisabled()
  })

  test('"Back to the LEGION guide" switches back, busy while it does', async () => {
    const log: string[] = []
    let release: () => void = () => {}
    serve({ ...STATE, active: true }, log)
    mount(log)
    const back = await screen.findByRole('button', { name: 'Back to the LEGION guide' })
    // While the rep is on, the made-up shop is said on screen.
    expect(screen.getByText(/a made-up outdoor shop, is on: nothing is charged or shipped/)).toBeInTheDocument()
    hold = new Promise<void>((resolve) => (release = resolve))
    await act(async () => {
      fireEvent.click(back)
      await new Promise((resolve) => setTimeout(resolve, 100))
    })
    expect(back).toBeDisabled()
    await act(async () => {
      release()
      await new Promise((resolve) => setTimeout(resolve, 50))
      await settle()
    })
    expect(log.filter((l) => l === 'POST /api/demo/shop/scenario')).toHaveLength(1)
    expect(screen.queryByRole('button', { name: 'Back to the LEGION guide' })).not.toBeInTheDocument()
  })

  test('while the shop state is on its way, only the mark shows', async () => {
    vi.stubGlobal('fetch', () => new Promise<Response>(() => {}))
    mount([])
    await act(settle)
    expect(screen.getByRole('img', { name: 'Larkspur & Pine, a made-up shop' })).toBeInTheDocument()
    expect(screen.queryByText(/runs on a demo visit/)).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /store rep/i })).not.toBeInTheDocument()
  })

  test('a store-rep conversation that ends shows its after-call card in the section', async () => {
    const log: string[] = []
    serve({ ...STATE, active: true }, log)
    mount(log)
    await screen.findByRole('button', { name: 'Back to the LEGION guide' })
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'send' }))
      await settle()
    })
    expect(await screen.findByRole('heading', { name: 'After the call' })).toBeInTheDocument()
    expect(screen.getByTestId('call-card')).toHaveTextContent('No sale')
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })

  test('the after-call transcript shows the rep reply the page streamed, which the engine does not keep (#541)', async () => {
    const log: string[] = []
    serve({ ...STATE, active: true }, log)
    mount(log)
    await screen.findByRole('button', { name: 'Back to the LEGION guide' })
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'send' }))
      await settle()
    })
    await screen.findByTestId('call-card')
    fireEvent.mouseDown(screen.getByRole('tab', { name: 'Transcript' }))
    fireEvent.click(screen.getByRole('tab', { name: 'Transcript' }))
    expect(screen.getByText('Thanks, that will be all.')).toBeInTheDocument()
    expect(screen.getByText('Thanks for shopping.')).toBeInTheDocument()
  })

  test("the guide's replies after leaving the shop never show as the rep's (#541)", async () => {
    const log: string[] = []
    serve({ ...STATE, active: true }, log)
    mount(log, new FakeAudio(), [
      { text: 'The rep speaks.', end: false },
      { text: 'The guide speaks.', end: true },
    ])
    const back = await screen.findByRole('button', { name: 'Back to the LEGION guide' })
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'send' }))
      await settle()
    })
    await act(async () => {
      fireEvent.click(back)
      await new Promise((resolve) => setTimeout(resolve, 150))
      await settle()
    })
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'send more' }))
      await settle()
    })
    await screen.findByTestId('call-card')
    fireEvent.mouseDown(screen.getByRole('tab', { name: 'Transcript' }))
    fireEvent.click(screen.getByRole('tab', { name: 'Transcript' }))
    expect(screen.getByText('The rep speaks.')).toBeInTheDocument()
    expect(screen.queryByText('The guide speaks.')).not.toBeInTheDocument()
  })

  test("a later call with no lines never shows the earlier call's rep lines (#541)", async () => {
    const log: string[] = []
    serve({ ...STATE, active: true }, log)
    mount(log, new FakeAudio(), [
      { text: 'First call reply.', end: true },
      { text: HANG, end: false },
    ])
    await screen.findByRole('button', { name: 'Back to the LEGION guide' })
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'send' }))
      await settle()
    })
    await screen.findByTestId('call-card')
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'reset' }))
      await settle()
    })
    // A second call that is live but has said and heard nothing, then is closed.
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Talk to the store rep' }))
      await new Promise((resolve) => setTimeout(resolve, 150))
      await settle()
    })
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'reset' }))
      await settle()
    })
    expect(log.filter((l) => l === 'GET /api/demo/shop/call-card')).toHaveLength(2)
    fireEvent.mouseDown(screen.getByRole('tab', { name: 'Transcript' }))
    fireEvent.click(screen.getByRole('tab', { name: 'Transcript' }))
    expect(screen.queryByText('First call reply.')).not.toBeInTheDocument()
    expect(screen.getByText(/this page did not hear them/)).toBeInTheDocument()
  })

  test("the shop's mark is drawn; a caller with no visit gets the mark and a line, no controls", async () => {
    vi.stubGlobal('fetch', async () => new Response('{"detail":"no"}', { status: 403 }))
    mount([])
    await act(settle)
    expect(screen.getByRole('img', { name: 'Larkspur & Pine, a made-up shop' })).toHaveAttribute('data-mark', 'larkspur')
    expect(screen.queryByRole('button', { name: /store rep/i })).not.toBeInTheDocument()
    expect(screen.getByText(/runs on a demo visit/)).toBeInTheDocument()
  })
})
