import { fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'

import { PhoneSection } from './try-phone'

const phone = {
  title: 'Clips',
  intro: 'Invented clips.',
  clips: [
    { title: 'First clip', body: 'One.', video: '/fake/a.mp4' },
    { title: 'Second clip', body: 'Two.', video: '/fake/b.mp4' },
    { title: 'Third clip', body: 'Three.', video: '/fake/c.mp4' },
  ],
}

let play: ReturnType<typeof vi.spyOn>
let scrollTo: ReturnType<typeof vi.fn>

beforeEach(() => {
  play = vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue(undefined)
  scrollTo = vi.fn()
  vi.stubGlobal('scrollTo', scrollTo)
})
afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

const tab = (name: RegExp) => screen.getByRole('tab', { name })

test('Up and Down are left to the page: the key is not claimed', () => {
  render(<PhoneSection phone={phone} />)
  for (const key of ['ArrowDown', 'ArrowUp']) {
    // fireEvent returns false when a handler called preventDefault.
    expect(fireEvent.keyDown(tab(/First clip/), { key })).toBe(true)
  }
  expect(tab(/First clip/).getAttribute('aria-selected')).toBe('true')
})

test('arrows select and focus the next tab without starting playback', () => {
  render(<PhoneSection phone={phone} />)
  expect(fireEvent.keyDown(tab(/First clip/), { key: 'ArrowRight' })).toBe(false)
  expect(tab(/Second clip/).getAttribute('aria-selected')).toBe('true')
  expect(document.activeElement).toBe(tab(/Second clip/))
  fireEvent.keyDown(tab(/Second clip/), { key: 'ArrowLeft' })
  expect(tab(/First clip/).getAttribute('aria-selected')).toBe('true')
  fireEvent.keyDown(tab(/First clip/), { key: 'End' })
  expect(tab(/Third clip/).getAttribute('aria-selected')).toBe('true')
  fireEvent.keyDown(tab(/Third clip/), { key: 'Home' })
  expect(tab(/First clip/).getAttribute('aria-selected')).toBe('true')
  expect(play).not.toHaveBeenCalled()
})

test('a click plays the clip', () => {
  render(<PhoneSection phone={phone} />)
  fireEvent.click(tab(/Third clip/))
  expect(tab(/Third clip/).getAttribute('aria-selected')).toBe('true')
  expect(play).toHaveBeenCalledTimes(1)
})

// Moved from e2e/try-phone-videos-shots.spec.ts, which CI does not run. The real browser
// asserted the page did not scroll when a tab was chosen; jsdom has no layout, so the same
// promise is that nothing asks the window to scroll and focus is taken with preventScroll.
test('choosing a tab does not scroll the page', () => {
  const focus = vi.spyOn(HTMLElement.prototype, 'focus')
  render(<PhoneSection phone={phone} />)
  fireEvent.click(tab(/Third clip/))
  fireEvent.keyDown(tab(/Third clip/), { key: 'ArrowLeft' })
  expect(scrollTo).not.toHaveBeenCalled()
  expect(focus).toHaveBeenCalled()
  expect(focus.mock.calls.every(([arg]) => (arg as FocusOptions | undefined)?.preventScroll === true)).toBe(true)
})
