import { fireEvent, render, screen, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import type { Line } from '@/assistant/live-client'
import { type CallCard, firstAudioLabel, latencyRows, money } from '@/lib/store-rep'

import { CallCardView } from './call-card'

/**
 * The store-rep demo's after-call card (`server/demo/shop/call_card.py` builds it; this only shows
 * it). Invented call, invented shop.
 */

const CARD: CallCard = {
  outcome: 'order_placed',
  outcome_words: 'Order placed',
  summary: ['2 visitor turns.', 'Discussed: Ridgeline 40L Daypack.', 'Placed LP-1234 for $143.00.'],
  transcript: [
    { who: 'visitor', text: 'I need a daypack.', typed: false, at: '11-22 10:00:00.000' },
    { who: 'assistant', text: 'The Ridgeline 40L is $129.00.', typed: false, at: '11-22 10:00:01.000' },
    { who: 'visitor', text: 'Yes, place it.', typed: true, at: '11-22 10:00:09.000' },
  ],
  turns: [
    { kind: 'turn', spoken: true, first_audio_ms: 820, answer_audio_ms: 1400, stt_ms: 300, turn_ms: 2100 },
    { kind: 'turn', spoken: false, first_audio_ms: null, answer_audio_ms: null, stt_ms: null, turn_ms: 900 },
  ],
  median_first_audio_ms: 820,
  first_audio_samples: 1,
  record: { record_type: 'call', outcome: 'order_placed', orders: [{ ref: 'LP-1234', total_cents: 14300 }] },
}

describe('money', () => {
  test('always two places, thousands grouped, like code speaks them', () => {
    expect(money(12900)).toBe('$129.00')
    expect(money(5)).toBe('$0.05')
    expect(money(123456789)).toBe('$1,234,567.89')
  })
})

describe('latencyRows', () => {
  test('a typed turn says it was not spoken instead of a number never measured', () => {
    expect(latencyRows(CARD.turns)).toEqual([
      { label: 'Turn 1', via: 'spoken', ms: 820 },
      { label: 'Turn 2', via: 'typed', ms: null },
    ])
  })

  test('the greeting is labelled, and turn numbers skip it', () => {
    const rows = latencyRows([{ ...CARD.turns[0], kind: 'greeting' }, CARD.turns[0]])
    expect(rows.map((r) => r.label)).toEqual(['Greeting', 'Turn 1'])
  })
})

describe('firstAudioLabel', () => {
  test('one measured turn is that turn, not a median', () => {
    expect(firstAudioLabel({ median_first_audio_ms: 485, first_audio_samples: 1 })).toEqual({
      label: 'First audio',
      ms: 485,
      over: '1 spoken turn',
    })
  })

  test('several turns are a median and say over how many', () => {
    expect(firstAudioLabel({ median_first_audio_ms: 600, first_audio_samples: 4 })).toEqual({
      label: 'First audio, median',
      ms: 600,
      over: '4 spoken turns',
    })
  })

  test('nothing spoken, nothing shown', () => {
    expect(firstAudioLabel({ median_first_audio_ms: null, first_audio_samples: 0 })).toBeNull()
  })
})

describe('CallCardView', () => {
  test('shows the outcome, the summary and the CRM record first', () => {
    render(<CallCardView card={CARD} />)
    const card = screen.getByTestId('call-card')
    expect(within(card).getByText('Order placed')).toHaveAttribute('data-outcome', 'order_placed')
    expect(within(card).getByText('Placed LP-1234 for $143.00.')).toBeInTheDocument()
    expect(within(card).getByText(/"record_type": "call"/)).toBeInTheDocument()
    expect(within(card).getByText('820 ms')).toBeInTheDocument()
    expect(card).toHaveTextContent('First audio: 820 ms (1 spoken turn)')
    expect(card).not.toHaveTextContent('median')
  })

  test('the transcript marks a typed line, and the latency tab never invents a typed turn time', () => {
    render(<CallCardView card={CARD} />)
    fireEvent.mouseDown(screen.getByRole('tab', { name: 'Transcript' }))
    fireEvent.click(screen.getByRole('tab', { name: 'Transcript' }))
    expect(screen.getByText('Caller (typed)')).toBeInTheDocument()
    fireEvent.mouseDown(screen.getByRole('tab', { name: 'Latency' }))
    fireEvent.click(screen.getByRole('tab', { name: 'Latency' }))
    expect(screen.getByText('not spoken')).toBeInTheDocument()
  })

  describe("transcript built from this page's own call (#541)", () => {
    // The engine keeps no assistant text (#475): its transcript holds the visitor's lines only.
    const ENGINE_ONLY: CallCard = {
      ...CARD,
      transcript: [
        { who: 'visitor', text: 'I need a daypack.', typed: false, at: '11-22 10:00:00.000' },
        { who: 'visitor', text: 'Yes, place it.', typed: true, at: '11-22 10:00:09.000' },
      ],
    }
    const LIVE: Line[] = [
      { id: 1, kind: 'ai', text: 'Welcome to the shop.', via: 'spoken', open: false, cut: false },
      { id: 2, kind: 'me', text: 'I need a daypack.', via: 'spoken', open: false },
      { id: 3, kind: 'ai', text: 'The Ridgeline 40L is $129.00.', via: 'spoken', open: false, cut: false },
      { id: 4, kind: 'me', text: 'Yes, place it.', via: 'typed', open: false },
      { id: 5, kind: 'sys', text: 'Stopped speaking because you typed.' },
      { id: 6, kind: 'ai', text: 'Done, but the pack was', via: 'spoken', open: false, cut: true },
    ]

    function openTranscript() {
      fireEvent.mouseDown(screen.getByRole('tab', { name: 'Transcript' }))
      fireEvent.click(screen.getByRole('tab', { name: 'Transcript' }))
    }

    test("the rep's replies show beside the visitor's lines, in order, a cut reply said to be cut", () => {
      render(<CallCardView card={ENGINE_ONLY} live={LIVE} />)
      openTranscript()
      const items = screen.getAllByRole('listitem').filter((li) => li.closest('ol'))
      expect(items.map((li) => li.textContent)).toEqual([
        'RepWelcome to the shop.',
        'CallerI need a daypack.',
        'RepThe Ridgeline 40L is $129.00.',
        'Caller (typed)Yes, place it.',
        'Rep (cut off)Done, but the pack was',
      ])
    })

    test('a call with no replies says so in words', () => {
      render(<CallCardView card={ENGINE_ONLY} live={[LIVE[1]]} />)
      openTranscript()
      expect(screen.getByText('I need a daypack.')).toBeInTheDocument()
      expect(screen.getByText('The rep gave no replies on this call.')).toBeInTheDocument()
    })

    test('with no live lines (page reloaded) the engine lines show and the gap is said', () => {
      render(<CallCardView card={ENGINE_ONLY} live={[]} />)
      openTranscript()
      expect(screen.getByText('Yes, place it.')).toBeInTheDocument()
      expect(screen.getByText(/rep.s replies are not kept by the engine/i)).toBeInTheDocument()
    })
  })
})
