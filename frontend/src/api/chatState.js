import { hasPreviousReadyGuide } from './indexStatus.js'

// Onboarding describes the published index; a scored commit is not proof of a ready index.
export function chatAvailability({ data, loading, error, timedOut, rejectedIndex = false }) {
  if (loading) return { enabled: false, message: 'Checking repository index…' }
  if (error) return {
    enabled: false,
    message: error.code === 'REPO_NOT_FOUND' ? 'Analyse this repository first.' : 'Could not check the repository index. Check again.',
    analyse: error.code === 'REPO_NOT_FOUND',
  }
  const state = data?.indexStatus?.state
  const olderReady = hasPreviousReadyGuide(data) && !rejectedIndex
  if (state === 'ready' && !rejectedIndex) return {
    enabled: true,
    message: data.resultStale ? 'Analysis may be out of date. Answers reflect the indexed commit shown with each answer.' : 'Repository index ready.',
  }
  if (state === 'pending') return {
    enabled: olderReady,
    message: olderReady ? 'Updating index… Chat can use the older ready index.' + (timedOut ? ' Automatic checks have stopped; check again later.' : '') :
      'RepoInsight is still preparing this repository for chat. Try again in a few minutes.' + (timedOut ? ' Automatic checks have stopped.' : ''),
  }
  if (state === 'failed') return {
    enabled: olderReady,
    message: olderReady ? 'The latest indexing attempt failed. Chat can use the older ready index.' :
      "We couldn't index this repository for chat. The risk analysis is still available.",
  }
  if (state === 'not_indexed') return { enabled: false, message: "Indexing hasn't started for this repository yet." }
  if (rejectedIndex) return { enabled: false, message: 'Chat reported no ready index. Check onboarding status again.' }
  return { enabled: false, message: 'Unexpected onboarding response. Check again.' }
}

export function chatErrorMessage(error) {
  const seconds = error?.retryAfterSeconds
  const retry = Number.isFinite(seconds) && seconds > 0 ? ` Try again after ${Math.ceil(seconds)} seconds.` : ' Try again later.'
  // Chat-disabled can be a plain Spring 404 without a RepoInsight code.
  if (error?.status === 404 && (!error.code || error.code === 'UNKNOWN_ERROR')) {
    return 'Chat is unavailable on this backend (HTTP 404). It may be disabled or the endpoint may be missing. Check with the backend team.'
  }
  switch (error?.code) {
    case 'BAD_PARAMETER': return 'Enter a question between 1 and 2000 characters.'
    case 'REPO_NOT_FOUND': return 'Analyse this repository first.'
    case 'REPO_NOT_INDEXED': return 'No ready index is available for chat. Check onboarding status.'
    case 'REPO_TOO_LARGE': return 'This repository is too large for Chat. Risk analysis is still available.'
    case 'RATE_LIMITED': return 'Too many requests.' + retry
    case 'LLM_UNAVAILABLE': return 'The AI service is currently unavailable.' + retry
    case 'UNAUTHORIZED': return 'Sign in to continue.'
    case 'FORBIDDEN': return 'You do not have access to this repository.'
    default: return 'Unable to answer the question. Check the backend connection and try again.'
  }
}

export function validQuestion(question) {
  return typeof question === 'string' && question.trim().length > 0 && question.trim().length <= 2000
}
