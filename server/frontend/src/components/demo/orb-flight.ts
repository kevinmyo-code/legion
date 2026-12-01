import { useLayoutEffect, useRef, useState, type RefObject } from 'react'

import type { OrbSide } from '@/components/demo/scroll-story'

import type { Anchor } from './orb-swarm'

/**
 * Where the page's one orb is (Kevin, 2026-11-22: from the middle of the page to its side place in
 * one flow, never vanishing; ticket #532: as a swarm). There is one drawn orb on the page. At the top
 * it sits exactly over the stage's orb and scrolls with it; once the page has scrolled a little way
 * past the stage it changes place, to beside the sections at desk width or into the foot bar on a
 * phone, and its points fly there as a swarm (`orb-swarm.ts`, drawn by `flight-orb.tsx`). Scrolling
 * back sends it home, reversing from wherever each point is.
 *
 * What it costs per scroll: one passive listener schedules one animation frame, which moves the
 * orb's button (the tap target) to the current place. Every position it needs is measured on resize
 * only, so a frame reads no layout. Off under reduced motion: the page keeps the plain dock (the
 * caller does not mount this).
 */

export type Rest = 'side' | 'dock'
export type Place = 'stage' | 'rest'

/** Where the orb's two places are, in page and screen pixels; measured on resize. */
export interface FlightGeometry {
  /** The stage orb's centre in the page (document coordinates). */
  stageX: number
  stageY: number
  /** The stage orb's width. */
  size: number
  /** The rest place's centre on screen, and the orb's width there. */
  restX: number
  restY: number
  restSize: number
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

/** The orb at a place, on screen: the stage's scrolls with the page, the rest place stays put. */
export function placeAnchor(g: FlightGeometry, place: Place, scrollX: number, scrollY: number): Anchor {
  if (place === 'stage') return { x: g.stageX - scrollX, y: g.stageY - scrollY, size: g.size }
  return { x: g.restX, y: g.restY, size: g.restSize }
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
// How fast the rest place follows a change of side: about 0.8 s to settle, like the words' glide.
const SIDE_TAU_S = 0.16

/** What the drawing reads each frame: the place, and where both places are on screen now. */
export type FlightRead = () => { place: Place; stage: Anchor; rest: Anchor } | null

/**
 * Moves `flyer` (the orb's button, a fixed element as large as the stage orb) to the orb's place:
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
  const sideX = useRef<{ now: number; goal: number } | null>(null)
  const place = useRef<Place>('stage')
  const frame = useRef(0)
  const last = useRef(0)
  const [landed, setLanded] = useState(false)
  const read = useRef<FlightRead>(() => {
    const g = geometry.current
    if (!g) return null
    return {
      place: place.current,
      stage: placeAnchor(g, 'stage', window.scrollX, window.scrollY),
      rest: placeAnchor(g, 'rest', window.scrollX, window.scrollY),
    }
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
      let restX: number
      let restY: number
      let restSize: number
      if (rest === 'side') {
        const goal = sideRestX(side, window.innerWidth, rem())
        sideX.current = sideX.current ? { now: sideX.current.now, goal } : { now: goal, goal }
        restX = sideX.current.now
        restY = window.innerHeight / 2 - 2.5 * rem()
        restSize = SIDE_ORB_REM * rem()
      } else {
        const spot = slot.current?.getBoundingClientRect()
        restX = spot ? spot.left + spot.width / 2 : 40
        restY = spot ? spot.top + spot.height / 2 : window.innerHeight - 32
        restSize = spot?.width || 48
      }
      const stageBottom = (home.closest('section') ?? home).getBoundingClientRect().bottom + window.scrollY
      geometry.current = {
        stageX: box.left + window.scrollX + box.width / 2,
        stageY: box.top + window.scrollY + box.height / 2,
        size,
        restX,
        restY,
        restSize,
        travel: flightTravel(stageBottom, window.innerHeight),
      }
      fly.style.width = `${size}px`
      fly.style.height = `${size}px`
    }

    const paint = (now: number) => {
      frame.current = 0
      const g = geometry.current
      if (!g) return
      // The side's rest place eases to a new side; the frame loop runs only while it is moving.
      let moving = false
      if (rest === 'side' && sideX.current) {
        const dt = Math.min(0.05, Math.max(0, (now - (last.current || now)) / 1000))
        const s = sideX.current
        s.now += (s.goal - s.now) * (1 - Math.exp(-dt / SIDE_TAU_S))
        if (Math.abs(s.goal - s.now) < 0.5) s.now = s.goal
        else moving = true
        g.restX = s.now
      }
      last.current = now
      place.current = flightPlace(window.scrollY, g.travel, place.current)
      const at = placeAnchor(g, place.current, window.scrollX, window.scrollY)
      const scale = at.size / Math.max(1, g.size)
      fly.style.transform = `translate3d(${(at.x - g.size / 2).toFixed(1)}px, ${(at.y - g.size / 2).toFixed(1)}px, 0) scale(${scale.toFixed(4)})`
      setLanded(place.current === 'rest')
      if (moving) frame.current = requestAnimationFrame(paint)
      else last.current = 0
    }
    const schedule = () => {
      if (!frame.current) frame.current = requestAnimationFrame(paint)
    }

    measure()
    paint(performance.now())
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
    // A new side re-runs this: the measure keeps where the rest place is and sets where it goes,
    // and the first frame starts the glide there.
  }, [on, rest, stage, flyer, slot, side])
  return { landed: on && landed, read: read.current }
}
