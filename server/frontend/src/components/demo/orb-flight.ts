import { useLayoutEffect, useRef, useState, type RefObject } from 'react'

import type { OrbSide } from '@/components/demo/scroll-story'

import type { Anchor } from './orb-swarm'

/**
 * Where the page's one orb is (Kevin, 2026-11-22: from the middle of the page to its side place in
 * one flow, never vanishing; ticket #532: as a swarm; ticket #546: on every move). There is one
 * drawn orb on the page. At the top it sits exactly over the stage's orb and scrolls with it; once
 * the page has scrolled a little way past the stage it changes place, to beside the sections at
 * desk width or into the foot bar on a phone. Beside the sections it changes side as each section
 * crosses the middle of the screen. Every change of place is a `Spot`, and the drawing flies the
 * points between the two spots as a swarm (`orb-swarm.ts`, drawn by `flight-orb.tsx`); a change
 * back before they land reverses them from wherever each point is.
 *
 * What it costs per scroll: one passive listener schedules one animation frame, which moves the
 * orb's button (the tap target) to the current spot. Every position it needs is measured on resize
 * only, so a frame reads no layout. Off under reduced motion: the page keeps the plain dock (the
 * caller does not mount this).
 */

export type Rest = 'side' | 'dock'
export type Place = 'stage' | 'rest'
/** Every place the orb can be: over the stage orb, beside the sections on either side, the foot bar. */
export type Spot = 'stage' | 'side-left' | 'side-right' | 'dock'

/** Where the orb's places are, in page and screen pixels; measured on resize. */
export interface FlightGeometry {
  /** The stage orb's centre in the page (document coordinates). */
  stageX: number
  stageY: number
  /** The stage orb's width. */
  size: number
  /** Beside the sections: the centre on either side, the height, the width there. */
  sideLeftX: number
  sideRightX: number
  sideY: number
  sideSize: number
  /** The foot bar's orb slot on screen, and its width. */
  dockX: number
  dockY: number
  dockSize: number
  /** How many pixels of scroll take the stage away. */
  travel: number
}

// It leaves once the page has scrolled 30% of the way the stage takes to leave (the stage orb still
// mostly on screen, so the points are seen to go), and comes back under 20%: the gap keeps a page
// resting on the line from sending the swarm to and fro.
const LEAVE_AT = 0.3
const RETURN_AT = 0.2

/** The orb's place at a scroll position, given the place it is in now. */
export function flightPlace(scrollY: number, travel: number, now: Place): Place {
  const progress = scrollY / Math.max(1, travel)
  if (now === 'stage') return progress >= LEAVE_AT ? 'rest' : 'stage'
  return progress < RETURN_AT ? 'stage' : 'rest'
}

/** The spot for a place: at rest, the foot bar or the side of the section in view. */
export function spotOf(place: Place, rest: Rest, side: OrbSide): Spot {
  if (place === 'stage') return 'stage'
  if (rest === 'dock') return 'dock'
  return side === 'left' ? 'side-left' : 'side-right'
}

/** The orb at a spot, on screen: the stage's scrolls with the page, the others stay put. */
export function spotAnchor(g: FlightGeometry, spot: Spot, scrollX: number, scrollY: number): Anchor {
  switch (spot) {
    case 'stage':
      return { x: g.stageX - scrollX, y: g.stageY - scrollY, size: g.size }
    case 'side-left':
      return { x: g.sideLeftX, y: g.sideY, size: g.sideSize }
    case 'side-right':
      return { x: g.sideRightX, y: g.sideY, size: g.sideSize }
    case 'dock':
      return { x: g.dockX, y: g.dockY, size: g.dockSize }
  }
}

/** The flight under way, or the last one: from the spot being left to the spot it is going to. */
export interface Leg {
  from: Spot
  to: Spot
}

/**
 * The orb is now at `spot`: whether that starts a flight, and the leg after. The first spot is
 * where it simply is (`first`); a new spot sends it from the spot it was going to, and going back
 * to the spot it was leaving is a reversal (`back`), which the swarm undoes from where each point is.
 */
export function moveTo(leg: Leg | null, spot: Spot): { leg: Leg; first: boolean; go: { back: boolean } | null } {
  if (!leg) return { leg: { from: spot, to: spot }, first: true, go: null }
  if (spot === leg.to) return { leg, first: false, go: null }
  return { leg: { from: leg.to, to: spot }, first: false, go: { back: spot === leg.from } }
}

/** How many points the orb has, everywhere: the stage's density. */
export const ORB_POINTS = 1500

/**
 * How many of them fly when the orb changes place; the rest crossfade (`orb-swarm.ts`). All of them
 * at desk width; under 900 px (a phone, whose CPU is a fraction of a desk's) 700, which held 56 fps
 * in flight on a phone emulated at a quarter speed where all 1500 managed 22 (ticket #532).
 */
export function flyingPoints(viewportWidth: number): number {
  return viewportWidth >= 900 ? ORB_POINTS : 700
}

/** The side rest place's centre: in the 12rem column the sections keep beside them. */
export function sideRestX(side: OrbSide, viewportWidth: number, rem: number): number {
  return side === 'left' ? 7.5 * rem : viewportWidth - 8 * rem
}

/**
 * How far the stage scrolls before it has left the upper part of the screen; never under 360 px.
 * The orb leaves at a share of it (`flightPlace`).
 */
export function flightTravel(stageBottom: number, viewportHeight: number): number {
  return Math.max(360, stageBottom - viewportHeight * 0.4)
}

const SIDE_ORB_REM = 10

/** What the drawing reads each frame: the spot the orb is at, and where any spot is on screen now. */
export type FlightRead = () => { spot: Spot; at: (spot: Spot) => Anchor } | null

/**
 * Moves `flyer` (the orb's button, a fixed element as large as the stage orb) to the orb's spot:
 * over the stage orb `stage`, or at its rest place. `slot` is the foot bar's empty orb slot (the
 * `dock` rest). Returns whether the orb is at rest (its words, chips and foot bar show then, and it
 * is the page's orb for the keyboard; the points may still be on their way) and `read` for the
 * drawing.
 */
export function useOrbFlight({
  on,
  rest,
  side,
  stage,
  flyer,
  slot,
}: {
  on: boolean
  rest: Rest
  side: OrbSide
  stage: RefObject<HTMLElement | null>
  flyer: RefObject<HTMLElement | null>
  slot: RefObject<HTMLElement | null>
}): { landed: boolean; read: FlightRead } {
  const geometry = useRef<FlightGeometry | null>(null)
  const place = useRef<Place>('stage')
  const spot = useRef<Spot>('stage')
  const frame = useRef(0)
  const [landed, setLanded] = useState(false)
  const read = useRef<FlightRead>(() => {
    const g = geometry.current
    if (!g) return null
    const x = window.scrollX
    const y = window.scrollY
    return { spot: spot.current, at: (s: Spot) => spotAnchor(g, s, x, y) }
  })

  useLayoutEffect(() => {
    if (!on) return
    const fly = flyer.current
    const home = stage.current
    if (!fly || !home) return
    const rem = () => parseFloat(getComputedStyle(document.documentElement).fontSize) || 16

    const measure = () => {
      const box = home.getBoundingClientRect()
      const size = box.width || 1
      const r = rem()
      const dock = rest === 'dock' ? slot.current?.getBoundingClientRect() : undefined
      const stageBottom = (home.closest('section') ?? home).getBoundingClientRect().bottom + window.scrollY
      geometry.current = {
        stageX: box.left + window.scrollX + box.width / 2,
        stageY: box.top + window.scrollY + box.height / 2,
        size,
        sideLeftX: sideRestX('left', window.innerWidth, r),
        sideRightX: sideRestX('right', window.innerWidth, r),
        sideY: window.innerHeight / 2 - 2.5 * r,
        sideSize: SIDE_ORB_REM * r,
        dockX: dock ? dock.left + dock.width / 2 : 40,
        dockY: dock ? dock.top + dock.height / 2 : window.innerHeight - 32,
        dockSize: dock?.width || 48,
        travel: flightTravel(stageBottom, window.innerHeight),
      }
      fly.style.width = `${size}px`
      fly.style.height = `${size}px`
    }

    const paint = () => {
      frame.current = 0
      const g = geometry.current
      if (!g) return
      place.current = flightPlace(window.scrollY, g.travel, place.current)
      // A new side is a new spot at once: the points fly there, and the button is there to tap.
      spot.current = spotOf(place.current, rest, side)
      const at = spotAnchor(g, spot.current, window.scrollX, window.scrollY)
      const scale = at.size / Math.max(1, g.size)
      fly.style.transform = `translate3d(${(at.x - g.size / 2).toFixed(1)}px, ${(at.y - g.size / 2).toFixed(1)}px, 0) scale(${scale.toFixed(4)})`
      setLanded(place.current === 'rest')
    }
    const schedule = () => {
      if (!frame.current) frame.current = requestAnimationFrame(paint)
    }

    measure()
    paint()
    const remeasure = () => {
      measure()
      schedule()
    }
    window.addEventListener('scroll', schedule, { passive: true })
    window.addEventListener('resize', remeasure)
    // The page under the stage grows as content arrives; the stage itself may reflow (fonts).
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(remeasure)
    observer?.observe(document.body)
    observer?.observe(home)
    return () => {
      window.removeEventListener('scroll', schedule)
      window.removeEventListener('resize', remeasure)
      observer?.disconnect()
      cancelAnimationFrame(frame.current)
      frame.current = 0
    }
    // A new side or rest re-runs this, and its first paint moves the orb to its new spot.
  }, [on, rest, stage, flyer, slot, side])
  return { landed: on && landed, read: read.current }
}
