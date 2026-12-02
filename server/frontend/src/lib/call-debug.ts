import { api } from '@/api/client'
import type { components } from '@/api/schema'

/**
 * The live debug and audit panel's feed (`server/demo/call_debug.py`, ticket 522). A recruiter's
 * visit only: the engine reads the visit's own conversation record and parses it; this file asks
 * for it and shapes the download. Nothing is worked out here that the engine measured.
 *
 * The engine's record keeps tool NAMES with their outcome and time, never a tool's arguments or
 * reply, and never the assistant's words (#475). So that is all the panel and the download hold;
 * nothing is rebuilt from anywhere else. Each tool row says where its data comes from (invented
 * shop and household, Kevin's published profile, or public data).
 */

export type CallDebug = components['schemas']['CallDebug']
export type DebugTurn = components['schemas']['DebugTurn']
export type DebugTool = components['schemas']['DebugTool']
export type DebugTotals = components['schemas']['DebugTotals']

export const CALL_DEBUG_KEY = ['demo', 'call-debug'] as const

/** Why the feed has nothing to show, in words (never a blank panel). */
export type FeedResult = { ok: true; data: CallDebug } | { ok: false; detail: string }

/**
 * One poll. `since` is the cursor of the log the page already holds: an unchanged record answers
 * `unchanged` and the engine reads one record head and writes nothing (the request's own session
 * and membership lookups come on top). The caller keeps the log it has.
 */
export async function fetchCallDebug(since?: string): Promise<FeedResult> {
  try {
    const { data, response } = await api.GET('/api/demo/call-debug', {
      params: { query: since ? { since } : {} },
    })
    if (data) return { ok: true, data }
    return {
      ok: false,
      detail:
        response.status === 403
          ? 'The debug feed is for a demo visit only.'
          : 'The debug feed did not answer. The call itself is not affected.',
    }
  } catch {
    return { ok: false, detail: 'The debug feed could not be reached. The call itself is not affected.' }
  }
}

/** "412 ms", or the words for a figure that was not measured on this turn. */
export function ms(value: number | null | undefined): string {
  return value === null || value === undefined ? 'not measured' : `${value} ms`
}

export interface Bar {
  label: string
  from: number
  width: number
  value: number | null
  note: string
}

/**
 * The turn's stages as a waterfall. Engine-side stages are not strictly sequential (the model's
 * first token and the speech overlap), so each bar is drawn from its own start where one is
 * known and the bars say what they measure; a stage the turn did not reach has no bar and says so.
 */
export function waterfall(turn: DebugTurn): Bar[] {
  const s = turn.stages
  const total = Math.max(s.turn_ms ?? 0, s.first_sound_ms ?? 0, s.model_total_ms ?? 0, 1)
  const stt = s.stt_ms
  const rows: [string, number | null, number, string][] = [
    ['Speech to text (end of audio to final transcript)', stt, 0, 'engine'],
    ['Model first token (first round)', s.model_first_token_ms, stt ?? 0, 'engine'],
    ['Model, all rounds', s.model_total_ms, stt ?? 0, 'engine'],
    ['First sentence ready', s.first_sentence_ms, 0, 'engine'],
    ['Text to speech, first audio of the answer', s.tts_first_audio_ms, 0, 'engine'],
    ['First sound out (any sound, engine side)', s.first_sound_ms, 0, 'engine'],
    ['Whole turn', s.turn_ms, 0, 'engine'],
    ['Browser: post to first sentence', turn.browser.reply_ms, 0, 'browser'],
    ['Browser: post to first audio played', turn.browser.first_audio_ms, 0, 'browser'],
  ]
  return rows.map(([label, value, from, note]) => ({
    label,
    value,
    note,
    from: value === null ? 0 : Math.min(from / total, 1),
    width: value === null ? 0 : Math.max(Math.min(value / total, 1), 0.01),
  }))
}

/**
 * What the visitor downloads: the engine's own log for the visit, as it came, with when it was
 * saved and what it is. Demo data only, so nothing here needs redacting.
 */
export function callLogJson(log: CallDebug): string {
  const { cursor: _cursor, ...rest } = log
  void _cursor
  return JSON.stringify(
    {
      kind: 'legion_demo_call_log',
      saved_at: new Date().toISOString(),
      about:
        'The engine\'s own record of one demo call: timings it measured, tool calls it ran, guards that fired. ' +
        "Tool names, outcomes and times only: the engine never stores a tool's arguments or reply, or the assistant's words. " +
        "Each tool says where its data comes from: the made-up shop and the throwaway household are invented; Kevin's profile is his published page; " +
        'public sources are real. No cost figure is included.',
      ...rest,
    },
    null,
    2,
  )
}

/** Hands the JSON to the browser as a file. */
export function downloadCallLog(log: CallDebug): void {
  const blob = new Blob([callLogJson(log)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `legion-demo-call-${(log.conversation_id ?? 'log').slice(0, 8)}.json`
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}
