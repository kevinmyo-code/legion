/**
 * How a page navigation is answered by the service worker: the network first, the
 * precached shell only when the network cannot answer.
 *
 * The precache used to answer every navigation (cache-first), so a returning
 * visitor always got the PREVIOUS deploy's `index.html`, and with it the previous
 * bundle, for one whole load before the new worker took over and reloaded them
 * (#548: an old `/try` bundle kept running after a ship). The server already
 * sends the shell with `Cache-Control: no-store` (`web.views.spa_index`), so the
 * network copy always names the current hashed bundle.
 *
 * What the phone PWA keeps: offline, a slow network (past `timeoutMs`) or a
 * server error still lands on the precached shell, so the installed app opens
 * with no signal exactly as before. What changes: online, the shell is fetched
 * each load (one small document) instead of read from cache.
 */
export const SHELL_TIMEOUT_MS = 3000

export async function networkFirstShell(
  request: Request,
  deps: {
    fetch: (request: Request) => Promise<Response>
    fallback: () => Promise<Response | undefined>
    timeoutMs?: number
  },
): Promise<Response> {
  const timeoutMs = deps.timeoutMs ?? SHELL_TIMEOUT_MS
  let timer: ReturnType<typeof setTimeout> | undefined
  const timedOut = new Promise<null>((resolve) => {
    timer = setTimeout(() => resolve(null), timeoutMs)
  })
  try {
    const live = await Promise.race([deps.fetch(request).catch(() => null), timedOut])
    if (live && live.ok) return live
  } finally {
    clearTimeout(timer)
  }
  const cached = await deps.fallback()
  if (cached) return cached
  return Response.error()
}
