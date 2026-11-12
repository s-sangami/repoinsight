
import axios from 'axios'

import { analysis } from '../mock/analysis'
import flaskSample from '../mock/flask_frontend.json'
import requestsSample from '../mock/requests_frontend.json'
import blackSample from '../mock/black_frontend.json'
import expressSample from '../mock/express_frontend.json'

const USE_MOCK = true // Change to false when backend is ready
const API_BASE_URL = 'http://localhost:8080'
const POLL_INTERVAL = 2000
const MAX_POLLS = 120

// Shared Axios instance
const api = axios.create({
  baseURL: API_BASE_URL,
  withCredentials: true,
  headers: {
    'Content-Type': 'application/json',
  },
})

// Mock repository samples
const mockSamples = {
  flask: flaskSample,
  requests: requestsSample,
  black: blackSample,
  express: expressSample,
}

// Default repository settings
const DEFAULT_SETTINGS = {
  highThreshold: 65,
  mutedFiles: [],
}

// Temporary settings storage for mock mode
const mockSettings = {}

// Get repository settings
export async function getRepoSettings(repoId) {
  if (USE_MOCK) {
    return mockSettings[repoId] || { ...DEFAULT_SETTINGS }
  }

  try {
    const response = await api.get(
      `/api/settings/${encodeURIComponent(repoId)}`
    )

    return response.data
  } catch (error) {
    if (error.response?.status === 404) {
      return { ...DEFAULT_SETTINGS }
    }

    throw error
  }
}

// Save repository settings
export async function saveRepoSettings(repoId, settings) {
  if (USE_MOCK) {
    mockSettings[repoId] = {
      ...settings,
      mutedFiles: [...settings.mutedFiles],
    }

    return mockSettings[repoId]
  }

  const response = await api.post(
    `/api/settings/${encodeURIComponent(repoId)}`,
    {
      highThreshold: settings.highThreshold,
      mutedFiles: settings.mutedFiles,
    }
  )

  return response.data
}

// Generate onboarding guide
function buildGuide(name, files) {
  const top = [...files]
    .sort((a, b) => b.riskScore - a.riskScore)
    .slice(0, 5)

  const high = files.filter(
    (f) => f.riskLevel === 'high'
  ).length

  return `# Welcome to ${name}

This guide covers ${files.length} analyzed files, ${high} of them flagged as high potential risk.

## Where to start

1. Read the README and the main entry point.
2. Review the files listed below before making changes.
3. Check who owns each file and ask them questions.

## Files that need extra care

${top
  .map(
    (f) =>
      `- \`${f.path}\`: risk score ${f.riskScore}. ${f.reasons?.[0] || ''}`
  )
  .join('\n')}

## Important note

Risk scores are indicative signals, not proof of bugs.
`
}

// Wait helper for analysis polling
function wait(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

// Get repository analysis
export async function getAnalysis(repoUrl) {
  if (USE_MOCK) {
    await wait(700)

    if (repoUrl && repoUrl.toLowerCase().includes('fail')) {
      throw new Error(
        'Could not load this repository. It may be private or not exist.'
      )
    }

    const cleanUrl = (repoUrl || '')
      .trim()
      .replace(/\/+$/, '')
      .replace(/\.git$/i, '')

    const repoSlug = cleanUrl
      ? cleanUrl.split('/').pop().toLowerCase()
      : ''

    const sample = mockSamples[repoSlug]

    if (repoSlug && !sample) {
      throw new Error(
        'Mock mode supports Flask, Requests, Black, and Express. Try a supported GitHub repository.'
      )
    }

    const selectedAnalysis = sample || analysis

    const name = cleanUrl
      ? cleanUrl.replace(/^https?:\/\/github\.com\//i, '')
      : selectedAnalysis.repo

    return {
      ...selectedAnalysis,
      repo: name,
      onboardingGuide: buildGuide(
        name,
        selectedAnalysis.files || []
      ),
    }
  }

  // Start backend analysis
  const startResponse = await api.post(
    '/api/analyze',
    { repoUrl }
  )

  const { jobId } = startResponse.data

  if (!jobId) {
    throw new Error(
      'The backend did not return an analysis job ID.'
    )
  }

  // Poll analysis status
  for (let attempt = 0; attempt < MAX_POLLS; attempt++) {
    await wait(POLL_INTERVAL)

    const response = await api.get(
      `/api/analyze/${jobId}`
    )

    const job = response.data

    if (job.status === 'done') {
      if (!job.result) {
        throw new Error(
          'Analysis finished without a result.'
        )
      }

      return {
        ...job.result,
        onboardingGuide: buildGuide(
          job.result.repo,
          job.result.files || []
        ),
      }
    }

    if (job.status === 'failed') {
      throw new Error(
        job.error?.message || 'Repository analysis failed.'
      )
    }

    if (!['queued', 'running'].includes(job.status)) {
      throw new Error(
        `Unexpected analysis status: ${job.status}`
      )
    }
  }

  throw new Error(
    'Analysis is taking too long. Please try again later.'
  )
}
