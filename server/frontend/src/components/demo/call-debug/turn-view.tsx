import { argsText, type DebugTool, type DebugTurn, estimate, ms, waterfall } from '@/lib/call-debug'

/**
 * One turn of the call, as the engine recorded it: what was heard, the latency per stage, the
 * model's rounds and tokens, each tool call with its arguments, result, time and outcome
 * (a refusal is a row like any other), the guards that fired by name, and the fillers.
 *
 * A guard is shown by its rule and count, never the sentence it blocked: showing that would
 * publish the claim the guard stopped.
 */
export function TurnView({ turn, open }: { turn: DebugTurn; open: boolean }) {
  return (
    <li className="rc-debug-turn">
      <details open={open}>
        <summary>
          <span className="rc-debug-n">{turn.kind === 'greeting' ? 'Greeting' : `Turn ${turn.n}`}</span>
          <span>{turn.status_words}</span>
          <span className="rc-debug-meta">
            {turn.stages.first_sound_ms !== null ? `first sound ${turn.stages.first_sound_ms} ms` : 'no sound measured'}
            {' · '}
            {estimate(turn.est_cost_usd)}
          </span>
        </summary>
        {turn.heard && (
          <p className="rc-debug-line">
            <b>Heard{turn.heard_typed ? ' (typed)' : ''}:</b> {turn.heard}
          </p>
        )}
        {turn.said && (
          <p className="rc-debug-line">
            <b>Said:</b> {turn.said}
          </p>
        )}
        <Latency turn={turn} />
        <Model turn={turn} />
        <Tools tools={turn.tools} />
        <Guards turn={turn} />
        <Fillers turn={turn} />
        {turn.interrupted && <p className="rc-debug-line">This reply was cut before it finished.</p>}
      </details>
    </li>
  )
}

function Latency({ turn }: { turn: DebugTurn }) {
  const bars = waterfall(turn)
  return (
    <table className="rc-debug-table">
      <caption>Latency per stage. Engine figures start when the words reach the engine; browser figures start when it posts the turn.</caption>
      <thead>
        <tr>
          <th scope="col">Stage</th>
          <th scope="col" className="rc-debug-num">
            Time
          </th>
          <th scope="col">Where</th>
          <th scope="col" aria-hidden="true" />
        </tr>
      </thead>
      <tbody>
        {bars.map((bar) => (
          <tr key={bar.label}>
            <th scope="row">{bar.label}</th>
            <td className="rc-debug-num">{ms(bar.value)}</td>
            <td>{bar.note}</td>
            <td aria-hidden="true" className="rc-debug-bar-cell">
              <span className="rc-debug-bar" style={{ marginLeft: `${bar.from * 100}%`, width: `${bar.width * 100}%` }} />
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

function Model({ turn }: { turn: DebugTurn }) {
  const t = turn.tokens
  return (
    <div>
      <h4 className="rc-debug-h">Model</h4>
      <p className="rc-debug-line">
        {turn.model ?? 'model not recorded'} · prompt {t.prompt ?? 'n/a'} tokens, of which cached {t.cached ?? 'n/a'} ·
        output {t.output ?? 'n/a'} · cost {estimate(turn.est_cost_usd)}
      </p>
      {turn.rounds.length > 0 && (
        <table className="rc-debug-table">
          <thead>
            <tr>
              <th scope="col">Round</th>
              <th scope="col" className="rc-debug-num">
                First token
              </th>
              <th scope="col" className="rc-debug-num">
                Total
              </th>
              <th scope="col" className="rc-debug-num">
                Prompt
              </th>
              <th scope="col" className="rc-debug-num">
                Cached
              </th>
              <th scope="col" className="rc-debug-num">
                Output
              </th>
            </tr>
          </thead>
          <tbody>
            {turn.rounds.map((round, index) => (
              <tr key={index}>
                <th scope="row">{index + 1}</th>
                <td className="rc-debug-num">{ms(round.first_token_ms)}</td>
                <td className="rc-debug-num">{ms(round.total_ms)}</td>
                <td className="rc-debug-num">{round.prompt_tokens ?? 'n/a'}</td>
                <td className="rc-debug-num">{round.cached_tokens ?? 'n/a'}</td>
                <td className="rc-debug-num">{round.output_tokens ?? 'n/a'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  )
}

export function ToolRow({ tool }: { tool: DebugTool }) {
  const outcome =
    tool.ok === null ? 'running' : tool.refused ? 'refused' : tool.ok ? 'ok' : `failed${tool.outcome ? ` (${tool.outcome})` : ''}`
  return (
    <li className="rc-debug-tool" data-outcome={tool.refused ? 'refused' : (tool.outcome ?? 'running')}>
      <div className="rc-debug-tool-head">
        <code>{tool.name}</code>
        <span className="rc-debug-outcome">{outcome}</span>
        <span className="rc-debug-meta">{tool.ms === null ? 'not finished' : `${tool.ms} ms`}</span>
      </div>
      <p className="rc-debug-line">
        <b>Args:</b> <code>{argsText(tool.args)}</code>
      </p>
      {tool.result !== null && (
        <p className="rc-debug-line">
          <b>Result:</b> {tool.result}
        </p>
      )}
    </li>
  )
}

function Tools({ tools }: { tools: DebugTool[] }) {
  return (
    <div>
      <h4 className="rc-debug-h">Tool calls ({tools.length})</h4>
      {tools.length === 0 ? (
        <p className="rc-debug-line">No tool was called on this turn.</p>
      ) : (
        <ul className="rc-debug-tools">
          {tools.map((tool) => (
            <ToolRow key={tool.id} tool={tool} />
          ))}
        </ul>
      )}
    </div>
  )
}

function Guards({ turn }: { turn: DebugTurn }) {
  return (
    <div>
      <h4 className="rc-debug-h">Guards that fired</h4>
      {turn.guards.length === 0 ? (
        <p className="rc-debug-line">None on this turn.</p>
      ) : (
        <ul className="rc-debug-guards">
          {turn.guards.map((guard) => (
            <li key={guard.name}>
              <code>{guard.name.replaceAll('_', ' ')}</code> x{guard.count}
            </li>
          ))}
        </ul>
      )}
      <p className="rc-debug-line rc-store-hint">A guard is named, never quoted: its blocked sentence is not shown.</p>
    </div>
  )
}

function Fillers({ turn }: { turn: DebugTurn }) {
  return (
    <div>
      <h4 className="rc-debug-h">Fillers</h4>
      {turn.fillers.length === 0 ? (
        <p className="rc-debug-line">No filler played on this turn.</p>
      ) : (
        <ul className="rc-debug-guards">
          {turn.fillers.map((filler) => (
            <li key={filler.kind}>
              {filler.kind}
              {filler.at_ms !== null ? `, ${filler.at_ms} ms into the turn` : ''}
              {filler.line ? `: "${filler.line}"` : ''}
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

/** A turn the engine has heard and not answered yet: its transcript and the tools run so far. */
export function InFlight({
  flight,
}: {
  flight: { heard?: string | null; heard_typed: boolean; tools: DebugTool[] }
}) {
  return (
    <div className="rc-debug-flight" role="status">
      <h4 className="rc-debug-h">Turn in progress</h4>
      {flight.heard && (
        <p className="rc-debug-line">
          <b>Heard{flight.heard_typed ? ' (typed)' : ''}:</b> {flight.heard}
        </p>
      )}
      {flight.tools.length > 0 ? (
        <ul className="rc-debug-tools">
          {flight.tools.map((tool) => (
            <ToolRow key={tool.id} tool={tool} />
          ))}
        </ul>
      ) : (
        <p className="rc-debug-line">No tool called yet. The timings land when the turn ends.</p>
      )}
    </div>
  )
}
