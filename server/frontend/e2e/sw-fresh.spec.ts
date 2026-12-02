import { execSync } from 'node:child_process'
import { cpSync, mkdtempSync, readFileSync, readdirSync, renameSync, writeFileSync } from 'node:fs'
import { createServer, type Server } from 'node:http'
import { tmpdir } from 'node:os'
import path from 'node:path'

import { expect, test } from '@playwright/test'

/**
 * A deploy reaches a returning browser on its next load (#548).
 *
 *     npx playwright test -c playwright.sw-fresh.config.ts
 *
 * Builds the real bundle once (build A), derives build B from it the way a deploy
 * differs (the entry bundle renamed and marked, `index.html` and the worker's
 * precache list pointing at it), and serves whichever the test says, with the
 * shell sent `no-store` as `web.views.spa_index` does. Then: visit on A, "deploy"
 * B, reload, and the page must be running B; and with the network cut, the shell
 * must still open from the precache (the phone PWA's offline behaviour).
 */
test.use({ serviceWorkers: 'allow', channel: 'chromium' })

const BASE = 'http://127.0.0.1:4691'
let root = ''
let server: Server
let current: 'a' | 'b' = 'a'
let entryA = ''
let entryB = ''

const TYPES: Record<string, string> = {
  '.html': 'text/html',
  '.js': 'text/javascript',
  '.css': 'text/css',
  '.png': 'image/png',
  '.webmanifest': 'application/manifest+json',
}

test.beforeAll(() => {
  root = mkdtempSync(path.join(tmpdir(), 'sw-fresh-'))
  const a = path.join(root, 'a')
  execSync(`npx vite build --outDir "${a}" --emptyOutDir`, { stdio: 'inherit' })
  const b = path.join(root, 'b')
  cpSync(a, b, { recursive: true })

  const html = readFileSync(path.join(a, 'index.html'), 'utf8')
  entryA = /\/assets\/(index-[^"']+\.js)/.exec(html)![1]
  entryB = entryA.replace('index-', 'index-DEPLOYB')
  renameSync(path.join(b, 'assets', entryA), path.join(b, 'assets', entryB))
  const body = readFileSync(path.join(b, 'assets', entryB), 'utf8')
  writeFileSync(path.join(b, 'assets', entryB), `${body}\nwindow.__build='b';\n`)
  for (const file of ['index.html', 'sw.js']) {
    const p = path.join(b, file)
    writeFileSync(p, readFileSync(p, 'utf8').split(entryA).join(entryB))
  }
  expect(readdirSync(path.join(b, 'assets'))).toContain(entryB)

  server = createServer((req, res) => {
    const dir = path.join(root, current)
    const pathname = new URL(req.url ?? '/', BASE).pathname
    const file = path.join(dir, pathname.startsWith('/api/') ? '__none' : pathname)
    let data: Buffer
    let type: string
    try {
      if (pathname === '/' || !path.extname(pathname)) throw new Error('shell')
      data = readFileSync(file)
      type = TYPES[path.extname(file)] ?? 'application/octet-stream'
    } catch {
      if (pathname.startsWith('/api/')) {
        res.writeHead(401, { 'content-type': 'application/json' }).end('{}')
        return
      }
      data = readFileSync(path.join(dir, 'index.html'))
      type = 'text/html'
    }
    const shell = type === 'text/html'
    res
      .writeHead(200, { 'content-type': type, 'cache-control': shell ? 'no-store' : 'max-age=60' })
      .end(data)
  })
  return new Promise<void>((resolve) => server.listen(4691, '127.0.0.1', resolve))
})

test.afterAll(() => {
  server.close()
})

const runningEntry = (page: import('@playwright/test').Page) =>
  page.evaluate(() => {
    const script = Array.from(document.scripts).find((s) => /\/assets\/index-/.test(s.src))
    return script ? new URL(script.src).pathname.replace('/assets/', '') : null
  })

test('a returning browser runs the new deploy on its next load, and still opens offline', async ({
  page,
  context,
}) => {
  current = 'a'
  await page.goto(`${BASE}/try`)
  expect(await runningEntry(page)).toBe(entryA)
  await expect
    .poll(() => page.evaluate(async () => (await navigator.serviceWorker.ready).active?.state))
    .toBe('activated')
  // The page is controlled from the next load; make that load part of build A's life.
  await page.reload()
  expect(await runningEntry(page)).toBe(entryA)

  current = 'b' // the deploy
  await page.reload()
  // The shell came from the network, so the new bundle is what loaded on this very navigation.
  expect(await runningEntry(page)).toBe(entryB)
  expect(await page.evaluate(() => (window as unknown as { __build?: string }).__build)).toBe('b')

  // Offline: the precached shell answers (the installed phone app opens with no signal).
  await expect
    .poll(() => page.evaluate(async () => (await navigator.serviceWorker.ready).active?.state))
    .toBe('activated')
  await page.waitForTimeout(1500)
  await context.setOffline(true)
  await page.reload()
  expect(await page.title()).not.toBe('')
  expect(await page.locator('#root').count()).toBe(1)
  await context.setOffline(false)
})
