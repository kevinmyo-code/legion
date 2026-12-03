import { screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, test, vi } from 'vitest'

import { createEngine, seedHousehold, type EngineOptions } from '@/test/engine'
import { renderApp } from '@/test/render-app'

/**
 * A recruiter's demo visit gets `/try` (videos, resume, the assistant) and none
 * of the web app (issue #530, 2026-12-01). A live visit that lands on any app
 * route, by link or by typing the URL, is sent to `/try` before a screen mounts,
 * so no page asks the engine for anything. The engine refuses the app's page
 * APIs to a visit anyway (`household/recruiter_routes.py`); this pins the browser.
 */

afterEach(() => {
  vi.unstubAllGlobals()
})

const EXPIRES = new Date(Date.now() + 2 * 3_600_000).toISOString()

function visit(options: EngineOptions = {}) {
  const engine = createEngine({ ...seedHousehold(), signedIn: false, ...options })
  engine.demo.session = { role: 'recruiter', expires_at: EXPIRES, ref: 'acme' }
  return engine
}

/** What /try and its assistant may ask the engine (traced from `routes/try.tsx`). */
const TRY_DEPENDENCIES = [/^\/api\/auth\/me$/, /^\/api\/auth\/csrf$/, /^\/api\/demo\//, /^\/api\/assistant\//]

function askedOutsideTry(calls: Record<string, unknown>): string[] {
  return Object.keys(calls).filter((key) => {
    const path = key.slice(key.indexOf(' ') + 1).split('?')[0]
    return !TRY_DEPENDENCIES.some((allowed) => allowed.test(path))
  })
}

const APP_ROUTES = [
  '/',
  '/lists',
  '/calendar',
  '/bought',
  '/bought/log',
  '/money',
  '/pantry',
  '/fleet',
  '/places',
  '/notes',
  '/runs',
  '/body',
  '/books',
  '/games',
  '/claude',
  '/settings',
  '/settings/bank',
  '/settings/google',
]

describe('a recruiter who opens the web app', () => {
  test.each(APP_ROUTES.flatMap((path) => [[path, 'workbench'], [path, 'family']] as const))(
    '%s (%s) is sent to /try and asks for nothing outside it',
    async (path, surface) => {
      const engine = visit()
      const { router } = renderApp(path, engine, surface)
      await waitFor(() => expect(router.state.location.pathname).toBe('/try'))
      expect(await screen.findByRole('heading', { level: 1 })).toBeInTheDocument()
      expect(screen.queryByRole('note', { name: 'Demo visit' })).not.toBeInTheDocument()
      expect(screen.queryByRole('navigation', { name: 'Sections' })).not.toBeInTheDocument()
      expect(askedOutsideTry(engine.calls)).toEqual([])
    },
  )

  test('the redirect replaces the history entry, so Back does not return to the app', async () => {
    const { router } = renderApp('/money', visit(), 'workbench')
    await waitFor(() => expect(router.state.location.pathname).toBe('/try'))
    expect(router.history.length).toBe(1)
  })
})

describe('a member is untouched', () => {
  test('stays on the app screen, no banner, every screen in the nav, Files tab present', async () => {
    const { router } = renderApp('/money', createEngine(seedHousehold()), 'workbench')
    expect(await screen.findByRole('tab', { name: 'Files' })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/money')
    expect(screen.queryByRole('note', { name: 'Demo visit' })).not.toBeInTheDocument()
    const nav = screen.getByRole('navigation', { name: 'Sections' })
    for (const shown of ['Body', 'Settings', 'Games', 'Books']) {
      expect(within(nav).getByRole('link', { name: shown })).toBeInTheDocument()
    }
  })
})
