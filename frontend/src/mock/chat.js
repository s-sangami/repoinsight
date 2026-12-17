
function chatError(message, code, status, retryAfterSeconds = null) {
  const error = new Error(message)

  error.code = code
  error.status = status
  error.retryAfterSeconds = retryAfterSeconds

  return error
}

export function getMockChat(owner, repo, question) {
  const text = typeof question === 'string'
    ? question.trim()
    : ''

  if (!text || text.length > 2000) {
    throw chatError(
      'Enter a question between 1 and 2000 characters.',
      'BAD_PARAMETER',
      400
    )
  }

  const id = `${owner}/${repo}`.toLowerCase()

  // Simulated API errors
  if (id === 'demo-account/missing') {
    throw chatError(
      'Analyse this repository first.',
      'REPO_NOT_FOUND',
      404
    )
  }

  if (
    [
      'demo-account/notindexed',
      'demo-account/failed',
    ].includes(id)
  ) {
    throw chatError(
      'The repository index is not ready. Check the onboarding page.',
      'REPO_NOT_INDEXED',
      404
    )
  }

  if (id === 'demo-account/chatdisabled') {
    throw chatError('Not Found', 'UNKNOWN_ERROR', 404)
  }

  if (id === 'demo-account/ratelimited') {
    throw chatError(
      'Too many requests.',
      'RATE_LIMITED',
      429,
      30
    )
  }

  if (id === 'demo-account/toolarge') {
    throw chatError('This repository is too large.', 'REPO_TOO_LARGE', 413)
  }
  if (id === 'demo-account/unavailable') {
    throw chatError(
      'The AI service is currently unavailable.',
      'LLM_UNAVAILABLE',
      503,
      60
    )
  }

  const supportedRepos = [
    'pallets/flask',
    'pallets/click',
    'psf/requests',
    'demo-account/pending',
    'demo-account/pending-older',
    'demo-account/failed-older',
    'demo-account/stale',
    'demo-account/nooverview',
    'demo-account/noguide',
  ]

  if (!supportedRepos.includes(id)) {
    throw chatError(
      'No ready Chat demo index is available for this repository.',
      'REPO_NOT_INDEXED',
      404
    )
  }

  const files = {
    'pallets/flask': [
      'src/flask/app.py',
      'src/flask/helpers.py',
    ],
    'pallets/click': [
      'src/click/core.py',
      'src/click/types.py',
    ],
    'psf/requests': [
      'src/requests/sessions.py',
      'src/requests/models.py',
    ],
  }

  const paths = files[id] || files['pallets/flask']

  // Illustrative citations for UI testing only.
  const sources = [
    {
      n: 1,
      file: paths[0],
      startLine: 10,
      endLine: 30,
      riskLevel: 'HIGH',
    },
    {
      n: 2,
      file: paths[1],
      startLine: 40,
      endLine: 65,
      riskLevel: 'MEDIUM',
    },
    { n: 3, file: 'README.md', startLine: 1, endLine: 15, riskLevel: null },
  ]

  const refusal = /not in (?:the )?repo|unrelated|weather|capital of|moon|mars/i.test(text)
  const answer = refusal ? 'That information is not in the retrieved context.' : [
    '## Sample repository answer',
    '',
    'This is a simulated response for testing the Chat interface.',
    '',
    `- Example source: \`${paths[0]}\` [1]`,
    `- Related example source: \`${paths[1]}\` [2]`,

  ].join('\n')

  return {
    answer,
    sources,
    model: 'mock-demo',
    meta: {
      repo: id,
      commitSha: id === 'pallets/click' ? '656c391b60c93f2cb052967f7e9c66a8d678900d' : ['demo-account/stale', 'demo-account/pending-older', 'demo-account/failed-older'].includes(id) ? 'demo-older-commit' : null,
      indexedAt: null,
      chunksSearched: 3,
    },
    checks: null,
  }
}
