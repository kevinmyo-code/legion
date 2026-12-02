import { render } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'

import { DIAGRAM_CARD } from '@/test/cards-seed'

import type { Line } from '@/assistant/live-client'

import { DiagramBody } from './diagram'
import { ScreenModalProvider } from './presenter'

/**
 * Live demo, 2026-11-18 (Kevin): "the doc diagram also flickers when it opens". The same diagram
 * was shown twice 33 s apart (the tour, then his question). Opening is one paint: the picture is in
 * place before the browser paints the dialog; and showing the diagram already on screen again
 * changes nothing in the page.
 */

// jsdom lays nothing out: give the modal's box a size, as the browser does, so the picture fits.
const realWidth = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'clientWidth')
const realHeight = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'clientHeight')
beforeEach(() => {
  Object.defineProperty(HTMLElement.prototype, 'clientWidth', { configurable: true, get: () => 800 })
  Object.defineProperty(HTMLElement.prototype, 'clientHeight', { configurable: true, get: () => 600 })
})
afterEach(() => {
  if (realWidth) Object.defineProperty(HTMLElement.prototype, 'clientWidth', realWidth)
  if (realHeight) Object.defineProperty(HTMLElement.prototype, 'clientHeight', realHeight)
})

describe('the diagram in the modal', () => {
  test('showing the same diagram again keeps the very same picture (no redraw)', () => {
    const { rerender, container } = render(<DiagramBody card={DIAGRAM_CARD} />)
    const first = container.querySelector('[data-diagram="full"] svg')
    expect(first).not.toBeNull()
    // What a second `show_diagram` of the same view hands the modal: equal content, new objects.
    rerender(<DiagramBody card={{ ...DIAGRAM_CARD, highlight: [...DIAGRAM_CARD.highlight] }} />)
    expect(container.querySelector('[data-diagram="full"] svg')).toBe(first)
  })
})

/**
 * Recruiter demo #518 (Kevin, 2026-11-30): "the architecture diagrams are still spazzing out".
 * The same view shown again with DIFFERENT highlights (the assistant points at another part of the
 * one picture) redrew the whole SVG, and the pin that sizes it did not run again, so the new copy
 * came up unsized for a paint. Highlights are a class on the node, never a reason to draw again.
 */
describe('the same view shown again with other highlighted parts (#518)', () => {
  const other = () => ({ ...DIAGRAM_CARD, highlight: ['rest'] })

  test('the picture is drawn once: the very same svg element, only the outline moves', () => {
    const { rerender, container } = render(<DiagramBody card={DIAGRAM_CARD} />)
    const first = container.querySelector('[data-diagram="full"] svg')
    expect(first).not.toBeNull()
    expect(first!.querySelector('[data-node="tooldoor"]')!.classList.contains('dg-hl')).toBe(true)
    rerender(<DiagramBody card={other()} />)
    const again = container.querySelector('[data-diagram="full"] svg')
    expect(again).toBe(first)
    expect(again!.querySelector('[data-node="tooldoor"]')!.classList.contains('dg-hl')).toBe(false)
    expect(again!.querySelector('[data-node="rest"]')!.classList.contains('dg-hl')).toBe(true)
  })

  test('the host is written to once per view, and the pinned size survives a new highlight', () => {
    const draws = vi.spyOn(Element.prototype, 'replaceChildren')
    const { rerender, container } = render(<DiagramBody card={DIAGRAM_CARD} />)
    const svg = () => container.querySelector<SVGSVGElement>('[data-diagram="full"] svg')!
    const pinned = svg().style.width
    expect(pinned).not.toBe('')
    const written = draws.mock.calls.length
    rerender(<DiagramBody card={other()} />)
    expect(draws.mock.calls.length).toBe(written)
    expect(svg().style.width).toBe(pinned)
    draws.mockRestore()
  })
})

describe('a diagram through the page modal, as the conversation streams it (#518)', () => {
  const tool = (id: number, highlight: string[]): Line => ({ id, kind: 'tool', ok: true, text: '', card: { ...DIAGRAM_CARD, highlight } })
  const ai = (id: number, text: string): Line => ({ id, kind: 'ai', text, via: 'typed', open: true, cut: false })

  test('one view is drawn once however many lines stream in or replace it', () => {
    const draws = vi.spyOn(Element.prototype, 'replaceChildren')
    const mounted = { count: 0 }
    const count = (records: MutationRecord[]) => {
      for (const r of records) for (const n of Array.from(r.addedNodes)) if (n instanceof Element && (n.matches('[data-diagram="full"]') || n.querySelector('[data-diagram="full"]'))) mounted.count++
    }
    const watch = new MutationObserver(count)
    watch.observe(document.body, { childList: true, subtree: true })
    const view = (lines: Line[]) => (
      <ScreenModalProvider lines={lines}>
        <p>page</p>
      </ScreenModalProvider>
    )
    const { rerender } = render(view([]))
    // The card arrives, then the spoken words stream in chunk by chunk.
    rerender(view([ai(1, 'Here'), tool(2, ['tooldoor'])]))
    for (const text of ['Here is', 'Here is the', 'Here is the layers.']) rerender(view([ai(1, text), tool(2, ['tooldoor'])]))
    // The same view asked for again pointing at another part: the earlier line's card is cleared.
    const cleared = { id: 2, kind: 'tool', ok: true, text: '' } as Line
    rerender(view([ai(1, 'Here is the layers.'), cleared, tool(3, ['rest'])]))
    rerender(view([ai(1, 'Here is the layers.'), cleared, tool(3, ['rest']), ai(4, 'And that.')]))
    count(watch.takeRecords())
    const svgs = document.querySelectorAll('[data-diagram="full"] svg')
    expect(svgs).toHaveLength(1)
    expect(svgs[0].querySelector('[data-node="rest"]')!.classList.contains('dg-hl')).toBe(true)
    expect(draws.mock.calls.length).toBe(1)
    expect(mounted.count).toBe(1)
    watch.disconnect()
    draws.mockRestore()
  })
})
