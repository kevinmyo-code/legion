import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Download } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'

import { useAssistant } from '@/assistant/assistant-context'
import { Button } from '@/components/ui/button'
import {
  type CallDebug,
  CALL_DEBUG_KEY,
  downloadCallLog,
  fetchCallDebug,
  ms,
} from '@/lib/call-debug'

import { InFlight, TurnView } from './turn-view'

/**
 * The live debug and audit panel beside the store-rep call (ticket 522): what the engine measured
 * and decided on this visit's call. Every figure is the engine's, parsed from the visit's own
 * conversation record; nothing is estimated here and nothing is hidden to look tidy. No cost is
 * shown (Kevin's 2026-11-19 ruling for recruiters stands until he rules again), and what this path
 * does not measure is said in words.
 *
 * Only this visit's own call is shown. The record keeps tool names, outcomes and times, never a
 * tool's arguments or reply or the assistant's words (#475), so that is all this shows; each tool
 * row is labelled with where its data comes from.
 *
 * It asks for nothing until a call has started on this page (or the visitor asks for the last
 * one), polls every two seconds while a call is open, and stops when it ends. On a phone-width
 * screen it starts collapsed.
 */
const POLL_MS = 2000

function wide(): boolean {
  return typeof window !== 'undefined' && typeof window.matchMedia === 'function'
    ? window.matchMedia('(min-width: 900px)').matches
    : true
}

export function CallDebugPanel() {
  const { state } = useAssistant()
  const queryClient = useQueryClient()
  const [open, setOpen] = useState(wide)
  const [armed, setArmed] = useState(false)
  const last = useRef<CallDebug | null>(null)

  const inCall = state.phase === 'connecting' || state.phase === 'live'
  useEffect(() => {
    if (state.phase !== 'idle') setArmed(true)
  }, [state.phase])
  // The call just ended: one more read, so the end reason and the last turn are on the page.
  useEffect(() => {
    if (armed && !inCall) void queryClient.invalidateQueries({ queryKey: CALL_DEBUG_KEY })
  }, [armed, inCall, queryClient])

  const feed = useQuery({
    queryKey: CALL_DEBUG_KEY,
    enabled: armed && open,
    refetchInterval: inCall ? POLL_MS : false,
    queryFn: async () => {
      const got = await fetchCallDebug(last.current?.cursor)
      if (got.ok && got.data.state === 'unchanged' && last.current) return { ok: true as const, data: last.current }
      if (got.ok && got.data.state === 'ok') last.current = got.data
      return got
    },
  })

  const log = last.current
  const failed = feed.data && !feed.data.ok ? feed.data.detail : null

  return (
    <details
      className="rc-debug"
      open={open}
      onToggle={(event) => setOpen((event.currentTarget as HTMLDetailsElement).open)}
      data-testid="call-debug"
    >
      <summary>
        <span className="rc-debug-title">Call debug and audit</span>
        <span className="rc-debug-state">{summaryWords(log, armed, inCall)}</span>
      </summary>
      <div className="rc-debug-body">
        <p className="rc-store-hint">
          What the engine measured and decided on this call, from this visit&apos;s own log. It keeps tool names,
          outcomes and times, never a tool&apos;s arguments or reply, and never the assistant&apos;s words. Each tool row says
          where its data comes from: the shop and household are invented, Kevin&apos;s profile is his published page, public
          sources are real.
        </p>
        {failed && (
          <p role="status" className="rc-debug-warn">
            {failed}
            {log ? ' Showing the last log it had.' : ''}
          </p>
        )}
        {!armed && !log && (
          <>
            <p className="rc-store-hint">No call has started on this page. Talk to the rep and every step shows here.</p>
            <Button variant="outline" onClick={() => setArmed(true)}>
              Show the last call on this visit
            </Button>
          </>
        )}
        {armed && !log && !failed && (
          <p className="rc-store-hint">
            {feed.isPending ? 'Reading the call log from the engine.' : 'No call has been recorded on this visit yet.'}
          </p>
        )}
        {log && <LogView log={log} />}
      </div>
    </details>
  )
}

function summaryWords(log: CallDebug | null, armed: boolean, inCall: boolean): string {
  if (inCall) return 'live'
  if (!log) return armed ? 'waiting for a call' : 'no call yet'
  if (!log.open) return `ended${log.end_reason ? `: ${log.end_reason}` : ''}`
  return 'call open'
}

function LogView({ log }: { log: CallDebug }) {
  const turns = log.turns ?? []
  const totals = log.totals
  const ended = log.open === false
  return (
    <div className="rc-debug-log">
      <dl className="rc-debug-tiles">
        <Tile label="Turns" value={String(totals?.turns ?? 0)} />
        <Tile label="First sound, median (engine side)" value={ms(totals?.median_first_sound_ms)} />
        <Tile
          label="Tool calls"
          value={`${totals?.tool_calls ?? 0}${totals?.refusals ? `, ${totals.refusals} refused` : ''}`}
        />
        <Tile label="Guards fired" value={String(totals?.guards_fired ?? 0)} />
        <Tile label="Model" value={log.model ?? 'not recorded'} />
      </dl>
      <p className="rc-store-hint">
        Route: {log.route}.
      </p>
      <ul className="rc-debug-notes">
        {(log.not_measured ?? []).map((note) => (
          <li key={note}>{note}</li>
        ))}
      </ul>
      {log.in_flight && <InFlight flight={log.in_flight} />}
      {turns.length === 0 && !log.in_flight && (
        <p className="rc-store-hint">The call is open and no turn has finished yet.</p>
      )}
      <ol className="rc-debug-turns" reversed>
        {[...turns].reverse().map((turn, index) => (
          <TurnView key={turn.n} turn={turn} open={index === 0 && !log.in_flight} />
        ))}
      </ol>
      {(log.events ?? []).length > 0 && (
        <div>
          <h4 className="rc-debug-h">Call events</h4>
          <ul className="rc-debug-events">
            {(log.events ?? []).map((event, index) => (
              <li key={`${event.at}-${index}`}>
                <span className="rc-debug-at">{event.at}</span> {eventWords(event.kind)}: {event.detail}
              </li>
            ))}
          </ul>
        </div>
      )}
      <p className="rc-store-hint" data-testid="end-reason">
        {ended
          ? `End of call: ${log.end_reason ?? 'no reason was recorded'}.`
          : 'End of call: not yet. The reason shows here when the call closes.'}
      </p>
      <Button variant="outline" onClick={() => downloadCallLog(log)}>
        <Download />
        Download call log (JSON)
      </Button>
    </div>
  )
}

function Tile({ label, value }: { label: string; value: string }) {
  return (
    <div className="rc-debug-tile">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  )
}

function eventWords(kind: string): string {
  const words: Record<string, string> = {
    interrupted: 'Reply cut',
    session_end: 'Call ended',
    mic_open: 'Mic opened',
    mic_closed: 'Mic closed',
    cold_start: 'Cold start (browser)',
  }
  return words[kind] ?? kind
}
