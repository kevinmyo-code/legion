import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'

import { api } from '@/api/client'
import { runWriteData } from '@/api/refusal'

/**
 * The member's Google mail connection (ADR 0099), through the generated client.
 *
 * `GET status` answers 404 while the engine has mail switched off: that is an
 * answer ("mail is off on this engine"), not a failure to reach it. Connecting
 * hands the browser to Google's consent page and Google sends it back to the
 * engine, which ends at `/settings/google?mail=<result>`; the page reads that
 * word once (`MAIL_RESULTS`). Nothing about the mail itself ever reaches the web
 * app: only whether the connection works.
 */

export const GOOGLE_MAIL_KEY = ['agents', 'google', 'mail'] as const

export type MailStatus =
  | { off: true }
  | { off: false; status: 'not_connected' | 'connected' | 'lapsed'; connectedAt: string | null }

export function useMailStatus() {
  return useQuery({
    queryKey: GOOGLE_MAIL_KEY,
    queryFn: async (): Promise<MailStatus> => {
      const { data, response } = await api.GET('/api/agents/google/mail/status')
      if (response.status === 404) return { off: true }
      if (!response.ok || !data) {
        throw new Error(`GET /api/agents/google/mail/status answered ${response.status}`)
      }
      return { off: false, status: data.status, connectedAt: data.connected_at }
    },
    retry: false,
  })
}

/** Asks the engine for Google's consent address; the caller sends the browser there. */
export function useStartMailConsent() {
  return useMutation({
    mutationFn: async () => {
      const data = await runWriteData('started', () => api.POST('/api/agents/google/mail/connect'))
      if (!data) throw new Error('The engine sent no Google address.')
      return data.url
    },
  })
}

export function useDisconnectMail() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async () => {
      const data = await runWriteData('removed', () =>
        api.POST('/api/agents/google/mail/disconnect'),
      )
      if (!data) throw new Error('The engine sent no answer.')
      return data
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: GOOGLE_MAIL_KEY }),
  })
}

/** What `?mail=` says, in words: the engine's redirect after Google's consent page. */
export const MAIL_RESULTS: Record<string, { ok: boolean; sentence: string }> = {
  connected: { ok: true, sentence: 'Gmail is connected.' },
  denied: {
    ok: false,
    sentence: 'Nothing was connected: Google was told no. Try again and allow both permissions.',
  },
  expired: {
    ok: false,
    sentence: 'Nothing was connected: that sign-in took too long or came from another page. Try again.',
  },
  failed: {
    ok: false,
    sentence: 'Nothing was connected: Google did not hand the engine a usable sign-in. Try again.',
  },
  scopes: {
    ok: false,
    sentence:
      'Nothing was connected: both permissions (read mail and write drafts) are needed, and one was not given. Try again and tick both.',
  },
}
