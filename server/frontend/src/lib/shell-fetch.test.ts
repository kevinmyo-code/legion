import { describe, expect, it, vi } from 'vitest'

import { networkFirstShell } from './shell-fetch'

const req = new Request('https://x.test/try')
const shell = (body: string) => new Response(body, { status: 200 })

describe('network-first shell', () => {
  it('serves the live shell when the network answers, never the cached one', async () => {
    const fallback = vi.fn(async () => shell('old'))
    const res = await networkFirstShell(req, { fetch: async () => shell('new'), fallback })
    expect(await res.text()).toBe('new')
    expect(fallback).not.toHaveBeenCalled()
  })

  it('falls back to the precached shell when offline', async () => {
    const res = await networkFirstShell(req, {
      fetch: async () => {
        throw new TypeError('offline')
      },
      fallback: async () => shell('cached'),
    })
    expect(await res.text()).toBe('cached')
  })

  it('falls back on a server error', async () => {
    const res = await networkFirstShell(req, {
      fetch: async () => new Response('down', { status: 503 }),
      fallback: async () => shell('cached'),
    })
    expect(await res.text()).toBe('cached')
  })

  it('falls back when the network is slower than the timeout', async () => {
    vi.useFakeTimers()
    const pending = networkFirstShell(req, {
      fetch: () => new Promise<Response>(() => undefined),
      fallback: async () => shell('cached'),
      timeoutMs: 1000,
    })
    await vi.advanceTimersByTimeAsync(1000)
    expect(await (await pending).text()).toBe('cached')
    vi.useRealTimers()
  })

  it('is a network error when there is neither', async () => {
    const res = await networkFirstShell(req, {
      fetch: async () => {
        throw new TypeError('offline')
      },
      fallback: async () => undefined,
    })
    expect(res.type).toBe('error')
  })
})
