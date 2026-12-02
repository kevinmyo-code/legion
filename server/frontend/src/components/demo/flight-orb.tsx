import { useEffect, useRef, type RefObject } from 'react'

import type { AudioLevels } from '@/assistant/audio'
import { OrbRenderer, orbPoints, paintPoints, type OrbMode } from '@/components/assistant/orb'
import type { OrbMark } from '@/components/assistant/orb-marks'
import { glyphTargets, readColours } from '@/components/assistant/voice-orb'

import { moveTo, ORB_POINTS, type FlightRead, type Leg } from './orb-flight'
import { OrbSwarm, type Anchor } from './orb-swarm'

/**
 * The /try page's one orb (tickets #532, #546). It reads where the orb is from `read` (`useOrbFlight`)
 * every frame; whenever its spot changes its points fly there as a swarm, leaving tails that fade from
 * the glow colour at the head to the ink.
 *
 * What it costs: at rest the canvas is only the orb's square, moved by a transform, as the old
 * flying orb was. In flight it grows to the whole screen at one device pixel per CSS pixel, and the
 * tails live in a buffer the page never sees: each frame fades that buffer a step and adds one short
 * stroke per flying point, instead of re-stroking every tail. Colours come from `colourFrom` (the
 * orb's button), so a mood restyles it as it does the button.
 */

// The stage orb's dots are 1.7 px; the orb elsewhere keeps the stage's look, scaled to its size.
const DOT_PX = 1.7
// Tails: how long a stroke takes to fade to a fifth, and to turn from the glow colour to the ink.
const TAIL_FADE_S = 0.12
const TAIL_FADE_TO = 0.2
const TAIL_INK_TO = 0.13
// The tails fade out this long after the last point lands, then the buffer is wiped.
const TAIL_AFTER_S = 0.5
// Device pixels per CSS pixel, capped: a phone's 3x screen costs more than its dots gain.
const MAX_RATIO = 2
const FLIGHT_RATIO = 1

export function FlightOrb({
  mode,
  levels,
  mark,
  read,
  colourFrom,
  flyers,
}: {
  mode: OrbMode
  levels: () => AudioLevels
  mark: OrbMark | null
  read: FlightRead
  colourFrom: RefObject<HTMLElement | null>
  /** How many of its points fly when it changes place; the rest crossfade (`orb-swarm.ts`). */
  flyers: number
}) {
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const rendererRef = useRef<OrbRenderer | null>(null)
  const modeRef = useRef(mode)
  const levelsRef = useRef(levels)
  const markRef = useRef(mark)
  const readRef = useRef(read)
  useEffect(() => {
    modeRef.current = mode
    rendererRef.current?.setMode(mode)
  }, [mode])
  useEffect(() => {
    levelsRef.current = levels
    readRef.current = read
  }, [levels, read])
  useEffect(() => {
    markRef.current = mark
    const renderer = rendererRef.current
    if (renderer) renderer.setMark(mark ? glyphTargets(mark, renderer.size()) : null)
  }, [mark])

  useEffect(() => {
    const canvas = canvasRef.current
    const ctx = canvas?.getContext('2d')
    if (!canvas || !ctx) return
    const trail = document.createElement('canvas')
    const tctx = trail.getContext('2d')
    const renderer = (rendererRef.current ??= new OrbRenderer(ORB_POINTS))
    renderer.setMode(modeRef.current)
    if (markRef.current) renderer.setMark(glyphTargets(markRef.current, renderer.size()))
    const swarm = new OrbSwarm(renderer.size(), flyers)
    const to = orbPoints(renderer.size())
    const from = orbPoints(renderer.size())
    // Two per point: one that stays behind is drawn in both orbs while it fades across.
    const paint = orbPoints(renderer.size() * 2)

    let leg: Leg | null = null
    let colours = readColours(colourFrom.current ?? canvas)
    let coloursAt = 0
    // The canvas covers `box` (CSS pixels on screen) at `box.ratio` device pixels per CSS pixel.
    const box = { x: 0, y: 0, w: 0, h: 0, ratio: 0 }
    let tailLeft = 0
    let tailsDrawn = false
    const reach: Reach = { x0: 0, y0: 0, x1: 0, y1: 0, empty: true }
    let frame = 0
    let last = performance.now()

    const dotOf = (at: Anchor, stage: Anchor) => (DOT_PX * at.size) / Math.max(1, stage.size)
    const cover = (x: number, y: number, w: number, h: number, ratio: number) => {
      if (w !== box.w || h !== box.h || ratio !== box.ratio) {
        canvas.width = Math.max(1, Math.round(w * ratio))
        canvas.height = Math.max(1, Math.round(h * ratio))
        canvas.style.width = `${w}px`
        canvas.style.height = `${h}px`
        box.w = w
        box.h = h
        box.ratio = ratio
      }
      if (x !== box.x || y !== box.y) {
        canvas.style.transform = `translate3d(${x}px, ${y}px, 0)`
        box.x = x
        box.y = y
      }
    }

    const tick = (now: number) => {
      frame = requestAnimationFrame(tick)
      if (document.hidden) {
        last = now
        return
      }
      const dt = Math.min(0.05, Math.max(0, (now - last) / 1000))
      last = now
      const where = readRef.current()
      if (!where) return
      if (now - coloursAt > 250) {
        colours = readColours(colourFrom.current ?? canvas)
        coloursAt = now
      }

      const m = modeRef.current
      const level = levelsRef.current()
      renderer.step(dt, m === 'speaking' ? level.output : m === 'listening' ? level.input : 0, false)

      // Any change of spot is a flight: from the spot being left to the new one.
      const move = moveTo(leg, where.spot)
      leg = move.leg
      const stage = where.at('stage')
      const dest = where.at(leg.to)
      const src = where.at(leg.from)
      to.n = 0
      renderer.layout(to, dest.x, dest.y, dest.size, dotOf(dest, stage), true)
      if (move.first) swarm.place(to)
      else if (move.go) swarm.go(dest, move.go.back)
      // Where it is going, for a browser run to read.
      if (canvas.dataset.spot !== leg.to) canvas.dataset.spot = leg.to

      const busy = swarm.busy()
      from.n = 0
      if (busy) renderer.layout(from, src.x, src.y, src.size, dotOf(src, stage), true)
      swarm.step(dt, to, busy ? from : null)
      paint.n = 0
      swarm.paint(paint, to, busy ? from : null, dotOf(src, stage), dotOf(dest, stage))

      if (busy) tailLeft = TAIL_AFTER_S
      else tailLeft = Math.max(0, tailLeft - dt)
      const inFlight = busy || tailLeft > 0
      const view = document.documentElement
      if (inFlight) {
        // In flight: the whole screen, at one device pixel per CSS pixel (a full-screen layer at
        // 2x or 3x cost more to composite than the dots gain; measured, ticket #532).
        cover(0, 0, view.clientWidth, view.clientHeight, FLIGHT_RATIO)
      } else {
        // At rest: only the orb's own square, sharp.
        const side = Math.ceil(dest.size)
        cover(Math.round(dest.x - side / 2), Math.round(dest.y - side / 2), side, side, Math.min(MAX_RATIO, window.devicePixelRatio || 1))
      }
      ctx.setTransform(box.ratio, 0, 0, box.ratio, -box.x * box.ratio, -box.y * box.ratio)
      ctx.clearRect(box.x, box.y, box.w, box.h)
      if (tctx && inFlight) {
        if (trail.width !== box.w || trail.height !== box.h) {
          trail.width = box.w
          trail.height = box.h
          reach.empty = true
        }
        drawTails(tctx, swarm, dt, reach, colours.ink, colours.accent)
        // A point may swing off screen: only the part of its reach on the buffer is copied.
        const x0 = Math.max(0, reach.x0)
        const y0 = Math.max(0, reach.y0)
        const w = Math.min(box.w, reach.x1) - x0
        const h = Math.min(box.h, reach.y1) - y0
        if (!reach.empty && w > 0 && h > 0) ctx.drawImage(trail, x0, y0, w, h, x0, y0, w, h)
        tailsDrawn = true
      } else if (tctx && tailsDrawn) {
        // Faded is not empty: a low alpha never quite reaches 0, so wipe what is left.
        tctx.clearRect(0, 0, trail.width, trail.height)
        reach.empty = true
        tailsDrawn = false
      }
      paintPoints(ctx, paint, colours)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
    // The point count is fixed for the orb's life: a new renderer would restart the motion.
  }, [colourFrom])

  return <canvas ref={canvasRef} aria-hidden="true" data-chat="orb-canvas" data-points={ORB_POINTS} data-flyers={flyers} className="rc-swarm" />
}

/** Where the tails have been drawn since the buffer was last wiped, in CSS pixels. */
interface Reach {
  x0: number
  y0: number
  x1: number
  y1: number
  empty: boolean
}

/**
 * One frame of the tails: fade what is there, age it toward the ink, add each flying head's step.
 * Only the stretch of screen the tails have reached is touched: the buffer is the screen's size, the
 * swarm's path a part of it.
 */
function drawTails(tctx: CanvasRenderingContext2D, swarm: OrbSwarm, dt: number, reach: Reach, ink: readonly number[], accent: readonly number[]) {
  const step = dt / TAIL_FADE_S
  if (!reach.empty) {
    const w = reach.x1 - reach.x0
    const h = reach.y1 - reach.y0
    tctx.globalCompositeOperation = 'destination-out'
    tctx.fillStyle = `rgba(0,0,0,${(1 - Math.pow(TAIL_FADE_TO, step)).toFixed(3)})`
    tctx.fillRect(reach.x0, reach.y0, w, h)
    tctx.globalCompositeOperation = 'source-atop'
    tctx.fillStyle = `rgba(${ink[0]},${ink[1]},${ink[2]},${(1 - Math.pow(TAIL_INK_TO, step)).toFixed(3)})`
    tctx.fillRect(reach.x0, reach.y0, w, h)
  }
  tctx.globalCompositeOperation = 'source-over'
  tctx.strokeStyle = `rgba(${accent[0]},${accent[1]},${accent[2]},0.5)`
  tctx.lineWidth = 1.6
  tctx.lineCap = 'round'
  tctx.beginPath()
  let x0 = Infinity
  let y0 = Infinity
  let x1 = -Infinity
  let y1 = -Infinity
  for (let i = 0; i < swarm.n; i++) {
    if (swarm.state[i] !== 1) continue
    const ax = swarm.lx[i]
    const ay = swarm.ly[i]
    const bx = swarm.px[i]
    const by = swarm.py[i]
    tctx.moveTo(ax, ay)
    tctx.lineTo(bx, by)
    x0 = Math.min(x0, ax, bx)
    y0 = Math.min(y0, ay, by)
    x1 = Math.max(x1, ax, bx)
    y1 = Math.max(y1, ay, by)
  }
  tctx.stroke()
  if (x0 === Infinity) return
  // Round outward, with room for the stroke's width and its round caps.
  const pad = 2
  if (reach.empty) {
    reach.x0 = Math.floor(x0 - pad)
    reach.y0 = Math.floor(y0 - pad)
    reach.x1 = Math.ceil(x1 + pad)
    reach.y1 = Math.ceil(y1 + pad)
    reach.empty = false
    return
  }
  reach.x0 = Math.min(reach.x0, Math.floor(x0 - pad))
  reach.y0 = Math.min(reach.y0, Math.floor(y0 - pad))
  reach.x1 = Math.max(reach.x1, Math.ceil(x1 + pad))
  reach.y1 = Math.max(reach.y1, Math.ceil(y1 + pad))
}
