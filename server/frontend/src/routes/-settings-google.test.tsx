import { fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, test, vi } from 'vitest'

import { SETTINGS_SECTIONS } from '@/lib/settings-nav'
import { ME, createEngine, seedHousehold, type Member } from '@/test/engine'
import type { SettingsState } from '@/test/engine-settings'
import { renderApp } from '@/test/render-app'

/**
 * Settings > Google > Mail (ADR 0099): the connection in words, never by colour alone, and the
 * three things a person can do (connect, connect again, disconnect). Nothing here ever shows mail.
 */

afterEach(() => {
  vi.unstubAllGlobals()
  window.history.replaceState({}, '', '/')
})

function engineFor(google: Partial<SettingsState['google']> = {}) {
  const members: Member[] = [
    { role: 'owner', user_id: ME.user_id, email: ME.email, name: 'Mia', joined_at: '2026-09-01T12:00:00Z' },
  ]
  const engine = createEngine({ ...seedHousehold(), members })
  Object.assign(engine.settings.google, google)
  return engine
}

describe('google mail connection', () => {
  test('not connected: says so and offers Connect Gmail, not Disconnect', async () => {
    renderApp('/settings/google', engineFor())
    expect(await screen.findByText(/Not connected\. Alfred cannot read or draft/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Connect Gmail' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Disconnect Gmail' })).not.toBeInTheDocument()
  })

  test('connected: says nothing he reads is kept, offers Disconnect only', async () => {
    renderApp('/settings/google', engineFor({ status: 'connected' }))
    expect(await screen.findByText(/Nothing he reads is kept/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Disconnect Gmail' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Connect Gmail' })).not.toBeInTheDocument()
  })

  test('lapsed: says access lapsed in words and offers Connect again', async () => {
    renderApp('/settings/google', engineFor({ status: 'lapsed' }))
    expect(await screen.findByRole('alert')).toHaveTextContent(/Access lapsed/)
    expect(screen.getByRole('button', { name: 'Connect again' })).toBeInTheDocument()
  })

  test('mail switched off on the engine is said, with nothing to press', async () => {
    renderApp('/settings/google', engineFor({ off: true }))
    expect(await screen.findByText(/Mail is switched off on this engine/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Gmail|again/ })).not.toBeInTheDocument()
  })

  test('Connect Gmail asks the engine for the consent address and goes there', async () => {
    const assign = vi.fn()
    vi.stubGlobal('location', { ...window.location, assign, search: '' })
    renderApp('/settings/google', engineFor())
    fireEvent.click(await screen.findByRole('button', { name: 'Connect Gmail' }))
    await waitFor(() => expect(assign).toHaveBeenCalledWith('https://accounts.example.test/consent'))
  })

  test('Disconnect Gmail returns to not connected', async () => {
    renderApp('/settings/google', engineFor({ status: 'connected' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Disconnect Gmail' }))
    expect(await screen.findByRole('button', { name: 'Connect Gmail' })).toBeInTheDocument()
  })

  test('the word Google left in the address is said once, in words', async () => {
    window.history.replaceState({}, '', '/settings/google?mail=scopes')
    renderApp('/settings/google?mail=scopes', engineFor())
    expect(await screen.findByText(/both permissions .* are needed/)).toBeInTheDocument()
  })

  test('the Google section is one of the Settings sections, so both surfaces list it', () => {
    expect(SETTINGS_SECTIONS.map((section) => section.to)).toContain('/settings/google')
  })
})
