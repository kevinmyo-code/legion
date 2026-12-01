/**
 * Reload once when a new deploy's service worker takes over this page.
 *
 * `src/sw.ts` calls `skipWaiting()` and `clients.claim()`, so a new worker takes
 * control of an open page as soon as it installs. Without a reload the page keeps
 * running the old bundle it was served from the old precache. On 2026-10-03 the
 * first deploy of the web revamp looked like "still the old site" for exactly this
 * reason.
 *
 * Rules:
 * - **First install never reloads.** If no worker controlled the page when it
 *   loaded, the page is already running the current bundle, and `clients.claim()`
 *   firing `controllerchange` means nothing changed for the person. A LATER
 *   takeover in that same page life is a real deploy, and reloads.
 * - **Never reload over unsaved input.** While a dialog is open or a field has
 *   focus, the reload waits until the page is next hidden (tab switched, app
 *   backgrounded), so the person never loses what they were typing.
 * - **Never reload mid-call.** A live microphone or a reply being spoken holds the
 *   reload (`holdReload`), even in a hidden tab (a call carries on in the
 *   background); it goes ahead once every hold is let go.
 * - **Once.** A second `controllerchange` in the same page life does nothing.
 */
export interface ReloadDeps {
  hadController: boolean
  isBusy: () => boolean
  isHidden: () => boolean
  /** True while a voice session holds the page (`holdReload`). */
  isHeld: () => boolean
  reload: () => void
  onHidden: (run: () => void) => void
  /** Calls `run` once, the next time no hold remains. */
  onReleased: (run: () => void) => void
}

let holds = 0
let releaseWaiters: Array<() => void> = []

/**
 * Keep the page from reloading into a new deploy until the returned function is
 * called (a voice session's microphone, a reply being spoken). Idempotent.
 */
export function holdReload(): () => void {
  holds += 1
  let released = false
  return () => {
    if (released) return
    released = true
    holds -= 1
    if (holds > 0) return
    const waiting = releaseWaiters
    releaseWaiters = []
    for (const run of waiting) run()
  }
}

export function reloadIsHeld(): boolean {
  return holds > 0
}

export function whenReloadReleased(run: () => void): void {
  releaseWaiters.push(run)
}

export function makeControllerChangeHandler(deps: ReloadDeps): () => void {
  let controlled = deps.hadController
  let done = false
  return () => {
    if (!controlled) {
      controlled = true
      return
    }
    if (done) return
    done = true
    const attempt = () => {
      if (deps.isHeld()) {
        deps.onReleased(attempt)
      } else if (deps.isHidden() || !deps.isBusy()) {
        deps.reload()
      } else {
        deps.onHidden(() => (deps.isHeld() ? attempt() : deps.reload()))
      }
    }
    attempt()
  }
}

/** True while someone may be mid-edit: an open dialog, or focus in a field. */
export function pageIsBusy(doc: Document = document): boolean {
  if (doc.querySelector('[role="dialog"], [role="alertdialog"]')) return true
  const active = doc.activeElement
  if (!active) return false
  const tag = active.tagName
  return (
    tag === 'INPUT' ||
    tag === 'TEXTAREA' ||
    tag === 'SELECT' ||
    (active as HTMLElement).isContentEditable === true
  )
}

export function installReloadOnUpdate(): void {
  if (typeof navigator === 'undefined' || !('serviceWorker' in navigator)) return
  const container = navigator.serviceWorker
  const handler = makeControllerChangeHandler({
    hadController: container.controller !== null,
    isBusy: () => pageIsBusy(),
    isHidden: () => document.visibilityState === 'hidden',
    isHeld: reloadIsHeld,
    onReleased: whenReloadReleased,
    reload: () => window.location.reload(),
    onHidden: (run) => {
      const listener = () => {
        if (document.visibilityState !== 'hidden') return
        document.removeEventListener('visibilitychange', listener)
        run()
      }
      document.addEventListener('visibilitychange', listener)
    },
  })
  container.addEventListener('controllerchange', handler)
  startUpdateChecks({
    ready: container.ready,
    isVisible: () => document.visibilityState === 'visible',
    onVisible: (run) =>
      document.addEventListener('visibilitychange', () => {
        if (document.visibilityState === 'visible') run()
      }),
    every: (run, ms) => {
      window.setInterval(run, ms)
    },
  })
}

/** How often an open page asks the server whether a new worker exists. */
export const UPDATE_CHECK_MS = 30 * 60 * 1000

export interface UpdateCheckDeps {
  /** Resolves to the page's registration (the page may never have one). */
  ready: Promise<{ update: () => Promise<unknown> }>
  isVisible: () => boolean
  onVisible: (run: () => void) => void
  every: (run: () => void, ms: number) => void
}

/**
 * A browser re-checks `sw.js` on navigation only, so a page left open (a
 * home-screen PWA especially) never hears of a deploy. Ask when the page comes
 * back to the front and every half hour while it is showing. A failed check
 * (offline) is silent: the next one tries again.
 */
export function startUpdateChecks(deps: UpdateCheckDeps): void {
  const check = () => {
    if (!deps.isVisible()) return
    void deps.ready.then((registration) => registration.update()).catch(() => undefined)
  }
  deps.onVisible(check)
  deps.every(check, UPDATE_CHECK_MS)
}
