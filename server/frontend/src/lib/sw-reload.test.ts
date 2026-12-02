import { describe, expect, it, vi } from 'vitest'

import {
  holdReload,
  makeControllerChangeHandler,
  pageIsBusy,
  reloadIsHeld,
  startUpdateChecks,
  UPDATE_CHECK_MS,
  whenReloadReleased,
  type ReloadDeps,
} from './sw-reload'

function deps(over: Partial<ReloadDeps> = {}) {
  let hiddenRun: (() => void) | null = null
  const d: ReloadDeps = {
    hadController: true,
    isBusy: () => false,
    isHidden: () => false,
    isHeld: () => false,
    reload: vi.fn(),
    onReleased: () => undefined,
    onHidden: (run) => {
      hiddenRun = run
    },
    ...over,
  }
  return { d, fireHidden: () => hiddenRun?.() }
}

describe('reload when a new deploy takes over', () => {
  it('reloads once when an old worker is replaced and the page is idle', () => {
    const { d } = deps()
    const handler = makeControllerChangeHandler(d)
    handler()
    handler()
    expect(d.reload).toHaveBeenCalledTimes(1)
  })

  it('never reloads on the first install, when nothing controlled the page', () => {
    const { d } = deps({ hadController: false })
    makeControllerChangeHandler(d)()
    expect(d.reload).not.toHaveBeenCalled()
  })

  it('reloads on a later deploy within a first-visit page life', () => {
    const { d } = deps({ hadController: false })
    const handler = makeControllerChangeHandler(d)
    handler()
    expect(d.reload).not.toHaveBeenCalled()
    handler()
    expect(d.reload).toHaveBeenCalledTimes(1)
  })

  it('waits for the page to be hidden while someone is mid-edit', () => {
    const { d, fireHidden } = deps({ isBusy: () => true })
    makeControllerChangeHandler(d)()
    expect(d.reload).not.toHaveBeenCalled()
    fireHidden()
    expect(d.reload).toHaveBeenCalledTimes(1)
  })

  it('reloads straight away when the page is already hidden, busy or not', () => {
    const { d } = deps({ isBusy: () => true, isHidden: () => true })
    makeControllerChangeHandler(d)()
    expect(d.reload).toHaveBeenCalledTimes(1)
  })
})

describe('a live voice session holds the reload', () => {
  it('waits while held, even in a hidden tab, then reloads once on release', () => {
    let release: (() => void) | null = null
    let held = true
    const { d } = deps({
      isHidden: () => true,
      isHeld: () => held,
      onReleased: (run) => {
        release = run
      },
    })
    makeControllerChangeHandler(d)()
    expect(d.reload).not.toHaveBeenCalled()
    held = false
    release!()
    expect(d.reload).toHaveBeenCalledTimes(1)
  })

  it('holdReload releases its waiters only when the last hold lets go', () => {
    const a = holdReload()
    const b = holdReload()
    const run = vi.fn()
    expect(reloadIsHeld()).toBe(true)
    whenReloadReleased(run)
    a()
    a()
    expect(run).not.toHaveBeenCalled()
    b()
    expect(run).toHaveBeenCalledTimes(1)
    expect(reloadIsHeld()).toBe(false)
  })
})

describe('update checks for a page left open', () => {
  function checks(visible = true) {
    const update = vi.fn().mockResolvedValue(undefined)
    let onVisible: () => void = () => undefined
    let tick: () => void = () => undefined
    let period = 0
    startUpdateChecks({
      ready: Promise.resolve({ update }),
      isVisible: () => visible,
      onVisible: (run) => {
        onVisible = run
      },
      every: (run, ms) => {
        tick = run
        period = ms
      },
    })
    return { update, onVisible: () => onVisible(), tick: () => tick(), period: () => period }
  }

  it('asks for a new worker when the page returns to the front and on the timer', async () => {
    const c = checks()
    c.onVisible()
    c.tick()
    await Promise.resolve()
    await Promise.resolve()
    expect(c.update).toHaveBeenCalledTimes(2)
    expect(c.period()).toBe(UPDATE_CHECK_MS)
  })

  it('does not check while the page is hidden', async () => {
    const c = checks(false)
    c.tick()
    await Promise.resolve()
    await Promise.resolve()
    expect(c.update).not.toHaveBeenCalled()
  })

  it('swallows an offline failure', async () => {
    const update = vi.fn().mockRejectedValue(new Error('offline'))
    let tick: () => void = () => undefined
    startUpdateChecks({
      ready: Promise.resolve({ update }),
      isVisible: () => true,
      onVisible: () => undefined,
      every: (run) => {
        tick = run
      },
    })
    tick()
    await Promise.resolve()
    await Promise.resolve()
    expect(update).toHaveBeenCalledTimes(1)
  })
})

describe('pageIsBusy', () => {
  it('is busy with an open dialog', () => {
    document.body.innerHTML = '<div role="dialog"></div>'
    expect(pageIsBusy()).toBe(true)
  })

  it('is busy with focus in a field', () => {
    document.body.innerHTML = '<input id="t" />'
    ;(document.getElementById('t') as HTMLInputElement).focus()
    expect(pageIsBusy()).toBe(true)
  })

  it('is idle on a plain page', () => {
    document.body.innerHTML = '<button id="b">Go</button>'
    ;(document.getElementById('b') as HTMLButtonElement).focus()
    expect(pageIsBusy()).toBe(false)
  })
})
