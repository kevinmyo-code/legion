import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'

import type { CallDebug } from '@/lib/call-debug'

import { CallDebugPanel } from './call-debug-panel'

/**
 * The live debug and audit panel (ticket 522): what the engine measured on this visit's call.
 * Invented shop, invented call. The assistant's phase is faked; the feed is a stubbed fetch.
 */

let phase: 'idle' | 'connecting' | 'live' | 'ended' = 'idle'
vi.mock('@/assistant/assistant-context', () => ({
  useAssistant: () => ({ state: { phase } }),
}))

const TURN = {
  n: 1,
  kind: 'turn',
  status: 'done',
  status_words: 'answered',
  at: '12-01 09:00:03.000',
  spoken: true,
  heard: 'Do you have a daypack?',
  heard_typed: false,
  said: 'We have the 40 litre pack.',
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
  browser: { reply_ms: 1300, first_audio_ms: null },
  model: 'gemini-x',
  rounds: [{ model: 'gemini-x', first_token_ms: 520, total_ms: 800, prompt_tokens: 450, cached_tokens: 300, output_tokens: 30 }],
  tokens: { prompt: 900, cached: 600, output: 60 },
  tools: [
    { id: 'c1', name: 'shop_find', args: { sku: 'LP-PK40' }, at: 't', ok: true, outcome: 'ok', ms: 400, result: 'The daypack is $89.00.', refused: false, source: 'shop', source_words: 'the made-up shop (invented data)' },
    { id: 'c2', name: 'read_records', args: { table: 'vehicles' }, at: 't', ok: false, outcome: 'refused', ms: 10, result: 'Not available here.', refused: true, source: 'household', source_words: 'this visit\'s throwaway household (invented data)' },
  ],
  guards: [{ name: 'money_dropped', count: 1 }],
  fillers: [{ kind: 'acknowledgement', at_ms: 120, line: null }],
  interrupted: false,
  addressed: null,
}

function log(over: Partial<CallDebug> = {}): CallDebug {
  return {
    state: 'ok',
    cursor: 'c-1:9',
    conversation_id: 'abcdef12-0000',
    started_at: '2026-12-01T09:00:00Z',
    updated_at: '2026-12-01T09:00:05Z',
    open: true,
    route: 'cascade: speech-to-text, then the text model with tools, then text-to-speech',
    model: 'gemini-x',
    end_reason: null,
    not_measured: ['Speech-to-text runs once on the whole utterance, so there are no streamed partials.'],
    totals: { turns: 1, tool_calls: 2, refusals: 1, guards_fired: 1, median_first_sound_ms: 350 },
    turns: [TURN],
    events: [{ at: '12-01 09:00:04.000', kind: 'interrupted', detail: 'source: tap' }],
    in_flight: null,
    ...over,
  } as unknown as CallDebug
}

const calls: string[] = []
function serve(answers: Array<CallDebug | 500>) {
  vi.stubGlobal('fetch', async (input: Request) => {
    const url = new URL(input.url)
    calls.push(`${url.pathname}${url.search}`)
    const next = answers.length > 1 ? answers.shift()! : answers[0]
    if (next === 500) return new Response('{}', { status: 500, headers: { 'Content-Type': 'application/json' } })
    return new Response(JSON.stringify(next), { status: 200, headers: { 'Content-Type': 'application/json' } })
  })
}

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const view = render(
    <QueryClientProvider client={client}>
      <CallDebugPanel />
    </QueryClientProvider>,
  )
  return { ...view, client }
}

function matchMedia(wide: boolean) {
  vi.stubGlobal('matchMedia', () => ({ matches: wide, addEventListener() {}, removeEventListener() {} }))
}

beforeEach(() => {
  phase = 'idle'
  calls.length = 0
  matchMedia(true)
})
afterEach(() => {
  vi.unstubAllGlobals()
})

describe('CallDebugPanel', () => {
  test('before a call it says so in words and asks the engine for nothing', async () => {
    serve([log()])
    mount()
    expect(await screen.findByText(/No call has started on this page/)).toBeInTheDocument()
    expect(screen.getByText('no call yet')).toBeInTheDocument()
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 30))
    })
    expect(calls).toEqual([])
  })

  test('a call shows latency per stage, model rounds, tool calls with a refusal, guards and fillers', async () => {
    phase = 'live'
    serve([log()])
    mount()
    expect(await screen.findByText('Tool calls (2)')).toBeInTheDocument()
    expect(calls[0]).toBe('/api/demo/call-debug')
    // Latency per stage, engine and browser, with the unmeasured one said in words.
    expect(screen.getByText('410 ms')).toBeInTheDocument()
    expect(screen.getByText('Model first token (first round)').closest('tr')).toHaveTextContent('520 ms')
    expect(screen.getByText('Browser: post to first audio played').closest('tr')).toHaveTextContent('not measured')
    // Tokens, and no cost figure at all (Kevin's 2026-11-19 ruling for recruiters).
    expect(screen.queryByText(/estimate/)).toBeNull()
    expect(screen.queryByText(/\$0\.00/)).toBeNull()
    expect(screen.getAllByText(/Source: the made-up shop/).length).toBe(1)
    expect(screen.getByText(/prompt 900 tokens, of which cached 600/)).toBeInTheDocument()
    // Tools: args, result, time and outcome; the refusal is a row like any other.
    const refused = screen.getByText('read_records').closest('li') as HTMLElement
    expect(within(refused).getByText('refused')).toBeInTheDocument()
    expect(within(refused).getByText('10 ms')).toBeInTheDocument()
    expect(within(refused).getByText('{"table":"vehicles"}')).toBeInTheDocument()
    expect(screen.getByText('The daypack is $89.00.')).toBeInTheDocument()
    // Guards by name and count; fillers with when they played.
    expect(screen.getByText('money dropped')).toBeInTheDocument()
    expect(screen.getByText(/acknowledgement, 120 ms into the turn/)).toBeInTheDocument()
    // What this path does not measure is on the page, not behind a click.
    expect(screen.getByText(/no streamed partials/)).toBeInTheDocument()
    expect(screen.getByText('End of call: not yet. The reason shows here when the call closes.')).toBeInTheDocument()
  })

  test('the end reason and a downloadable JSON log appear when the call is over', async () => {
    phase = 'ended'
    serve([log({ open: false, end_reason: 'visitor closed the call' })])
    const created: Blob[] = []
    Object.assign(URL, {
      createObjectURL: (blob: Blob) => {
        created.push(blob)
        return 'blob:x'
      },
      revokeObjectURL: () => {},
    })
    mount()
    expect(await screen.findByText('End of call: visitor closed the call.')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /Download call log/ }))
    expect(created).toHaveLength(1)
    const saved = JSON.parse(await created[0].text())
    expect(saved.kind).toBe('legion_demo_call_log')
    expect(saved.end_reason).toBe('visitor closed the call')
    expect(saved.turns[0].tools[1].outcome).toBe('refused')
    expect(saved.cursor).toBeUndefined()
  })

  test('an unchanged answer keeps what is on the page, and a failed feed says so without hiding the log', async () => {
    phase = 'live'
    serve([log(), { state: 'unchanged', cursor: 'c-1:9' } as CallDebug, 500])
    const { client } = mount()
    expect(await screen.findByText('Tool calls (2)')).toBeInTheDocument()
    await act(async () => {
      await client.invalidateQueries({ queryKey: ['demo', 'call-debug'] })
    })
    expect(calls[1]).toBe('/api/demo/call-debug?since=c-1%3A9')
    expect(screen.getByText('Tool calls (2)')).toBeInTheDocument()
    await act(async () => {
      await client.invalidateQueries({ queryKey: ['demo', 'call-debug'] })
    })
    expect(await screen.findByText(/The debug feed did not answer/)).toBeInTheDocument()
    expect(screen.getByText(/Showing the last log it had/)).toBeInTheDocument()
    expect(screen.getByText('Tool calls (2)')).toBeInTheDocument()
  })

  test('a turn still running shows what was heard and the tools so far', async () => {
    phase = 'live'
    serve([
      log({
        turns: [],
        totals: { turns: 0, tool_calls: 1, refusals: 0, guards_fired: 0, median_first_sound_ms: null },
        in_flight: {
          heard: 'And a stove?',
          heard_typed: true,
          tools: [{ id: 'c3', name: 'about_kevin', args: {}, at: 't', ok: null, outcome: null, ms: null, result: null, refused: false, source: 'profile', source_words: "Kevin's published profile (his own page content, not invented)" }],
          guards: [],
        },
      } as unknown as Partial<CallDebug>),
    ])
    mount()
    expect(await screen.findByText('Turn in progress')).toBeInTheDocument()
    expect(screen.getByText('running')).toBeInTheDocument()
    expect(screen.getByText(/Heard \(typed\):/)).toBeInTheDocument()
    expect(screen.getByText(/Source: Kevin's published profile \(his own page content, not invented\)/)).toBeInTheDocument()
  })

  test('on a phone-width screen it starts collapsed and asks for nothing until opened', async () => {
    matchMedia(false)
    phase = 'live'
    serve([log()])
    mount()
    const panel = screen.getByTestId('call-debug') as HTMLDetailsElement
    expect(panel.open).toBe(false)
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 30))
    })
    expect(calls).toEqual([])
    panel.open = true
    fireEvent(panel, new Event('toggle'))
    await waitFor(() => expect(calls).toHaveLength(1))
    expect(await screen.findByText('Tool calls (2)')).toBeInTheDocument()
  })
})
