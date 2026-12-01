import { pushPoint, type OrbPoints } from '@/components/assistant/orb'

/**
 * The orb's swarm (ticket #532, prototype C, Kevin's pick 2026-12-01): when the orb changes place
 * its points unspool from the rim facing the new place, ride a curl-noise current as fanned ribbons,
 * and spring into their own slots in the orb at the new place. Kept free of the canvas and React so
 * it can be tested as numbers; `flight-orb.tsx` draws it.
 *
 * Every point is in one of three states: bound (drawn at its slot in the orb at the destination,
 * springing in for a moment after it arrives), flying, or holding (still drawn in the orb it is
 * leaving, waiting for its turn to go). Sending the swarm back mid-flight reverses it from where each
 * point is: a held point is already home, a flying one turns round, an arrived one leaves again.
 * Nothing here runs under reduced motion: the page crossfades two orbs instead.
 *
 * Where flying every point costs too much (a phone), only `flyers` of them fly, spread evenly over
 * the sphere; the rest stay behind and crossfade, fading out of the orb being left and into the orb
 * at the destination as the flyers arrive, so the orb at rest keeps its full density.
 */

export interface Anchor {
  /** The orb's centre on screen, and its width, in CSS pixels. */
  x: number
  y: number
  size: number
}

const BOUND = 0
const FLYING = 1
const HOLDING = 2
// A point springs into its slot over this long after it arrives, then sits on it.
const SPRING_S = 0.7
const SETTLE_S = 1.2
// A point that stays behind starts fading across once the flyers are on their way, and takes this
// long, so the new orb fills in as they land.
const STAY_DELAY_S = 0.9
const STAY_FADE_S = 1.2

function fract(value: number): number {
  return value - Math.floor(value)
}

/** The current: velocity is the curl of a few travelling sines, so the flow never bunches up. */
function curl(x: number, y: number, t: number, out: [number, number]) {
  const a = 0.0062
  const b = 0.0091
  const c = 0.0047
  const s1 = Math.sin(a * x + t)
  const c1 = Math.cos(a * x + t)
  const s2 = Math.sin(b * y - 0.7 * t)
  const c2 = Math.cos(b * y - 0.7 * t)
  const c3 = Math.cos(c * (x + y) + 1.3 * t)
  const s4 = Math.sin(b * x - a * y + 0.4 * t)
  const dpx = a * c1 * c2 + 0.6 * c * c3 - 0.4 * b * s4
  const dpy = -b * s1 * s2 + 0.6 * c * c3 + 0.4 * a * s4
  out[0] = dpy
  out[1] = -dpx
}

export class OrbSwarm {
  readonly n: number
  /** Where each point is drawn now, and where it was a frame ago (its tail runs between). */
  readonly px: Float32Array
  readonly py: Float32Array
  readonly lx: Float32Array
  readonly ly: Float32Array
  readonly state: Uint8Array
  private readonly vx: Float32Array
  private readonly vy: Float32Array
  private readonly rel: Float32Array
  private readonly dur: Float32Array
  private readonly p0x: Float32Array
  private readonly p0y: Float32Array
  private readonly lat: Float32Array
  private readonly bindT: Float32Array
  private readonly prog: Float32Array
  private readonly hot: Float32Array
  private readonly bell: Float32Array
  private readonly rnd: Float32Array
  private readonly flow: [number, number] = [0, 0]
  // Which points fly (1) and which stay behind and crossfade (0); for those, how far across they
  // are (1: wholly in the orb at the destination) and when their fade may start.
  private readonly flies: Uint8Array
  private readonly mix: Float32Array
  private readonly mixAt: Float32Array
  private t = 0

  /** `count` points, of which `flyers` (all, by default) fly; the rest crossfade. */
  constructor(count: number, flyers = count) {
    this.n = count
    this.flies = new Uint8Array(count)
    const share = Math.min(1, Math.max(0, flyers / Math.max(1, count)))
    // Evenly over the sphere: the points run pole to pole, so every k-th of them is spread out.
    for (let i = 0; i < count; i++) this.flies[i] = Math.floor((i + 1) * share) > Math.floor(i * share) ? 1 : 0
    this.mix = new Float32Array(count).fill(1)
    this.mixAt = new Float32Array(count)
    const f = () => new Float32Array(count)
    this.px = f()
    this.py = f()
    this.lx = f()
    this.ly = f()
    this.vx = f()
    this.vy = f()
    this.rel = f()
    this.dur = f()
    this.p0x = f()
    this.p0y = f()
    this.lat = f()
    this.bindT = f().fill(-100)
    this.prog = f()
    this.hot = f()
    this.bell = f()
    this.rnd = f()
    this.state = new Uint8Array(count)
    for (let i = 0; i < count; i++) this.rnd[i] = fract(Math.sin(i * 91.7 + 3.1) * 24634.6345)
  }

  /** Sit every point on its slot in `at` (aligned: entry i is point i), as a still orb. */
  place(at: OrbPoints) {
    for (let i = 0; i < this.n; i++) {
      this.state[i] = BOUND
      this.bindT[i] = -100
      this.mix[i] = 1
      this.px[i] = this.lx[i] = at.x[i]
      this.py[i] = this.ly[i] = at.y[i]
    }
  }

  /** How many points fly (the rest crossfade). */
  flyers(): number {
    let n = 0
    for (let i = 0; i < this.n; i++) n += this.flies[i]
    return n
  }

  /** Whether any point is away from its slot: holding, flying, springing in or still fading across. */
  busy(): boolean {
    for (let i = 0; i < this.n; i++) {
      if (this.state[i] !== BOUND || this.t - this.bindT[i] < SETTLE_S || this.mix[i] < 1) return true
    }
    return false
  }

  /** How far across a point that stays behind is (1 for a flyer at rest; tests read this). */
  across(i: number): number {
    return this.mix[i]
  }

  /** How many points are in each state (tests read this). */
  counts(): { bound: number; flying: number; holding: number } {
    const out = { bound: 0, flying: 0, holding: 0 }
    for (let i = 0; i < this.n; i++) {
      const s = this.state[i]
      if (s === BOUND) out.bound++
      else if (s === FLYING) out.flying++
      else out.holding++
    }
    return out
  }

  /**
   * Send the swarm to `to`. A point at rest in the orb it leaves holds there and goes in turn, from
   * the rim facing `to` round to the far side; a point in the air (or just arrived) turns now, from
   * where it is. A point still waiting to leave the orb before is home again when `back` (`to` is
   * that orb: the move was undone); when `to` is a third place it sets off now, from where it is,
   * since the orb it waited in is no longer the one being left.
   */
  go(to: Anchor, back: boolean) {
    let cx = 0
    let cy = 0
    for (let i = 0; i < this.n; i++) {
      cx += this.px[i]
      cy += this.py[i]
    }
    cx /= this.n || 1
    cy /= this.n || 1
    const dist = Math.hypot(to.x - cx, to.y - cy)
    const toward = Math.atan2(to.y - cy, to.x - cx)
    const t = this.t
    for (let i = 0; i < this.n; i++) {
      if (!this.flies[i]) {
        // It stays behind: the orb it was fading into is now the one it fades out of. Mid-fade it
        // turns at once (to a third place its share in the first orb has nowhere to be drawn, and
        // goes); from rest it waits for the flyers to be on their way.
        const fading = this.mix[i] < 1
        this.mix[i] = back ? 1 - this.mix[i] : 0
        this.mixAt[i] = fading ? t : t + STAY_DELAY_S
        continue
      }
      const st = this.state[i]
      const around = Math.atan2(this.py[i] - cy, this.px[i] - cx) - toward
      const d = Math.abs(Math.atan2(Math.sin(around), Math.cos(around))) / Math.PI
      // Ribbons fan out sideways by where on the rim they left from.
      this.lat[i] = Math.sin(around) * Math.min(220, dist * 0.4) * (0.6 + 0.6 * this.rnd[i])
      this.dur[i] = Math.max(1.0, Math.min(1.6, dist / 520)) * (0.9 + 0.25 * this.rnd[i])
      if (st === HOLDING) {
        if (back) {
          // It never left: it is in the orb it is going back to.
          this.state[i] = BOUND
          this.bindT[i] = -100
        } else {
          this.state[i] = FLYING
          this.rel[i] = t
          this.vx[i] = 0
          this.vy[i] = 0
          this.p0x[i] = this.px[i]
          this.p0y[i] = this.py[i]
        }
        continue
      }
      const springing = st === BOUND && t - this.bindT[i] < SETTLE_S
      if (st === FLYING || springing) {
        // Turn round from here, keeping its speed: no jump.
        this.state[i] = FLYING
        this.rel[i] = t
        this.p0x[i] = this.px[i]
        this.p0y[i] = this.py[i]
      } else {
        this.state[i] = HOLDING
        this.rel[i] = t + d * 0.55 + this.rnd[i] * 0.08
      }
    }
  }

  /**
   * Advance `dt` seconds toward `slots` (the orb at the destination, aligned). `from` is the orb
   * being left, aligned, where held points are drawn; it is read only while a point holds.
   */
  step(dt: number, slots: OrbPoints, from: OrbPoints | null) {
    const d = Math.min(0.05, Math.max(0, dt))
    this.t += d
    const t = this.t
    const flow = this.flow
    for (let i = 0; i < this.n; i++) {
      this.lx[i] = this.px[i]
      this.ly[i] = this.py[i]
      if (!this.flies[i]) {
        // Never moves: its place is its slot at the destination, and it fades across.
        this.px[i] = this.lx[i] = slots.x[i]
        this.py[i] = this.ly[i] = slots.y[i]
        if (this.mix[i] < 1 && t >= this.mixAt[i]) this.mix[i] = Math.min(1, this.mix[i] + d / STAY_FADE_S)
        continue
      }
      let st = this.state[i]
      if (st === HOLDING) {
        if (from) {
          this.px[i] = from.x[i]
          this.py[i] = from.y[i]
        }
        if (t < this.rel[i]) {
          this.lx[i] = this.px[i]
          this.ly[i] = this.py[i]
          continue
        }
        st = this.state[i] = FLYING
        this.vx[i] = 0
        this.vy[i] = 0
        this.p0x[i] = this.lx[i] = this.px[i]
        this.p0y[i] = this.ly[i] = this.py[i]
      }
      const sx = slots.x[i]
      const sy = slots.y[i]
      if (st === BOUND) {
        const age = t - this.bindT[i]
        if (age >= SETTLE_S) {
          this.px[i] = sx
          this.py[i] = sy
        } else {
          // A spring that tightens as it goes, so arrival never snaps.
          const u = Math.min(1, age / SPRING_S)
          const k = 1 - Math.exp(-d * (6 + 40 * u * u))
          this.px[i] += (sx - this.px[i]) * k
          this.py[i] += (sy - this.py[i]) * k
        }
        continue
      }
      const u = Math.min(1, Math.max(0, (t - this.rel[i]) / this.dur[i]))
      const e = u * u * (3 - 2 * u)
      // The lead point glides from start to slot; the current pushes the point off it mid-flight.
      const bell = Math.sin(Math.PI * e)
      const tdx = sx - this.p0x[i]
      const tdy = sy - this.p0y[i]
      const tl = Math.hypot(tdx, tdy) || 1
      const gx = this.p0x[i] + tdx * e - (tdy / tl) * this.lat[i] * bell
      const gy = this.p0y[i] + tdy * e + (tdx / tl) * this.lat[i] * bell
      curl(this.px[i] * (1 + 0.15 * this.rnd[i]), this.py[i], t * 0.9, flow)
      const amp = 260000 * bell
      const k = 10 + 50 * e * e
      const damp = 2 * Math.sqrt(k) * (1 - 0.5 * bell)
      this.vx[i] += ((gx - this.px[i]) * k + flow[0] * amp - this.vx[i] * damp) * d
      this.vy[i] += ((gy - this.py[i]) * k + flow[1] * amp - this.vy[i] * damp) * d
      this.px[i] += this.vx[i] * d
      this.py[i] += this.vy[i] * d
      this.prog[i] = e
      this.bell[i] = bell
      const speed = Math.hypot(this.vx[i], this.vy[i])
      this.hot[i] = Math.min(1, (Math.min(1, 0.3 + speed / 700) * (0.3 + 0.7 * bell) + 0.15))
      const near = Math.hypot(sx - this.px[i], sy - this.py[i]) < 3
      if ((u >= 1 && near) || t - this.rel[i] > this.dur[i] + 0.6) {
        this.state[i] = BOUND
        this.bindT[i] = t
      }
    }
  }

  /**
   * The points to paint this frame, added to `out`: held ones as the orb they are leaving, flying
   * ones as glowing heads, bound ones as the orb at the destination. `fromDot` and `toDot` are the
   * two orbs' point sizes.
   */
  paint(out: OrbPoints, slots: OrbPoints, from: OrbPoints | null, fromDot: number, toDot: number) {
    const t = this.t
    for (let i = 0; i < this.n; i++) {
      const mix = this.mix[i]
      if (mix < 1) {
        // Staying behind, mid-fade: some of it in each orb.
        if (from) pushPoint(out, from.x[i], from.y[i], from.s[i], from.a[i] * (1 - mix), from.h[i])
        pushPoint(out, slots.x[i], slots.y[i], slots.s[i], slots.a[i] * mix, slots.h[i])
        continue
      }
      const st = this.state[i]
      if (st === HOLDING) {
        if (from) pushPoint(out, from.x[i], from.y[i], from.s[i], from.a[i], from.h[i])
        continue
      }
      if (st === FLYING) {
        const bell = this.bell[i]
        const s = (fromDot + (toDot - fromDot) * this.prog[i]) * 1.15 * (0.85 + 0.4 * this.rnd[i]) * (1 + 0.5 * bell)
        pushPoint(out, this.px[i], this.py[i], s, 0.7 + 0.25 * bell, this.hot[i])
        continue
      }
      const age = t - this.bindT[i]
      if (age >= SETTLE_S) {
        pushPoint(out, slots.x[i], slots.y[i], slots.s[i], slots.a[i], slots.h[i])
        continue
      }
      const u = Math.min(1, age / SPRING_S)
      const a = 0.85 + (slots.a[i] - 0.85) * u
      const h = this.hot[i] + (slots.h[i] - this.hot[i]) * u
      pushPoint(out, this.px[i], this.py[i], slots.s[i] * (1 + 0.25 * (1 - u)), a, h)
    }
  }
}
