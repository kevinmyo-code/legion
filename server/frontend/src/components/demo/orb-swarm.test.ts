import { describe, expect, test } from 'vitest'

import { OrbRenderer, orbPoints } from '@/components/assistant/orb'

import { OrbSwarm, type Anchor } from './orb-swarm'

/**
 * The swarm as numbers (ticket #532, prototype C): the points leave the orb they are in, fly, and
 * bind to their slots in the orb at the new place in bounded time; sent back mid-flight they turn
 * from where they are, with no jump. The browser run times it and films it.
 */

const N = 300
const STAGE: Anchor = { x: 720, y: 300, size: 240 }
const REST: Anchor = { x: 1312, y: 410, size: 160 }
const FRAME = 1 / 60

function rig(flyers = N) {
  const orb = new OrbRenderer(N)
  const swarm = new OrbSwarm(N, flyers)
  const slots = orbPoints(N)
  const from = orbPoints(N)
  const at = (anchor: Anchor, out = slots) => {
    out.n = 0
    orb.layout(out, anchor.x, anchor.y, anchor.size, 1.7, true)
    return out
  }
  swarm.place(at(STAGE))
  /** Run `seconds` toward `to` (leaving `away`), at 60 frames a second; the largest step any point took. */
  const run = (seconds: number, to: Anchor, away: Anchor) => {
    let largest = 0
    for (let f = 0; f < Math.round(seconds * 60); f++) {
      orb.step(FRAME, 0, false)
      swarm.step(FRAME, at(to), at(away, from))
      for (let i = 0; i < N; i++) largest = Math.max(largest, Math.hypot(swarm.px[i] - swarm.lx[i], swarm.py[i] - swarm.ly[i]))
    }
    return largest
  }
  return { swarm, run, at }
}

describe('the swarm', () => {
  test('at rest every point sits on its slot', () => {
    const { swarm, run, at } = rig()
    run(0.5, STAGE, REST)
    const slots = at(STAGE)
    expect(swarm.busy()).toBe(false)
    for (let i = 0; i < N; i++) {
      expect(swarm.px[i]).toBeCloseTo(slots.x[i])
      expect(swarm.py[i]).toBeCloseTo(slots.y[i])
    }
  })

  test('sent to the rest place, the points leave in turn and all bind there in about 2.5 s', () => {
    const { swarm, run, at } = rig()
    swarm.go(REST, false)
    // Held at first, from the rim facing the new place: none has gone yet.
    expect(swarm.counts().holding).toBe(N)
    run(0.2, REST, STAGE)
    const early = swarm.counts()
    expect(early.flying).toBeGreaterThan(0)
    expect(early.holding).toBeGreaterThan(0)
    run(0.6, REST, STAGE)
    expect(swarm.counts().holding).toBe(0)
    run(2.0, REST, STAGE)
    expect(swarm.counts()).toEqual({ bound: N, flying: 0, holding: 0 })
    run(1.3, REST, STAGE)
    expect(swarm.busy()).toBe(false)
    const slots = at(REST)
    for (let i = 0; i < N; i++) {
      expect(Math.hypot(swarm.px[i] - slots.x[i], swarm.py[i] - slots.y[i])).toBeLessThan(0.01)
    }
  })

  test('the first to leave face the new place', () => {
    const { swarm, run } = rig()
    swarm.go(REST, false)
    run(0.1, REST, STAGE)
    const gone: number[] = []
    for (let i = 0; i < N; i++) if (swarm.state[i] === 1) gone.push(swarm.lx[i])
    expect(gone.length).toBeGreaterThan(0)
    // REST is to the right: the first points left from the orb's right-hand side.
    for (const x of gone) expect(x).toBeGreaterThan(STAGE.x)
  })

  test('sent back mid-flight, each point turns from where it is: no jump, and all are home again', () => {
    const { swarm, run, at } = rig()
    swarm.go(REST, false)
    const out = run(0.7, REST, STAGE)
    const before = swarm.counts()
    expect(before.flying).toBeGreaterThan(0)
    const x = Float32Array.from(swarm.px)
    const y = Float32Array.from(swarm.py)
    swarm.go(STAGE, true)
    // The turn itself moves nothing.
    for (let i = 0; i < N; i++) {
      expect(swarm.px[i]).toBe(x[i])
      expect(swarm.py[i]).toBe(y[i])
    }
    const back = run(4, STAGE, REST)
    // No step after the turn is larger than the flight's own steps were (with a margin).
    expect(back).toBeLessThan(Math.max(out, 20) * 1.5)
    expect(swarm.busy()).toBe(false)
    const slots = at(STAGE)
    for (let i = 0; i < N; i++) {
      expect(Math.hypot(swarm.px[i] - slots.x[i], swarm.py[i] - slots.y[i])).toBeLessThan(0.01)
    }
  })

  test('a point still waiting to leave when the swarm is sent back is home at once', () => {
    const { swarm, run } = rig()
    swarm.go(REST, false)
    run(0.05, REST, STAGE)
    const waiting = swarm.counts().holding
    expect(waiting).toBeGreaterThan(0)
    swarm.go(STAGE, true)
    expect(swarm.counts().bound).toBe(waiting)
    expect(swarm.counts().holding).toBe(0)
  })

  test('a moving destination (the stage scrolling) is still reached', () => {
    const { swarm, run, at } = rig()
    swarm.go(REST, false)
    run(3.5, REST, STAGE)
    swarm.go(STAGE, true)
    // The stage orb scrolls into view as the points fly home: 200 px over a second.
    for (let f = 0; f < 60; f++) run(FRAME, { ...STAGE, y: STAGE.y - 200 + (200 * f) / 60 }, REST)
    run(3.5, STAGE, REST)
    expect(swarm.busy()).toBe(false)
    const slots = at(STAGE)
    for (let i = 0; i < N; i++) expect(Math.hypot(swarm.px[i] - slots.x[i], swarm.py[i] - slots.y[i])).toBeLessThan(0.01)
  })

  /** Ticket #546: the orb flies on every move, so the swarm goes between any two places. */
  describe('between any places', () => {
    const LEFT: Anchor = { x: 120, y: 410, size: 160 }

    test('settled at one side, it flies again to the other, and again back', () => {
      const { swarm, run, at } = rig()
      swarm.go(REST, false)
      run(4, REST, STAGE)
      expect(swarm.busy()).toBe(false)
      swarm.go(LEFT, false)
      expect(swarm.counts().holding).toBe(N)
      run(0.8, LEFT, REST)
      expect(swarm.counts().flying).toBeGreaterThan(N / 2)
      run(3.5, LEFT, REST)
      expect(swarm.busy()).toBe(false)
      const slots = at(LEFT)
      for (let i = 0; i < N; i++) expect(Math.hypot(swarm.px[i] - slots.x[i], swarm.py[i] - slots.y[i])).toBeLessThan(0.01)
    })

    test('sent on to a third place mid-flight, no point jumps: those still waiting set off from where they are', () => {
      const { swarm, run, at } = rig()
      swarm.go(REST, false)
      const out = run(0.3, REST, STAGE)
      const waiting = swarm.counts().holding
      expect(waiting).toBeGreaterThan(0)
      const x = Float32Array.from(swarm.px)
      const y = Float32Array.from(swarm.py)
      swarm.go(LEFT, false)
      // Nobody is home at once (the stage is not where it is going): all are in the air, none has
      // reached the rest place yet to wait there; and the turn moves nothing.
      expect(swarm.counts()).toEqual({ bound: 0, flying: N, holding: 0 })
      for (let i = 0; i < N; i++) {
        expect(swarm.px[i]).toBe(x[i])
        expect(swarm.py[i]).toBe(y[i])
      }
      const on = run(4.5, LEFT, REST)
      expect(on).toBeLessThan(Math.max(out, 20) * 1.5)
      expect(swarm.busy()).toBe(false)
      const slots = at(LEFT)
      for (let i = 0; i < N; i++) expect(Math.hypot(swarm.px[i] - slots.x[i], swarm.py[i] - slots.y[i])).toBeLessThan(0.01)
    })

    test('with only some flying, a third place mid-fade still ends with the whole orb there', () => {
      const { swarm, run } = rig(140)
      swarm.go(REST, false)
      run(1.4, REST, STAGE)
      swarm.go(LEFT, false)
      run(5, LEFT, REST)
      expect(swarm.busy()).toBe(false)
      for (let i = 0; i < N; i++) expect(swarm.across(i)).toBe(1)
    })
  })

  /** A phone flies fewer points but keeps the orb's density at rest (review of #532). */
  describe('with only some points flying', () => {
    const FLYERS = 140

    test('the flyers are the asked share, spread from pole to pole', () => {
      const { swarm } = rig(FLYERS)
      expect(swarm.flyers()).toBe(FLYERS)
      expect(new OrbSwarm(N).flyers()).toBe(N)
      // Points run pole to pole by index: each third of the sphere gets about a third of the flyers.
      swarm.go(REST, false)
      const counts = [0, 0, 0]
      for (let i = 0; i < N; i++) if (swarm.state[i] !== 0) counts[Math.floor((i * 3) / N)]++
      for (const c of counts) expect(Math.abs(c - FLYERS / 3)).toBeLessThanOrEqual(1)
    })

    test('the rest never move: they fade out of the orb they leave and into the new one, then the whole orb is there', () => {
      const { swarm, run, at } = rig(FLYERS)
      swarm.go(REST, false)
      expect(swarm.counts().holding).toBe(FLYERS)
      const stay = Array.from({ length: N }, (_, i) => i).filter((i) => swarm.state[i] === 0)
      expect(stay).toHaveLength(N - FLYERS)
      for (const i of stay) expect(swarm.across(i)).toBe(0)
      run(0.5, REST, STAGE)
      // Not yet: the flyers go first.
      for (const i of stay) expect(swarm.across(i)).toBe(0)
      run(1.0, REST, STAGE)
      const mid = swarm.across(stay[0])
      expect(mid).toBeGreaterThan(0)
      expect(mid).toBeLessThan(1)
      // Mid-fade each is drawn in both orbs, its alpha split between them.
      const out = orbPoints(N * 2)
      const to = at(REST)
      const from = at(STAGE, orbPoints(N))
      swarm.paint(out, to, from, 1.7, 1.7)
      expect(out.n).toBeGreaterThan(N)
      run(3, REST, STAGE)
      expect(swarm.busy()).toBe(false)
      for (const i of stay) expect(swarm.across(i)).toBe(1)
      const slots = at(REST)
      for (let i = 0; i < N; i++) expect(Math.hypot(swarm.px[i] - slots.x[i], swarm.py[i] - slots.y[i])).toBeLessThan(0.01)
      // At rest all N are drawn once, as the orb.
      const rest = orbPoints(N * 2)
      swarm.paint(rest, slots, null, 1.7, 1.7)
      expect(rest.n).toBe(N)
    })

    test('sent back mid-fade, those that stay turn their fade round from where it is', () => {
      const { swarm, run } = rig(FLYERS)
      swarm.go(REST, false)
      run(1.4, REST, STAGE)
      const i = Array.from({ length: N }, (_, k) => k).find((k) => swarm.across(k) > 0 && swarm.across(k) < 1)!
      const before = swarm.across(i)
      swarm.go(STAGE, true)
      // Its share in the stage orb is unchanged by the turn.
      expect(swarm.across(i)).toBeCloseTo(1 - before)
      run(4, STAGE, REST)
      expect(swarm.busy()).toBe(false)
      expect(swarm.across(i)).toBe(1)
    })
  })

  test('what it paints: held points as the orb they leave, the rest as heads or the new orb', () => {
    const { swarm, run, at } = rig()
    swarm.go(REST, false)
    run(0.3, REST, STAGE)
    const out = orbPoints(N)
    const counts = swarm.counts()
    swarm.paint(out, at(REST), at(STAGE, orbPoints(N)), 1.7, 1.7 * (160 / 240))
    // Every point is drawn somewhere (none invisible mid-flight).
    expect(out.n).toBeGreaterThan(N * 0.9)
    expect(counts.holding + counts.flying + counts.bound).toBe(N)
  })
})
