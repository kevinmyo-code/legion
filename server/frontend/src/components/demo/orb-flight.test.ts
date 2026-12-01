import { describe, expect, test } from 'vitest'

import { markTargets, OrbRenderer } from '@/components/assistant/orb'

import { flightPlace, flightTravel, flyingPoints, ORB_POINTS, placeAnchor, sideRestX, type FlightGeometry, type Place } from './orb-flight'

/**
 * Where the orb is, as numbers (Kevin, 2026-11-22: one orb from the middle of the page to its side
 * place, never vanishing; ticket #532: it changes place at a scroll threshold and its points fly).
 * The browser check measures the flight on screen; these pin the places and the threshold.
 */

// A 1440 x 900 desk at 16 px to the rem: the stage orb 240 px wide, its centre 300 px down.
const DESK: FlightGeometry = { stageX: 720, stageY: 300, size: 240, restX: 1440 - 128, restY: 450 - 40, restSize: 160, travel: 500 }

describe('the places', () => {
  test('at the stage it sits exactly on the stage orb, at its size, and scrolls with it', () => {
    expect(placeAnchor(DESK, 'stage', 0, 0)).toEqual({ x: 720, y: 300, size: 240 })
    expect(placeAnchor(DESK, 'stage', 0, 120)).toEqual({ x: 720, y: 180, size: 240 })
  })

  test('at rest it is 10rem wide in its place, wherever the page is', () => {
    for (const y of [0, 500, 5000]) expect(placeAnchor(DESK, 'rest', 0, y)).toEqual({ x: DESK.restX, y: DESK.restY, size: 160 })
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
