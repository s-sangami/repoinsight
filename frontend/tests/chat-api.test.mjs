import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer as httpServer } from 'node:http'
import { createServer as viteServer } from 'vite'

test('live-mode client contract against a local HTTP stub (not the real backend)', async () => {
  const requests = []
  let response = { status:200, body:{answer:'Supported [1]',sources:[],meta:{commitSha:'test'},checks:null} }
  const backend = httpServer(async (req,res) => {
    let raw = ''
    for await(const chunk of req) raw += chunk
    requests.push({url:req.url,method:req.method,headers:req.headers,body:raw ? JSON.parse(raw):null})
    res.writeHead(response.status, {'Content-Type':'application/json','Cache-Control':'no-store',...(response.headers||{})})
    res.end(JSON.stringify(response.body))
  })
  await new Promise(resolve=>backend.listen(0,'127.0.0.1',resolve))
  process.env.VITE_USE_MOCK = 'false'
  process.env.VITE_API_BASE_URL = 'http://127.0.0.1:'+backend.address().port
  let vite
  try {
    vite = await viteServer({server:{middlewareMode:true,watch:null,ws:false},appType:'custom'})
    const client = await vite.ssrLoadModule('/src/api/client.js')
    assert.equal(client.USE_MOCK,false)
    await client.askRepoQuestion('pallets','click','  How do commands work?  ')
    assert.equal(requests[0].url,'/api/repos/pallets/click/chat')
    assert.equal(requests[0].method,'POST')
    assert.deepEqual(requests[0].body,{question:'How do commands work?'})
    assert.equal(requests[0].headers.cookie,undefined)
    response = {status:200,body:{repo:'pallets/click',indexStatus:{state:'ready'}}}
    await client.getOnboarding('pallets','click')
    assert.equal(requests[1].url,'/api/repos/pallets/click/onboarding')
    assert.equal(requests[1].method,'GET')
    response = {status:429,body:{code:'RATE_LIMITED',message:'Rate limited'},headers:{'Retry-After':'25'}}
    await assert.rejects(client.askRepoQuestion('pallets','click','Q'),{code:'RATE_LIMITED',status:429,retryAfterSeconds:25})
    response = {status:503,body:{code:'LLM_UNAVAILABLE',message:'Busy',retryAfterSeconds:12}}
    await assert.rejects(client.askRepoQuestion('pallets','click','Q'),{code:'LLM_UNAVAILABLE',status:503,retryAfterSeconds:12})
    await assert.rejects(client.askRepoQuestion('pallets','click','   '),{code:'BAD_PARAMETER',status:400})
    response = {status:404,body:{timestamp:'2026-12-17',status:404,error:'Not Found',path:'/api/repos/pallets/click/chat'}}
    await assert.rejects(client.askRepoQuestion('pallets','click','Q'),{code:'UNKNOWN_ERROR',status:404})
    assert.equal(requests.length,5)
  } finally {
    delete process.env.VITE_USE_MOCK
    delete process.env.VITE_API_BASE_URL
    await vite?.close()
    backend.closeAllConnections()
    await new Promise(resolve=>backend.close(resolve))
  }
})
