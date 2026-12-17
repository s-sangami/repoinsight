
import clickOnboarding from './click-onboarding.json' with { type: 'json' }

// Offline fixtures only; no live repository or AI analysis.
export function createMockOnboarding(samples) {
  const byId = new Map(
    samples.map(s => [s.repo.toLowerCase(), s])
  )

  return function getMockOnboarding(owner, repo, attempt = 0) {
    const id = `${owner}/${repo}`
    const key = id.toLowerCase()

    // Recorded backend response
    if (key === 'pallets/click') {
      return clickOnboarding
    }

    const scenario = key.startsWith('demo-account/')
      ? key.split('/')[1]
      : ''

    const scenarios = [
      'pending',
      'failed',
      'pending-older',
      'failed-older',
      'chatdisabled',
      'stale',
      'notindexed',
      'nooverview',
      'noguide',
      'ratelimited',
      'unavailable',
      'toolarge',
    ]

    const sample =
      byId.get(key) ||
      (scenarios.includes(scenario) ? samples[0] : null)

    // Repository not found
    if (!sample) {
      const error = new Error('Analyse this repo first.')
      error.status = 404
      error.code = 'REPO_NOT_FOUND'
      throw error
    }

    // Select the top 10 risky files, excluding test directories.
    const riskyFiles = sample.files
      .filter(
        f => !/(^|\/)(tests?|testing|__tests__)(\/|$)/i.test(f.path)
      )
      .sort((a, b) => b.riskScore - a.riskScore)
      .slice(0, 10)
      .map(f => ({
        ...f,
        topOwner:
          [...(f.ownership || [])]
            .filter(o => o.author !== 'Others')
            .sort((a, b) => b.percent - a.percent)[0]
            ?.author || null,
      }))

    // Group risky files by their top owner.
    const owners = new Map()

    for (const f of riskyFiles) {
      if (f.topOwner) {
        owners.set(f.topOwner, [
          ...(owners.get(f.topOwner) || []),
          f.path,
        ])
      }
    }

    // Determine indexing state.
    const state =
      ['failed', 'failed-older'].includes(scenario)
        ? 'failed'
        : ['pending','pending-older'].includes(scenario) && attempt < 3
          ? 'pending'
          : scenario === 'notindexed' ||
              (!scenario && !sample.onboardingGuide)
            ? 'not_indexed'
            : 'ready'

    const ready = state === 'ready'

    // Older ready data is retained while the newest run is pending/failed.
    const hasPrevious = ['pending-older', 'failed-older'].includes(scenario)
    const hasReadyGuide = ready || hasPrevious
    const hasScoringDetails = hasReadyGuide || state === 'not_indexed'

    const overview =
      hasReadyGuide && !['nooverview', 'noguide', 'failed-older'].includes(scenario)
        ? 'Handwritten demo overview; not a live AI result.'
        : null

    return {
      repo: id,

      commitSha: null,

      resultStale: scenario === 'stale',

      indexStatus: {
        state,
        commitSha: null,
        fileCount: sample.files.length,
        chunkCount: null,

        error:
          state === 'failed'
            ? 'No Python files or README were found to index.'
            : null,

        updatedAt: null,
      },

      overview,

      overviewModel: null,

      riskyFiles: hasScoringDetails ? riskyFiles : [],

      whoToAsk: hasScoringDetails
        ? [...owners].map(([author, files]) => ({
            author,
            files: files.slice(0, 5),
          }))
        : [],

      guide:
        hasReadyGuide && scenario !== 'noguide'
          ? scenario
            ? '# Sample guide\n\nSimulated response for UI testing.'
            : sample.onboardingGuide
          : null,

      note:
        'AI-generated overview. It may contain inaccuracies, so verify against the code.',
    }
  }
}
