import { useRef, useState, type KeyboardEvent, type Ref } from 'react'
import { flushSync } from 'react-dom'

import type { DemoPhone, DemoPhoneClip } from '@/api/demo'
import type { OrbSide } from '@/components/demo/scroll-story'

/**
 * "LEGION on the phone": one clip per capability, cut from one recording. ONE player (Kevin,
 * 2026-11-19: "each section should be a separate video, like the old clips"), full width of the
 * column at 16:9, because the clips are landscape (Kevin's ruling, 2026-11-22: no phone frame,
 * a full-width video). A wide player cannot sit beside the texts, so it no longer pins or follows the
 * scroll: under it sits one row of labelled tabs (a tablist), one per clip, and the chosen clip's
 * text. The row is directly below the player so a visitor never scrolls to switch (Kevin,
 * 2026-12-01).
 *
 * Nothing plays by itself. A clip with a `video` is a `<video>` with controls that loads nothing
 * until asked (`preload="none"`). It plays with sound when the visitor presses play, because the
 * clips are of a voice assistant (Kevin, 2026-11-04: the voice must be heard); captions are on. A
 * clip without one is a dark placeholder that says the recording is still to come. One player, so
 * two clips never play at once.
 */

/** A link the page may draw: same-site paths and http(s) only, never `javascript:`. */
export function safeHref(href: string | undefined): string | null {
  if (!href) return null
  const value = href.trim()
  if (value.startsWith('/') && !value.startsWith('//')) return value
  return /^https?:\/\//i.test(value) ? value : null
}

export function PhoneSection({ phone, side }: { phone: DemoPhone; side?: OrbSide }) {
  const { clips } = phone
  const [active, setActive] = useState(0)
  const player = useRef<HTMLVideoElement>(null)
  const tabs = useRef<(HTMLButtonElement | null)[]>([])

  if (clips.length === 0) return null
  const shown = Math.min(active, clips.length - 1)
  const fullTake = safeHref(phone.full_take)

  // A tap is the visitor asking: the clip goes into the player now (flushSync, so its source is
  // set while the tap still counts as one, which a phone's browser needs to play with sound).
  // The picker sits right under the player, so nothing scrolls: the page stays where it is.
  const select = (index: number, focus = false) => {
    flushSync(() => setActive(index))
    if (focus) tabs.current[index]?.focus({ preventScroll: true })
  }

  // A click (and so Enter or Space on a tab) plays; arrow keys only move, as in the WAI-ARIA
  // tabs pattern, so a visitor can skim the row without sound starting.
  const choose = (index: number) => {
    select(index)
    if (clips[index].video) void player.current?.play().catch(() => {})
  }

  // Left and Right move along the row (roving tabindex), Home and End jump to the ends. Up and
  // Down are not claimed: the row is horizontal and they scroll the page.
  const onKeyDown = (event: KeyboardEvent<HTMLButtonElement>, index: number) => {
    const last = clips.length - 1
    const next =
      event.key === 'ArrowRight' ? (index === last ? 0 : index + 1)
      : event.key === 'ArrowLeft' ? (index === 0 ? last : index - 1)
      : event.key === 'Home' ? 0
      : event.key === 'End' ? last
      : null
    if (next === null) return
    event.preventDefault()
    select(next, true)
  }

  return (
    <section id="phone" aria-labelledby="phone-title" className="rc-section" data-orb-side={side}>
      <h2 id="phone-title" className="rc-h2">
        {phone.title}
      </h2>
      {phone.intro && <p>{phone.intro}</p>}
      <div className="rc-scrolly">
        <figure className="rc-player-wrap">
          <div className="rc-player">
            {/* One player: a new source stops the last clip and loads nothing until asked. */}
            <Clip clip={clips[shown]} index={shown} videoRef={player} />
          </div>
        </figure>
        <div role="tablist" aria-label="Choose a clip" className="rc-clip-tabs">
          {clips.map((clip, index) => (
            <button
              key={`${index}-${clip.title}`}
              ref={(el) => {
                tabs.current[index] = el
              }}
              type="button"
              role="tab"
              id={`phone-tab-${index}`}
              aria-selected={index === shown}
              aria-controls="phone-panel"
              tabIndex={index === shown ? 0 : -1}
              className="rc-clip-tab"
              onClick={() => choose(index)}
              onKeyDown={(event) => onKeyDown(event, index)}
            >
              <span className="rc-clip-tab-n">{index + 1}</span>
              {clip.title}
            </button>
          ))}
        </div>
        <div role="tabpanel" id="phone-panel" aria-labelledby={`phone-tab-${shown}`} className="rc-step">
          <h3 className="rc-h3">{clips[shown].title}</h3>
          <p>{clips[shown].body}</p>
        </div>
      </div>
      {fullTake && (
        <p className="rc-access">
          The whole take, one recording: <a href={fullTake}>watch it end to end</a>.
        </p>
      )}
    </section>
  )
}

function Clip({ clip, index, videoRef }: { clip: DemoPhoneClip; index: number; videoRef?: Ref<HTMLVideoElement> }) {
  return (
    <div className="rc-clip">
      {clip.video ? (
        <video
          ref={videoRef}
          src={clip.video}
          poster={clip.poster}
          aria-label={clip.title}
          // The clips are hosted off-site (a storage bucket); the captions track needs CORS to load.
          crossOrigin="anonymous"
          playsInline
          controls
          preload="none"
        >
          {clip.captions && (
            <track key={clip.captions} kind="captions" src={clip.captions} srcLang="en" label="Captions" default />
          )}
        </video>
      ) : (
        <>
          <span className="rc-caps">Clip {index + 1}</span>
          <span className="rc-clip-title">{clip.title}</span>
          <span className="rc-clip-meta">Recording to come</span>
        </>
      )}
    </div>
  )
}
