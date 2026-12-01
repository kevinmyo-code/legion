import { describe, expect, test } from 'vitest'

import { markTargets, OrbRenderer } from '@/components/assistant/orb'

import {
  flightPlace,
  flightTravel,
  flyingPoints,
  moveTo,
  ORB_POINTS,
  sideRestX,
  spotAnchor,
  spotOf,
  type FlightGeometry,
  type Leg,
  type Place,
  type Spot,
} from './orb-flight'

/**
 * Where the orb is, as numbers (Kevin, 2026-11-22: one orb from the middle of the page to its side
 * place, never vanishing; ticket #532: it changes place at a scroll threshold and its points fly;
 * ticket #546: it flies on every change of place). The browser check measures the flight on screen;
 * these pin the places, the threshold and which changes are flights.
 */

// A 1440 x 900 desk at 16 px to the rem: the stage orb 240 px wide, its centre 300 px down.
const DESK: FlightGeometry = {
  stageX: 720,
  stageY: 300,
  size: 240,
  sideLeftX: 120,
  sideRightX: 1440 - 128,
  sideY: 450 - 40,
  sideSize: 160,
  dockX: 40,
  dockY: 868,
  dockSize: 48,
  travel: 500,
}

describe('the places', () => {
  test('at the stage it sits exactly on the stage orb, at its size, and scrolls with it', () => {
    expect(spotAnchor(DESK, 'stage', 0, 0)).toEqual({ x: 720, y: 300, size: 240 })
    expect(spotAnchor(DESK, 'stage', 0, 120)).toEqual({ x: 720, y: 180, size: 240 })
  })

  test('beside the sections it is 10rem wide on either side, and in the foot bar 48 px, wherever the page is', () => {
    for (const y of [0, 500, 5000]) {
      expect(spotAnchor(DESK, 'side-right', 0, y)).toEqual({ x: DESK.sideRightX, y: DESK.sideY, size: 160 })
      expect(spotAnchor(DESK, 'side-left', 0, y)).toEqual({ x: DESK.sideLeftX, y: DESK.sideY, size: 160 })
      expect(spotAnchor(DESK, 'dock', 0, y)).toEqual({ x: 40, y: 868, size: 48 })
    }
  })

  test('the spot for each place: the stage, the side of the section in view, or the foot bar', () => {
    expect(spotOf('stage', 'side', 'left')).toBe('stage')
    expect(spotOf('stage', 'dock', 'right')).toBe('stage')
    expect(spotOf('rest', 'side', 'left')).toBe('side-left')
    expect(spotOf('rest', 'side', 'right')).toBe('side-right')
    // On a phone the side of the section changes nothing: the orb stays in the foot bar.
    expect(spotOf('rest', 'dock', 'left')).toBe('dock')
    expect(spotOf('rest', 'dock', 'right')).toBe('dock')
  })

  test('every change of spot is a flight from where it was going; going back is a reversal', () => {
    let leg: Leg | null = null
    const at = (spot: Spot) => {
      const m = moveTo(leg, spot)
      leg = m.leg
      return m
    }
    expect(at('stage')).toMatchObject({ first: true, go: null })
    expect(at('stage')).toMatchObject({ first: false, go: null })
    expect(at('side-right')).toEqual({ leg: { from: 'stage', to: 'side-right' }, first: false, go: { back: false } })
    // The next section is on the left: a flight across the page, not a glide.
    expect(at('side-left')).toEqual({ leg: { from: 'side-right', to: 'side-left' }, first: false, go: { back: false } })
    // Straight back before it lands: a reversal.
    expect(at('side-right')).toEqual({ leg: { from: 'side-left', to: 'side-right' }, first: false, go: { back: true } })
    expect(at('side-right').go).toBeNull()
    expect(at('stage')).toEqual({ leg: { from: 'side-right', to: 'stage' }, first: false, go: { back: false } })
  })

  test('it leaves at 30% of the way the stage takes to go, and comes back under 20%', () => {
    let place: Place = 'stage'
    const at = (y: number) => (place = flightPlace(y, DESK.travel, place))
    expect(at(0)).toBe('stage')
    expect(at(149)).toBe('stage')
    expect(at(150)).toBe('rest')
    expect(at(5000)).toBe('rest')
    // Between the two lines it stays where it is, either way: a page resting there does not
    // send the swarm to and fro.
    expect(at(120)).toBe('rest')
    expect(at(99)).toBe('stage')
    expect(at(120)).toBe('stage')
    expect(at(150)).toBe('rest')
  })

  test('the stage leaves the upper part of the screen over the travel, never under 360 px', () => {
    expect(flightTravel(1000, 900)).toBe(640)
    expect(flightTravel(400, 900)).toBe(360)
  })

  test('the orb always has 1500 points; all fly from 900 px wide, 700 under it', () => {
    expect(ORB_POINTS).toBe(1500)
    expect(flyingPoints(1440)).toBe(1500)
    expect(flyingPoints(900)).toBe(1500)
    expect(flyingPoints(899)).toBe(700)
    expect(flyingPoints(384)).toBe(700)
  })

  test("the side rest place is the middle of the 12rem column each section keeps", () => {
    expect(sideRestX('right', 1440, 16)).toBe(1440 - 14 * 16 + 6 * 16)
    expect(sideRestX('left', 1440, 16)).toBe(1.5 * 16 + 6 * 16)
  })
})

describe('the mark (the Q at its section)', () => {
  // An invented 8 x 8 mark: a 4 x 2 bar.
  const size = 8
  const alpha = new Uint8Array(size * size)
  for (let y = 3; y < 5; y++) for (let x = 2; x < 6; x++) alpha[y * size + x] = 255

  test('every point gets a target inside the mark, centred, the long side spanning -1..1', () => {
    const targets = markTargets(alpha, size, 300)
    expect(targets).toHaveLength(600)
    for (let i = 0; i < 300; i++) {
      expect(Math.abs(targets[i * 2])).toBeLessThanOrEqual(1)
      expect(Math.abs(targets[i * 2 + 1])).toBeLessThanOrEqual(0.5)
    }
  })

  test('the same targets on every load', () => {
    expect(markTargets(alpha, size, 50)).toEqual(markTargets(alpha, size, 50))
  })

  test('nothing to draw with: a ring, never nothing', () => {
    const ring = markTargets(new Uint8Array(size * size), size, 20)
    for (let i = 0; i < 20; i++) expect(Math.hypot(ring[i * 2], ring[i * 2 + 1])).toBeCloseTo(0.8)
  })

  test('the orb gathers into the mark in about a second and scatters back, motion or not', () => {
    for (const still of [false, true]) {
      const orb = new OrbRenderer(100)
      orb.setMark(markTargets(alpha, size, orb.size()))
      for (let i = 0; i < 60; i++) orb.step(1 / 60, 0, still)
      expect(orb.morphed()).toBeGreaterThan(0.95)
      orb.setMark(null)
      for (let i = 0; i < 60; i++) orb.step(1 / 60, 0, still)
      expect(orb.morphed()).toBeLessThan(0.05)
    }
  })
})
