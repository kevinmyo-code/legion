import { describe, expect, test } from 'vitest'

import type { AssistantState } from '@/assistant/live-client'
import { loudness } from '@/assistant/web-audio'

import { OrbRenderer, orbMode, orbPoints, parseColour } from './orb'

const base: AssistantState = {
  phase: 'idle',
  mic: 'off',
  activity: 'idle',
  lines: [],
  companion: null,
  notice: null,
  ended: null,
}

describe('orbMode', () => {
  test('each conversation state shows as one mode', () => {
    expect(orbMode(base)).toBe('idle')
    expect(orbMode({ ...base, mic: 'starting' })).toBe('connecting')
    expect(orbMode({ ...base, phase: 'connecting', mic: 'on' })).toBe('connecting')
    expect(orbMode({ ...base, phase: 'live', mic: 'on', activity: 'idle' })).toBe('listening')
    expect(orbMode({ ...base, phase: 'live', mic: 'on', activity: 'listening' })).toBe('listening')
    expect(orbMode({ ...base, phase: 'live', mic: 'on', activity: 'thinking' })).toBe('thinking')
    expect(orbMode({ ...base, phase: 'live', mic: 'on', activity: 'speaking' })).toBe('speaking')
    // A typed question being checked still shows thinking.
    expect(orbMode({ ...base, phase: 'live', activity: 'thinking' })).toBe('thinking')
  })

  test('an ended conversation and a blocked mic rest', () => {
    expect(orbMode({ ...base, phase: 'ended', ended: 'Over.' })).toBe('resting')
    expect(orbMode({ ...base, notice: { kind: 'mic-denied', text: 'Blocked.' } })).toBe('resting')
  })
})

describe('OrbRenderer', () => {
  test('a change of mode is eased, not cut', () => {
    const orb = new OrbRenderer(10)
    const spinIdle = orb.params()[0]
    orb.setMode('thinking')
    orb.step(0.016, 0, false)
    const after = orb.params()[0]
    expect(after).toBeGreaterThan(spinIdle)
    expect(after).toBeLessThan(0.85)
    for (let i = 0; i < 200; i++) orb.step(0.05, 0, false)
    expect(orb.params()[0]).toBeCloseTo(0.85, 3)
  })

  test('reduced motion still reaches the new mode', () => {
    const orb = new OrbRenderer(10)
    orb.setMode('speaking')
    for (let i = 0; i < 200; i++) orb.step(0.05, 1, true)
    expect(orb.params()[2]).toBeCloseTo(1, 3)
  })

  /** Reduced motion changes the orb's place by a crossfade (ticket #532): 0.6 s, nothing moves. */
  test('it fades in and out over 0.6 s, at any frame rate, and the still orb does not move', () => {
    for (const frame of [1 / 60, 1 / 24]) {
      const orb = new OrbRenderer(50)
      orb.setPresent(true, 0)
      const first = orbPoints(50)
      orb.layout(first, 100, 100, 200, 1.7, true)
      // Whole frames, then the remainder: exactly `seconds`, whatever the frame length.
      const steps = (seconds: number) => {
        const whole = Math.floor(seconds / frame + 1e-9)
        for (let i = 0; i < whole; i++) orb.step(frame, 1, true)
        const rest = seconds - whole * frame
        if (rest > 1e-9) orb.step(rest, 1, true)
      }
      steps(0.3)
      expect(orb.opacity()).toBeCloseTo(0.5, 1)
      steps(0.3)
      expect(orb.opacity()).toBeCloseTo(1, 5)
      const later = orbPoints(50)
      orb.layout(later, 100, 100, 200, 1.7, true)
      expect(Array.from(later.x)).toEqual(Array.from(first.x))
      expect(Array.from(later.y)).toEqual(Array.from(first.y))
      orb.setPresent(false)
      steps(0.6)
      expect(orb.opacity()).toBeCloseTo(0, 5)
      // Gone is not drawn: nothing left to paint.
      const gone = orbPoints(50)
      orb.layout(gone, 100, 100, 200, 1.7)
      expect(gone.n).toBe(0)
    }
  })

  test('laid out aligned, point i of the orb is entry i, centred where asked', () => {
    const orb = new OrbRenderer(200)
    const out = orbPoints(200)
    orb.layout(out, 400, 300, 240, 1.7, true)
    expect(out.n).toBe(200)
    const cx = out.x.reduce((a, b) => a + b, 0) / 200
    const cy = out.y.reduce((a, b) => a + b, 0) / 200
    expect(Math.abs(cx - 400)).toBeLessThan(10)
    expect(Math.abs(cy - 300)).toBeLessThan(10)
    for (let i = 0; i < 200; i++) expect(Math.hypot(out.x[i] - 400, out.y[i] - 300)).toBeLessThan(240 * 0.34 * 1.2)
  })
})

describe('loudness', () => {
  test('silence is 0, a loud signal is 1, speech sits between', () => {
    expect(loudness([])).toBe(0)
    expect(loudness(new Float32Array(512))).toBe(0)
    expect(loudness(new Float32Array(512).fill(0.5))).toBe(1)
    const speech = loudness(new Float32Array(512).fill(0.03))
    expect(speech).toBeGreaterThan(0.2)
    expect(speech).toBeLessThan(0.9)
  })
})

describe('parseColour', () => {
  test('reads hex and computed rgb', () => {
    expect(parseColour('#8a2d1e')).toEqual([138, 45, 30])
    expect(parseColour(' rgb(29, 26, 22)')).toEqual([29, 26, 22])
    expect(parseColour('')).toBeNull()
  })
})
