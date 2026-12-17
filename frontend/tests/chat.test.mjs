import { test } from 'node:test'
import assert from 'node:assert/strict'
import React from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import { splitSources, citationPlugin } from '../src/api/chatSources.js'
import { chatAvailability, chatErrorMessage, validQuestion } from '../src/api/chatState.js'
import { hasPreviousReadyGuide } from '../src/api/indexStatus.js'
import { getMockChat } from '../src/mock/chat.js'

const source = n => ({ n, file: 'src/file' + n + '.py', startLine: 1, endLine: 3, riskLevel: 'HIGH' })
const sources = [1,2,3,4,5].map(source)
const ids = items => items.map(s => s.n)

test('main cards contain only valid cited chunks, including adjacent/repeated citations', () => {
  const result = splitSources('Supported [2][4]. Again [2]. Missing [99].', sources)
  assert.deepEqual(ids(result.cited), [2,4])
  assert.deepEqual(ids(result.other), [1,3,5])
})
test('complete and partial refusals keep all retrieved chunks, without inventing citations', () => {
  const full = splitSources('not in the retrieved context', sources)
  assert.deepEqual(full.cited, [])
  assert.deepEqual(ids(full.other), [1,2,3,4,5])
  assert.deepEqual(ids(splitSources('Supported [3]. Rest not in the retrieved context.', sources).cited), [3])
})
test('code, links, invalid IDs and malformed sources do not create evidence links', () => {
  const result = splitSources('`[1]`\n\n~~~txt\n[2]\n~~~\n\n[3](https://example.com) [4] [99]', [...sources, source(4), null, {n:6}])
  assert.deepEqual(ids(result.cited), [4])
  assert.deepEqual(ids(result.other), [1,2,3,5])
})
test('Markdown security: raw HTML, external images and model links do not render; generated anchors work', () => {
  const answer = '<script>alert(1)</script>\n\n![tracking](https://example.com/pixel) [click](javascript:alert%281%29) [1]'
  const html = renderToStaticMarkup(React.createElement(ReactMarkdown, {
    skipHtml: true, remarkPlugins: [citationPlugin(sources, 'source-test')]
  }, answer))
  assert.doesNotMatch(html, /<script|<img|javascript:|https:\/\/example.com/)
  assert.match(html, /href="#source-test-1"/)
})
const availability = (state, more = {}) => chatAvailability({data:{indexStatus:{state}}, ...more})
test('ready, missing overview and stale scoring still allow questions', () => {
  assert.equal(availability('ready').enabled, true)
  assert.equal(chatAvailability({data:{indexStatus:{state:'ready'},overview:null,resultStale:true}}).enabled, true)
})
test('cold-load pending/failed with previous guide allow chat; empty data does not', () => {
  for (const state of ['pending','failed']) {
    assert.equal(availability(state).enabled, false)
    const data = {indexStatus:{state},guide:'Previous guide',overview:null,riskyFiles:[],whoToAsk:[]}
    assert.equal(chatAvailability({data}).enabled,true)
    assert.equal(chatAvailability({data,rejectedIndex:true}).enabled,false)
    assert.equal(hasPreviousReadyGuide({...data,guide:null}),false)
    assert.equal(hasPreviousReadyGuide({...data,guide:null,riskyFiles:[{path:'a.py'}]}),true)
    assert.equal(hasPreviousReadyGuide({...data,indexStatus:{state:'not_indexed'}}),false)
  }
  assert.match(chatAvailability({data:{indexStatus:{state:'pending'},guide:'Old'}}).message,/Updating index/)
  assert.match(availability('pending',{timedOut:true}).message,/stopped/)
})
test('scoring commit and stale flag alone are not evidence of an older ready index', () => {
  assert.equal(chatAvailability({data:{indexStatus:{state:'pending',commitSha:'new'},commitSha:'old',resultStale:true}}).enabled,false)
})
test('not indexed, loading, missing repository and unknown states disabled', () => {
  assert.equal(availability('not_indexed',{data:{indexStatus:{state:'not_indexed'},guide:'Scoring only'}}).enabled,false)
  assert.equal(availability('ready',{loading:true}).enabled,false)
  assert.equal(availability('unknown').enabled,false)
  assert.equal(chatAvailability({error:{code:'REPO_NOT_FOUND'}}).analyse,true)
  assert.equal(availability('ready',{rejectedIndex:true}).enabled,false)
})
test('error codes and retry timing', () => {
  for (const [code, pattern] of [
    ['BAD_PARAMETER',/2000/], ['REPO_NOT_FOUND',/Analyse/], ['REPO_NOT_INDEXED',/ready index/],
    ['REPO_TOO_LARGE',/too large/], ['RATE_LIMITED',/30 seconds/], ['LLM_UNAVAILABLE',/30 seconds/],
    ['INTERNAL_ERROR',/try again/], ['FORBIDDEN',/access/], ['UNAUTHORIZED',/Sign in/],
  ]) assert.match(chatErrorMessage({code,retryAfterSeconds:30}),pattern)
  assert.doesNotMatch(chatErrorMessage({code:'INTERNAL_ERROR',message:'secret-token'}),/secret-token/)
})
test('question validation handles whitespace, length and non-strings', () => {
  assert.equal(validQuestion('  '),false)
  assert.equal(validQuestion(null),false)
  assert.equal(validQuestion('a'.repeat(2000)),true)
  assert.equal(validQuestion('a'.repeat(2001)),false)
})
test('Click mock supports cited, uncited and full refusal', () => {
  const answer = getMockChat('pallets','click','How does the main functionality work?')
  assert.deepEqual(ids(splitSources(answer.answer,answer.sources).cited),[1,2])
  assert.deepEqual(ids(splitSources(answer.answer,answer.sources).other),[3])
  const refuse = getMockChat('pallets','click','What is the weather on Mars?')
  assert.match(refuse.answer,/not in the retrieved context/)
  assert.equal(refuse.sources.length,3)
  assert.equal(splitSources(refuse.answer,refuse.sources).cited.length,0)
  for(const [repo,code] of [['missing','REPO_NOT_FOUND'],['notindexed','REPO_NOT_INDEXED'],['toolarge','REPO_TOO_LARGE'],['ratelimited','RATE_LIMITED'],['unavailable','LLM_UNAVAILABLE']]) {
    assert.throws(()=>getMockChat('demo-account',repo,'A question'),{code})
  }
})

test('uncoded HTTP 404 is an unavailable Chat endpoint, not repository missing', () => {
  assert.match(chatErrorMessage({status:404,code:'UNKNOWN_ERROR'}),/Chat is unavailable/)
  assert.doesNotMatch(chatErrorMessage({status:404}),/Analyse this repository/)
})
