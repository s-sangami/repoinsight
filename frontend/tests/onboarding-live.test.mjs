import { test, before, after, afterEach, mock } from 'node:test'
import assert from 'node:assert/strict'
import { JSDOM } from 'jsdom'
import React from 'react'
import { MemoryRouter } from 'react-router-dom'
import { createServer } from 'vite'

// The real hook and page, with only the API client replaced by a scripted stub.
let vite, dom, ui, Onboarding, useOnboarding
let calls = []
let reply

const stubClient = {
  name: 'stub-api-client',
  enforce: 'pre',
  resolveId(source) {
    if (source === './client' || source === '../api/client') return '\0stub-client'
  },
  load(id) {
    if (id === '\0stub-client') {
      return 'export const USE_MOCK = false\n' +
        'export const getOnboarding = (...args) => globalThis.__getOnboarding(...args)'
    }
  },
}

before(async () => {
  dom = new JSDOM('<!doctype html><html><body></body></html>', { url: 'http://localhost:5173' })
  globalThis.window = dom.window
  globalThis.document = dom.window.document
  globalThis.sessionStorage = dom.window.sessionStorage
  globalThis.HTMLElement = dom.window.HTMLElement
  globalThis.IS_REACT_ACT_ENVIRONMENT = true
  globalThis.__getOnboarding = async (owner, repo, options) => {
    calls.push({ owner, repo, ...options })
    return reply(options.attempt)
  }
  ui = await import('@testing-library/react')
  vite = await createServer({ server: { middlewareMode: true, watch: null, ws: false }, appType: 'custom', plugins: [stubClient] })
  Onboarding = (await vite.ssrLoadModule('/src/pages/Onboarding.jsx')).default
  useOnboarding = (await vite.ssrLoadModule('/src/api/useOnboarding.js')).default
})

afterEach(() => {
  ui.cleanup()
  mock.timers.reset()
  dom.window.sessionStorage.clear()
  calls = []
})

after(async () => { await vite?.close(); dom?.window.close() })

const response = (state, more = {}) => ({
  repo: 'acme/widgets', commitSha: null, resultStale: false,
  indexStatus: { state, commitSha: null, fileCount: null, chunkCount: null, error: null, updatedAt: null },
  overview: null, overviewModel: null, riskyFiles: [], whoToAsk: [], guide: null, note: null,
  ...more,
})

const router = path => ({ children }) => React.createElement(MemoryRouter, { initialEntries: [path] }, children)
const PATH = '/onboarding?repo=acme%2Fwidgets'

// Lets the stubbed promise resolve and React apply the result.
const settle = () => ui.act(async () => {})
async function tick(ms) {
  await ui.act(async () => { mock.timers.tick(ms) })
}

function startHook(path = PATH) {
  mock.timers.enable({ apis: ['setTimeout'] })
  return ui.renderHook(() => useOnboarding(), { wrapper: router(path) })
}

test('pending is polled again after exactly 3 seconds', async () => {
  reply = () => response('pending')
  startHook()
  await settle()
  assert.equal(calls.length, 1)
  await tick(2999)
  assert.equal(calls.length, 1)
  await tick(1)
  assert.equal(calls.length, 2)
  assert.deepEqual(calls.map(c => c.attempt), [0, 1])
})

test('polling stops after 60 requests and reports a timeout; reload starts again', async () => {
  reply = () => response('pending')
  const { result } = startHook()
  await settle()
  for (let i = 1; i < 59; i++) await tick(3000)
  assert.equal(calls.length, 59)
  assert.equal(result.current.timedOut, false)
  await tick(3000)
  assert.equal(calls.length, 60)
  assert.equal(result.current.timedOut, true)
  await tick(60_000)
  assert.equal(calls.length, 60)
  await ui.act(async () => result.current.reload())
  assert.equal(calls.length, 61)
  assert.equal(calls[60].attempt, 0)
})

for (const state of ['ready', 'failed', 'not_indexed']) {
  test('polling stops once the state is ' + state, async () => {
    reply = attempt => response(attempt < 2 ? 'pending' : state)
    const { result } = startHook()
    await settle()
    await tick(3000)
    await tick(3000)
    await tick(60_000)
    assert.equal(calls.length, 3)
    assert.equal(result.current.data.indexStatus.state, state)
    assert.equal(result.current.timedOut, false)
  })
}

test('polling stops on an error', async () => {
  reply = attempt => {
    if (attempt === 0) return response('pending')
    throw Object.assign(new Error('boom'), { status: 500 })
  }
  const { result } = startHook()
  await settle()
  await tick(3000)
  await tick(60_000)
  assert.equal(calls.length, 2)
  assert.equal(result.current.error.message, 'boom')
})

test('unmounting aborts the request and cancels the next poll', async () => {
  reply = () => response('pending')
  const { unmount } = startHook()
  await settle()
  unmount()
  await tick(60_000)
  assert.equal(calls.length, 1)
  assert.equal(calls[0].signal.aborted, true)
})

test('no request without a repository', async () => {
  reply = () => response('ready')
  startHook('/onboarding')
  await settle()
  assert.equal(calls.length, 0)
})

async function renderPage(next, expected) {
  reply = next
  const view = ui.render(React.createElement(Onboarding), { wrapper: router(PATH) })
  await view.findByText(expected)
  assert.doesNotMatch(view.container.innerHTML, /\b(null|undefined)\b/)
  return view
}

test('page: 404 REPO_NOT_FOUND asks to analyse first', async () => {
  await renderPage(() => {
    throw Object.assign(new Error('No analysis was found.'), { status: 404, code: 'REPO_NOT_FOUND' })
  }, 'Analyse this repo first.')
})

test('page: failed shows the server message', async () => {
  const data = response('failed')
  data.indexStatus.error = 'No Python files or README were found to index.'
  await renderPage(() => data, data.indexStatus.error)
})

test('page: failed without a message shows a fallback', async () => {
  await renderPage(() => response('failed'), 'Indexing failed.')
})

const file = { path: 'src/a.py', riskScore: null, riskLevel: null, reliable: false, reasons: [], topOwner: null }

test('page: not_indexed shows scoring details without printing missing values', async () => {
  const view = await renderPage(() => response('not_indexed', {
    riskyFiles: [file], whoToAsk: [{ author: 'Priya', files: null }],
  }), 'Repository scored; overview is not ready.')
  assert.ok(view.getByText('src/a.py'))
  assert.ok(view.getByText('Owner unavailable'))
})

test('page: ready with a null overview and null guide says the overview is unavailable', async () => {
  const view = await renderPage(() => response('ready', { riskyFiles: [file] }), /AI overview is unavailable/)
  assert.ok(view.getByText('src/a.py'))
})

test('page: ready with a null overview still renders the guide', async () => {
  const view = await renderPage(() => response('ready', { guide: '# Widgets guide' }), 'Widgets guide')
  assert.ok(view.getByText(/AI overview is unavailable/))
})
