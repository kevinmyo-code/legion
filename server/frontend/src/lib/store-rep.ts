import { api } from '@/api/client'
import type { components } from '@/api/schema'
import type { Line } from '@/assistant/live-client'

/**
 * The store-rep demo's routes (`server/demo/shop/views.py`) for the /try page's own panel. The
 * engine decides everything (scenario, prices, stock, outcome); the page only shows it and sends
 * the visitor's own taps and form.
 */

export type ShopState = components['schemas']['ShopState']
export type ShopOrder = components['schemas']['ShopOrder']
export type CallCard = components['schemas']['CallCard']
export type CallTurn = components['schemas']['CallTurn']

export const SHOP_STATE_KEY = ['demo', 'shop', 'state'] as const

/** $1,234.00: the engine's cents, always with two places, as code speaks them. */
export function money(cents: number): string {
  const whole = Math.floor(Math.abs(cents) / 100).toLocaleString('en-US')
  const part = String(Math.abs(cents) % 100).padStart(2, '0')
  return `${cents < 0 ? '-' : ''}$${whole}.${part}`
}

export async function fetchShopState(): Promise<ShopState | null> {
  const { data } = await api.GET('/api/demo/shop/state')
  return data ?? null
}

export async function setScenario(active: boolean): Promise<ShopState | null> {
  const { data } = await api.POST('/api/demo/shop/scenario', { body: { active } })
  return data ?? null
}

export async function fetchCallCard(): Promise<CallCard | null> {
  const { data } = await api.GET('/api/demo/shop/call-card')
  return data ?? null
}

export interface CallbackForm {
  name: string
  contact: string
  note: string
  /** The honeypot: a person never sees or fills it. */
  website: string
}

export type CallbackResult = { ok: true; status: string; detail: string } | { ok: false; detail: string }

export async function sendCallback(form: CallbackForm): Promise<CallbackResult> {
  try {
    const { data, error } = await api.POST('/api/demo/shop/callback', { body: form })
    if (data) return { ok: true, status: data.status, detail: data.detail }
    const detail = (error as { detail?: unknown } | undefined)?.detail
    return { ok: false, detail: typeof detail === 'string' ? detail : 'Nothing was sent. Try again later.' }
  } catch {
    return { ok: false, detail: 'Nothing was sent: the engine could not be reached.' }
  }
}

export interface LatencyRow {
  label: string
  via: 'spoken' | 'typed'
  ms: number | null
}

/**
 * Each turn's engine-side time to first audio, for the card's table. A typed turn speaks nothing,
 * so its row says so rather than showing a number that was never measured.
 */
export function latencyRows(turns: readonly CallTurn[]): LatencyRow[] {
  let n = 0
  return turns.map((turn) => {
    const label = turn.kind === 'greeting' ? 'Greeting' : `Turn ${++n}`
    return { label, via: turn.spoken ? 'spoken' : 'typed', ms: turn.spoken ? turn.first_audio_ms : null }
  })
}

/**
 * The card's one-line latency summary. One measured turn is shown as that turn, never as a median;
 * with more it is the median and says over how many (#528). Nothing spoken, nothing to show.
 */
export function firstAudioLabel(card: Pick<CallCard, 'median_first_audio_ms' | 'first_audio_samples'>) {
  if (card.median_first_audio_ms === null || card.first_audio_samples < 1) return null
  const n = card.first_audio_samples
  return {
    label: n === 1 ? 'First audio' : 'First audio, median',
    ms: card.median_first_audio_ms,
    over: `${n} spoken ${n === 1 ? 'turn' : 'turns'}`,
  }
}

export const OUTCOME_TONE: Record<CallCard['outcome'], string> = {
  order_placed: 'bg-primary-container text-primary-container-foreground',
  needs_human: 'bg-destructive-container text-destructive-container-foreground',
  quoted_not_placed: 'bg-accent text-accent-foreground',
  browsing: 'bg-muted text-muted-foreground',
}

export interface TranscriptRow {
  who: 'visitor' | 'assistant'
  text: string
  typed: boolean
  /** The rep was cut off (barge-in, a tap, a typed turn) before it finished. */
  cut: boolean
}

export interface TranscriptView {
  rows: TranscriptRow[]
  /** A sentence under the list when it is not the whole call, in words. */
  note: string | null
}

function engineRows(card: Pick<CallCard, 'transcript'>): TranscriptRow[] {
  return card.transcript.map((l) => ({ who: l.who, text: l.text, typed: l.typed, cut: false }))
}

/**
 * The card's transcript (#541). The engine stores no assistant text (#475), so its transcript holds
 * the visitor's lines only. The page heard the rep's replies live: with its own lines for the call
 * (held in page memory, gone when the page closes) the transcript is built from them. With none
 * (page reloaded) the engine's lines show and the missing replies are said, not hidden.
 */
export function transcriptView(card: Pick<CallCard, 'transcript'>, live?: readonly Line[]): TranscriptView {
  if (live === undefined) return { rows: engineRows(card), note: null }
  const rows: TranscriptRow[] = []
  for (const line of live) {
    if (line.kind === 'me' && line.text.trim()) {
      rows.push({ who: 'visitor', text: line.text, typed: line.via === 'typed', cut: false })
    } else if (line.kind === 'ai' && line.text.trim()) {
      rows.push({ who: 'assistant', text: line.text, typed: false, cut: line.cut })
    }
  }
  if (rows.length === 0) {
    return {
      rows: engineRows(card),
      note: "The rep's replies are not kept by the engine, and this page did not hear them: they show only on the page that took the call, while it stays open.",
    }
  }
  const replied = rows.some((r) => r.who === 'assistant')
  return { rows, note: replied ? null : 'The rep gave no replies on this call.' }
}
