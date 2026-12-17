import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { JSDOM } from 'jsdom'
import React from 'react'
import { MemoryRouter } from 'react-router-dom'
import { createServer } from 'vite'

let vite, dom, ui, Chat
before(async () => {
  dom = new JSDOM('<!doctype html><html><body></body></html>', {url:'http://localhost:5173'})
  globalThis.window = dom.window
  globalThis.document = dom.window.document
  globalThis.sessionStorage = dom.window.sessionStorage
  globalThis.HTMLElement = dom.window.HTMLElement
  dom.window.HTMLElement.prototype.scrollTo = function () {}
  dom.window.HTMLElement.prototype.scrollIntoView = function () {}
  ui = await import('@testing-library/react')
  vite = await createServer({server:{middlewareMode:true,watch:null,ws:false},appType:'custom'})
  Chat = (await vite.ssrLoadModule('/src/pages/Chat.jsx')).default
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
