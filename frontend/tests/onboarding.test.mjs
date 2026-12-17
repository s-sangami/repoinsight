
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

import { createMockOnboarding } from '../src/mock/onboarding.js'
import { parseRepoId } from '../src/api/repoId.js'

// Load offline repository fixtures.
const samples = [
  'flask',
  'requests',
  'black',
  'express',
].map(name =>
  JSON.parse(
    readFileSync(
      new URL(
        `../src/mock/${name}_frontend.json`,
        import.meta.url
      )
    )
  )
)

const get = createMockOnboarding(samples)

// Test 1: Repository parsing
test('repository parsing', () => {
  assert.deepEqual(
    parseRepoId('https://github.com/pallets/flask.git/'),
    {
      owner: 'pallets',
      repo: 'flask',
    }
  )

  assert.equal(
    parseRepoId('https://other.com/a/b'),
    null
  )

  assert.equal(parseRepoId(null), null)
})

// Test 2: Sample matching and scoring
test('sample matching and scoring', () => {
  assert.equal(
    get('pallets', 'flask').indexStatus.state,
    'ready'
  )

  assert.equal(
    get('psf', 'requests').riskyFiles[0].riskScore,
    80.9
  )

  assert.equal(
    get('psf', 'black').indexStatus.state,
    'not_indexed'
  )

  assert.equal(
    get('expressjs', 'express').indexStatus.state,
    'not_indexed'
  )

  assert.throws(
    () => get('other', 'flask'),
    {
      code: 'REPO_NOT_FOUND',
      status: 404,
    }
  )
})

// Test 3: Simulated indexing states
test('simulated states', () => {
  for (let i = 0; i < 3; i++) {
    assert.equal(
      get('demo-account', 'pending', i).indexStatus.state,
      'pending'
    )
  }

  assert.equal(
    get('demo-account', 'pending', 3).indexStatus.state,
    'ready'
  )

  assert.equal(
    get('demo-account', 'failed').indexStatus.state,
    'failed'
  )

  assert.equal(
    get('demo-account', 'stale').resultStale,
    true
  )

  assert.equal(
    get('demo-account', 'notindexed').indexStatus.state,
    'not_indexed'
  )

  assert.equal(
    get('demo-account', 'nooverview').overview,
    null
  )

  assert.equal(
    get('demo-account', 'noguide').guide,
    null
  )

  assert.throws(
    () => get('demo-account', 'missing'),
    { status: 404 }
  )
})

// Test 4: Pending and failed with no previous ready index
test('pending and failed response contract', () => {
  for (const scenario of ['pending', 'failed']) {
    const data = get('demo-account', scenario)

    assert.equal(data.overview, null)
    assert.equal(data.guide, null)
    assert.equal(data.commitSha, null)

    assert.deepEqual(data.riskyFiles, [])
    assert.deepEqual(data.whoToAsk, [])
  }
})

// Test 5: Friendly indexing failure message
test('friendly indexing failure message', () => {
  const data = get('demo-account', 'failed')

  assert.equal(
    data.indexStatus.error,
    'No Python files or README were found to index.'
  )
})

// Test 6: Not indexed preserves scoring details
test('not indexed preserves scoring details', () => {
  const data = get('demo-account', 'notindexed')

  assert.equal(data.overview, null)

  assert.ok(data.riskyFiles.length > 0)
  assert.ok(data.whoToAsk.length > 0)
})

test('newer pending/failed preserves previous guide, risks and owners', () => {
  for (const state of ['pending','failed']) {
    const data = get('demo-account',state+'-older')
    assert.equal(data.indexStatus.state,state)
    assert.ok(data.guide)
    assert.ok(data.riskyFiles.length)
    assert.ok(data.whoToAsk.length)
  }
  assert.equal(get('demo-account','failed-older').overview,null)
})
