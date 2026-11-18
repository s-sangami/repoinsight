
import axios from 'axios'

import { analysis } from '../mock/analysis'
import flaskSample from '../mock/flask_frontend.json'
import requestsSample from '../mock/requests_frontend.json'
import blackSample from '../mock/black_frontend.json'
import expressSample from '../mock/express_frontend.json'

export const API_BASE_URL = 'http://localhost:8080'

const USE_MOCK = true // Keep true until backend is ready
const POLL_INTERVAL = 2000
const MAX_POLLS = 120

const SETTINGS_STORAGE_KEY = 'repoinsight_settings'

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

// Convert API errors into readable errors
function parseError(error) {
  const data = error.response?.data

  const parsedError = new Error(
    data?.message || error.message || 'Something went wrong.'
  )

  parsedError.code = data?.code || 'UNKNOWN_ERROR'
  parsedError.status = error.response?.status || null
  parsedError.retryAfter =
    error.response?.headers?.['retry-after'] || null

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
    const response = await api.get('/api/installations')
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
      `/api/settings/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}`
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
      }
    )

    return response.data
  } catch (error) {
    throw parseError(error)
  }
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

      return job.result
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
