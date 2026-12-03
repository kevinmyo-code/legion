import { useState } from 'react'

import { MAIL_RESULTS, useDisconnectMail, useMailStatus, useStartMailConsent } from '@/api/google'
import { relativeTime } from '@/components/freshness'
import { OkSentence, SettingsPage } from '@/components/settings/settings-page'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { ErrorSentence, Panel } from '@/components/workbench/page'

function message(error: unknown): string {
  return error instanceof Error ? error.message : 'Something failed.'
}

/** The word Google's round trip left in the address, read once on arrival. */
function resultWord(): string | null {
  return new URLSearchParams(window.location.search).get('mail')
}

/**
 * `/settings/google`: whether Alfred may read, draft and send YOUR Gmail (ADR 0099).
 *
 * One row, Mail. The three states are said in words, never by colour alone:
 * not connected, connected, and lapsed (Google ends a test-mode consent after a
 * week, or it was revoked; Alfred says the same on the phone and this page
 * connects again). Nothing here shows mail: the web app never receives any, only
 * whether the connection works.
 */
export function GoogleScreen() {
  const status = useMailStatus()
  const consent = useStartMailConsent()
  const disconnect = useDisconnectMail()
  const [problem, setProblem] = useState<string | null>(null)
  const arrived = resultWord()
  const result = arrived ? (MAIL_RESULTS[arrived] ?? null) : null

  async function connect() {
    setProblem(null)
    try {
      window.location.assign(await consent.mutateAsync())
    } catch (error) {
      setProblem(message(error))
    }
  }

  async function remove() {
    setProblem(null)
    try {
      await disconnect.mutateAsync()
    } catch (error) {
      setProblem(message(error))
    }
  }

  const data = status.data
  const busy = consent.isPending || disconnect.isPending

  return (
    <SettingsPage title="Google" subtitle="What Alfred may reach in your Google account.">
      {status.isPending && <Skeleton className="h-32 rounded-card" />}
      {status.isError && (
        <ErrorSentence>
          Could not reach the engine, so this is not the real state of your Google connection.
          Nothing was changed.
        </ErrorSentence>
      )}
      {result && (result.ok ? <OkSentence>{result.sentence}</OkSentence> : <ErrorSentence>{result.sentence}</ErrorSentence>)}
      {data?.off && (
        <Panel title="Mail">
          <p className="text-[0.9375rem]">
            Mail is switched off on this engine, so there is nothing to connect.
          </p>
        </Panel>
      )}
      {data && !data.off && (
        <Panel title="Mail">
          <div className="flex flex-col gap-3 text-[0.9375rem]">
            {data.status === 'not_connected' && (
              <p>
                Not connected. Alfred cannot read or draft your email until you connect Gmail. He
                drafts, and sends only when you say send after hearing the draft.
              </p>
            )}
            {data.status === 'connected' && (
              <p>
                Connected
                {data.connectedAt
                  ? ` ${relativeTime(new Date(data.connectedAt).getTime())}`
                  : ''}
                . Alfred can read your mail to answer you and save drafts. Nothing he reads is
                kept.
              </p>
            )}
            {data.status === 'lapsed' && (
              <p role="alert" className="font-medium">
                Access lapsed. Google ended the connection (a test-mode connection lasts a week,
                or it was revoked), so Alfred cannot read mail until you connect again.
              </p>
            )}
            <div className="flex flex-wrap gap-3">
              {data.status !== 'connected' && (
                <Button disabled={busy} onClick={connect}>
                  {data.status === 'lapsed' ? 'Connect again' : 'Connect Gmail'}
                </Button>
              )}
              {data.status !== 'not_connected' && (
                <Button variant="outline" disabled={busy} onClick={remove}>
                  Disconnect Gmail
                </Button>
              )}
            </div>
            {problem && <ErrorSentence>{problem}</ErrorSentence>}
          </div>
        </Panel>
      )}
    </SettingsPage>
  )
}
