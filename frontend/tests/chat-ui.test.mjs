import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { JSDOM } from 'jsdom'
import React from 'react'
import { MemoryRouter } from 'react-router-dom'
import { createServer } from 'vite'

let vite, dom, ui, Chat, Onboarding
before(async () => {
  dom = new JSDOM('<!doctype html><html><body></body></html>', {url:'http://localhost:5173'})
  globalThis.window = dom.window
  globalThis.document = dom.window.document
  globalThis.sessionStorage = dom.window.sessionStorage
  globalThis.HTMLElement = dom.window.HTMLElement
  dom.window.HTMLElement.prototype.scrollTo = function () {}
  dom.window.HTMLElement.prototype.scrollIntoView = function () {}
  ui = await import('@testing-library/react')
  process.env.VITE_USE_MOCK = 'true'
  vite = await createServer({server:{middlewareMode:true,watch:null,ws:false},appType:'custom'})
  Chat = (await vite.ssrLoadModule('/src/pages/Chat.jsx')).default
  Onboarding = (await vite.ssrLoadModule('/src/pages/Onboarding.jsx')).default
})
after(async () => { ui?.cleanup(); await vite?.close(); dom?.window.close() })
function render(repo) {
  ui.cleanup()
  return ui.render(React.createElement(MemoryRouter,{initialEntries:['/chat?repo='+encodeURIComponent(repo)]},React.createElement(Chat)))
}
test('real Chat UI: answer, collapsed uncited files, citation focus and refusal', async () => {
  const view = render('pallets/click')
  const input = view.getByLabelText('Your question')
  assert.equal(input.disabled,true)
  await view.findByText('Repository index ready.')
  assert.equal(input.disabled,false)
  ui.fireEvent.change(input,{target:{value:'How does the main functionality work?'}})
  ui.fireEvent.click(view.getByRole('button',{name:'Send question'}))
  await view.findByText('Cited sources (2)')
  const other = view.getByText('Other retrieved files (1)').closest('details')
  assert.equal(other.open,false)
  const citation = view.getByRole('link',{name:'[1]'})
  ui.fireEvent.click(citation)
  assert.equal(document.activeElement.id,'source-0-1')
  ui.fireEvent.change(input,{target:{value:'What is the weather on Mars?'}})
  ui.fireEvent.click(view.getByRole('button',{name:'Send question'}))
  await view.findByText('No sources cited in this answer.')
  assert.equal(view.getByText('Other retrieved files (3)').closest('details').open,false)
  assert.equal(view.queryAllByText('Cited sources (2)').length,1)
})
test('real Chat UI: pending/failed/not-indexed/missing disable composer', async () => {
  for (const [repo,pattern] of [['pending',/still preparing/],['failed',/couldn't index/],['notindexed',/hasn't started/],['missing',/Analyse this repository first/]]) {
    const view = render('demo-account/'+repo)
    await view.findByText(pattern)
    assert.equal(view.getByLabelText('Your question').disabled,true)
  }
})
test('real Chat UI: stale ready permits question and identifies answer commit', async () => {
  const view = render('demo-account/stale')
  await view.findByText(/Analysis may be out of date/)
  const input = view.getByLabelText('Your question')
  assert.equal(input.disabled,false)
  ui.fireEvent.change(input,{target:{value:'Architecture?'}})
  ui.fireEvent.click(view.getByRole('button',{name:'Send question'}))
  await view.findByText('Answers reflect commit demo-older-commit.')
})
test('real Chat UI: retryable error preserves question and shows retry interval', async () => {
  const view = render('demo-account/ratelimited')
  await view.findByText('Repository index ready.')
  const input = view.getByLabelText('Your question')
  ui.fireEvent.change(input,{target:{value:'Architecture?'}})
  ui.fireEvent.click(view.getByRole('button',{name:'Send question'}))
  await view.findByText(/Too many requests. Try again after 30 seconds/)
  assert.equal(input.value,'Architecture?')
})

test('real Chat UI: cold-load older ready pending and failed keep composer and show actual answer commit', async () => {
  for (const [repo,pattern] of [['pending-older',/Updating index/],['failed-older',/latest indexing attempt failed/]]) {
    const view = render('demo-account/'+repo)
    await view.findByText(pattern)
    const input = view.getByLabelText('Your question')
    assert.equal(input.disabled,false)
    ui.fireEvent.change(input,{target:{value:'Architecture?'}})
    ui.fireEvent.click(view.getByRole('button',{name:'Send question'}))
    await view.findByText('Answers reflect commit demo-older-commit.')
  }
})
test('onboarding keeps previous guide and scoring visible on cold-load pending/failed', async () => {
  for (const [repo,pattern] of [['pending-older',/Showing the previous index; a newer run is pending/],['failed-older',/Showing the previous index; a newer run failed/]]) {
    ui.cleanup()
    const view = ui.render(React.createElement(MemoryRouter,{initialEntries:['/onboarding?repo=demo-account%2F'+repo]},React.createElement(Onboarding)))
    await view.findByText(pattern)
    assert.ok(view.getByText('Sample guide'))
    assert.ok(view.getByText('Risky files'))
    assert.ok(view.getByText('Who to ask'))
  }
})
test('real Chat UI: disabled backend endpoint shows a distinct 404 message', async () => {
  const view = render('demo-account/chatdisabled')
  await view.findByText('Repository index ready.')
  const input = view.getByLabelText('Your question')
  ui.fireEvent.change(input,{target:{value:'Architecture?'}})
  ui.fireEvent.click(view.getByRole('button',{name:'Send question'}))
  await view.findByText(/Chat is unavailable on this backend/)
  assert.equal(input.value,'Architecture?')
})
