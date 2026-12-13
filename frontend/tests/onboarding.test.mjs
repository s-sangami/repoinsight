import {test} from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {createMockOnboarding} from '../src/mock/onboarding.js'
import {parseRepoId} from '../src/api/repoId.js'
const samples = ['flask','requests','black','express'].map(n => JSON.parse(readFileSync(new URL(`../src/mock/${n}_frontend.json`,import.meta.url))))
const get = createMockOnboarding(samples)
test('repository parsing',()=>{assert.deepEqual(parseRepoId('https://github.com/pallets/flask.git/'),{owner:'pallets',repo:'flask'});assert.equal(parseRepoId('https://other.com/a/b'),null);assert.equal(parseRepoId(null),null)})
test('sample matching and scoring',()=>{assert.equal(get('pallets','flask').indexStatus.state,'ready');assert.equal(get('psf','requests').riskyFiles[0].riskScore,80.9);assert.equal(get('psf','black').indexStatus.state,'not_indexed');assert.equal(get('expressjs','express').indexStatus.state,'not_indexed');assert.throws(()=>get('other','flask'),{code:'REPO_NOT_FOUND',status:404})})
test('simulated states',()=>{for(let i=0;i<3;i++)assert.equal(get('demo-account','pending',i).indexStatus.state,'pending');assert.equal(get('demo-account','pending',3).indexStatus.state,'ready');assert.equal(get('demo-account','failed').indexStatus.state,'failed');assert.equal(get('demo-account','stale').resultStale,true);assert.equal(get('demo-account','notindexed').indexStatus.state,'not_indexed');assert.equal(get('demo-account','nooverview').overview,null);assert.equal(get('demo-account','noguide').guide,null);assert.throws(()=>get('demo-account','missing'),{status:404})})
