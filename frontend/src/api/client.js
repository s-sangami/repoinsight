import { getMockChat } from '../mock/chat'
import axios from 'axios'
import { createMockOnboarding } from '../mock/onboarding'
import { analysis } from '../mock/analysis'
import { parseRepoId } from './repoId'

import flaskSample from '../mock/flask_frontend.json'
import requestsSample from '../mock/requests_frontend.json'
import blackSample from '../mock/black_frontend.json'
import expressSample from '../mock/express_frontend.json'

// Backend configuration
// Same-origin by default: requests go to /api/... on the page's own domain.
export const API_BASE_URL =
  import.meta.env.VITE_API_BASE_URL || ''

// Mock mode is opt-in: only VITE_USE_MOCK=true turns it on.
export const USE_MOCK =
  import.meta.env.VITE_USE_MOCK === 'true'

const POLL_INTERVAL = 2000
const MAX_POLLS = 120

const SETTINGS_STORAGE_KEY = 'repoinsight_settings'

// Shared Axios instance
// GitHub session credentials are enabled only where required.
const api = axios.create({
  baseURL: API_BASE_URL,
  withCredentials: false,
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

// Fallback storage if localStorage is unavailable
const mockSettings = {}

// Get settings from localStorage
function getStoredSettings(repoId) {
  const storageKey = `${SETTINGS_STORAGE_KEY}_${repoId}`

  try {
    const storedSettings = localStorage.getItem(storageKey)

    if (storedSettings) {
      return JSON.parse(storedSettings)
    }
  } catch (error) {
    console.warn('Could not read saved mock settings:', error)
  }

  return mockSettings[repoId] || DEFAULT_SETTINGS
}

// Save settings to localStorage
function storeSettings(repoId, settings) {
  const storageKey = `${SETTINGS_STORAGE_KEY}_${repoId}`

  const savedSettings = {
    ...settings,
    mutedFiles: [...(settings.mutedFiles || [])],
  }

  mockSettings[repoId] = savedSettings

  try {
    localStorage.setItem(
      storageKey,
      JSON.stringify(savedSettings)
    )
  } catch (error) {
    console.warn('Could not save mock settings:', error)
  }

  return savedSettings
}
function addRetryMessage(message, code, seconds) {
  if (
    ['RATE_LIMITED', 'LLM_UNAVAILABLE'].includes(code) &&
    Number.isFinite(seconds) &&
    seconds > 0
  ) {
    return `${message} Please try again after ${Math.ceil(seconds)} seconds.`
  }

  return message
}
// Convert API errors into readable errors
function parseError(error) {
  // Preserve cancellation errors
  if (axios.isCancel(error)) {
    return error
  }

  const data = error.response?.data
  const status = error.response?.status || null
  const code = data?.code || 'UNKNOWN_ERROR'

  let message =
    data?.message ||
    error.message ||
    'Something went wrong.'

  if (status === 404 && code === 'REPO_NOT_FOUND') {
    message =
      data?.message ||
      'Repository not found. Check the repository URL or analyse this repository first.'
  }

  if (status === 503 && code === 'LLM_UNAVAILABLE') {
    message =
      data?.message ||
      'The AI service is currently unavailable. Please try again later.'
  }

  if (!error.response && error.code === 'ERR_NETWORK') {
    message =
      'Could not connect to the backend. Check whether the backend server is running.'
  }
const retryAfter =
  error.response?.headers?.['retry-after'] || null

const retryAfterSeconds =
  typeof data?.retryAfterSeconds === 'number'
    ? data.retryAfterSeconds
    : retryAfter !== null && /^\d+$/.test(String(retryAfter))
      ? Number(retryAfter)
      : null

const parsedError = new Error(
  addRetryMessage(message, code, retryAfterSeconds)
)

parsedError.code = code
parsedError.status = status
parsedError.retryAfter = retryAfter
parsedError.retryAfterSeconds = retryAfterSeconds

return parsedError
}

// Get installed GitHub repositories
export async function getInstallations() {
  if (USE_MOCK) {
    await wait(300)

    return {
      installations: [
        {
          installationId: 1,
          account: 'demo-account',
          repositories: [
            'demo-account/sample-repo',
            'demo-account/repoinsight-demo',
            'demo-account/portfolio',
          ],
        },
      ],
      truncated: false,
    }
  }

  try {
    const response = await api.get('/api/installations', {
      withCredentials: true,
    })

    return response.data
  } catch (error) {
    throw parseError(error)
  }
}

// Get repository settings
export async function getRepoSettings(owner, repo) {
  const repoId = `${owner}/${repo}`

  if (USE_MOCK) {
    // Test 401 - User is not signed in
    if (repo.toLowerCase() === 'unauthorized') {
      const error = new Error('GitHub sign-in is required.')
      error.status = 401
      throw error
    }

    // Test 403 - User is not a repository admin
    if (repo.toLowerCase() === 'forbidden') {
      const error = new Error('You are not a repository admin.')
      error.status = 403
      throw error
    }

    const settings = getStoredSettings(repoId)

    return {
      ...settings,
      mutedFiles: [...(settings.mutedFiles || [])],
    }
  }

  try {
    const response = await api.get(
      `/api/settings/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}`,
      {
        withCredentials: true,
      }
    )

    return response.data
  } catch (error) {
    if (
      error.response?.status === 404 &&
      error.response?.data?.code === 'SETTINGS_NOT_FOUND'
    ) {
      return {
        ...DEFAULT_SETTINGS,
        mutedFiles: [],
      }
    }

    throw parseError(error)
  }
}

// Save repository settings
export async function saveRepoSettings(owner, repo, settings) {
  const repoId = `${owner}/${repo}`

  if (USE_MOCK) {
    return storeSettings(repoId, settings)
  }

  try {
    const response = await api.post(
      `/api/settings/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}`,
      {
        highThreshold: settings.highThreshold,
        mutedFiles: settings.mutedFiles,
      },
      {
        withCredentials: true,
      }
    )

    return response.data
  } catch (error) {
    throw parseError(error)
  }
}

// Wait helper for polling
function wait(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

// Read existing fixture data for Settings.
// Never launch a live analysis job from Settings.
export async function getSettingsAnalysis(owner, repo) {
  // Await an agreed read-only backend endpoint.
  if (!USE_MOCK) return null

  const identity = `${owner}/${repo}`.toLowerCase()

  return (
    Object.values(mockSamples).find(
      (item) => item.repo.toLowerCase() === identity
    ) || null
  )
}

// Get repository analysis

// Share ongoing requests and completed analysis results.
const pendingAnalyses = new Map()
const completedAnalyses = new Map()

function getAnalysisKey(repoUrl) {
  const parsed = parseRepoId(repoUrl)

  return parsed
    ? `${parsed.owner}/${parsed.repo}`.toLowerCase()
    : (repoUrl || '').trim().toLowerCase()
}

// Clear a completed result when a fresh analysis is requested.
export function invalidateAnalysis(repoUrl) {
  completedAnalyses.delete(getAnalysisKey(repoUrl))
}

// Reuse analysis results and prevent duplicate requests.
export function getAnalysis(repoUrl) {
  const key = getAnalysisKey(repoUrl)

  if (pendingAnalyses.has(key)) {
    return pendingAnalyses.get(key)
  }

  if (completedAnalyses.has(key)) {
    return Promise.resolve(completedAnalyses.get(key))
  }

  const promise = runAnalysis(repoUrl)
    .then((data) => {
      completedAnalyses.set(key, data)
      return data
    })
    .finally(() => {
      pendingAnalyses.delete(key)
    })

  pendingAnalyses.set(key, promise)

  return promise
}

async function runAnalysis(repoUrl) {
  // Offline mock mode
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

    const parsed = parseRepoId(cleanUrl)

    const identity = parsed
      ? `${parsed.owner}/${parsed.repo}`.toLowerCase()
      : ''

    const sample = Object.values(mockSamples).find(
      (item) => item.repo.toLowerCase() === identity
    )

    if (cleanUrl && !sample) {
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
    }
  }

  // Live backend mode
  let startResponse

  // Start backend analysis.
  // Handle immediate POST errors before accessing jobId.
  try {
    startResponse = await api.post(
      '/api/analyze',
      { repoUrl }
    )
  } catch (error) {
    const parsedError = parseError(error)

    if (
      parsedError.status === 404 &&
      parsedError.code === 'REPO_NOT_FOUND'
    ) {
      parsedError.message =
        'Repository not found. Please check the GitHub repository URL.'
    }

    throw parsedError
  }

  const { jobId } = startResponse.data || {}

  if (!jobId) {
    throw new Error(
      'The backend did not return an analysis job ID.'
    )
  }

  // Poll analysis status
  for (let attempt = 0; attempt < MAX_POLLS; attempt++) {
    await wait(POLL_INTERVAL)

    let response

    try {
      response = await api.get(
        `/api/analyze/${encodeURIComponent(jobId)}`
      )
    } catch (error) {
      throw parseError(error)
    }

    const job = response.data

    if (job.status === 'done') {
      if (!job.result) {
        throw new Error(
          'Analysis finished without a result.'
        )
      }

      return job.result
    }
if (job.status === 'failed') {
  const code =
    job.error?.code || 'ANALYSIS_FAILED'

  const message =
    job.error?.message ||
    (typeof job.error === 'string' ? job.error : null) ||
    'Repository analysis failed.'

  const retryAfterSeconds =
    typeof job.error?.retryAfterSeconds === 'number'
      ? job.error.retryAfterSeconds
      : null

  const error = new Error(
    addRetryMessage(message, code, retryAfterSeconds)
  )

  error.code = code
  error.retryAfterSeconds = retryAfterSeconds

  throw error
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

// Create mock onboarding response generator.
// Conditional so that a build without mock mode drops the fixtures.
const mockOnboarding = USE_MOCK
  ? createMockOnboarding(Object.values(mockSamples))
  : null

// Get repository onboarding guide
export async function getOnboarding(
  owner,
  repo,
  { signal, attempt = 0 } = {}
) {
  if (USE_MOCK) {
    await wait(300)

    return mockOnboarding(owner, repo, attempt)
  }

  try {
    const response = await api.get(
      `/api/repos/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}/onboarding`,
      { signal }
    )

    return response.data
  } catch (error) {
    throw parseError(error)
  }
}
// Ask a question about an indexed repository.
export async function askRepoQuestion(
  owner,
  repo,
  question,
  { signal } = {}
) {
  const text =
    typeof question === 'string'
      ? question.trim()
      : ''

  if (!text || text.length > 2000) {
    const error = new Error(
      'Enter a question between 1 and 2000 characters.'
    )

    error.code = 'BAD_PARAMETER'
    error.status = 400

    throw error
  }

  // Offline mock mode
  if (USE_MOCK) {
    await wait(800)

    if (signal?.aborted) {
      throw new axios.CanceledError()
    }

    try {
      return getMockChat(owner, repo, text)
    } catch (error) {
      error.message = addRetryMessage(
        error.message,
        error.code,
        error.retryAfterSeconds
      )

      throw error
    }
  }

  // Live backend mode
  const endpoint =
    '/api/repos/' +
    encodeURIComponent(owner) +
    '/' +
    encodeURIComponent(repo) +
    '/chat'

  try {
    const response = await api.post(
      endpoint,
      {
        question: text,
      },
      {
        signal,
        withCredentials: false,
      }
    )

    return response.data
  } catch (error) {
    throw parseError(error)
  }
}