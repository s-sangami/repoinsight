
import { useCallback, useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { getAnalysis, invalidateAnalysis } from './client'

export default function useAnalysis() {
  const [params] = useSearchParams()
  const fromUrl = params.get('repo')

  let repo = fromUrl

  try {
    if (!fromUrl) {
      repo = sessionStorage.getItem('repo')
    }
  } catch {
    // Storage unavailable
  }

  const [result, setResult] = useState(null)
  const [revision, setRevision] = useState(0)

  useEffect(() => {
    if (fromUrl) {
      try {
        sessionStorage.setItem('repo', fromUrl)
      } catch {
        // Storage unavailable
      }
    }
  }, [fromUrl])

  useEffect(() => {
    let active = true

    getAnalysis(repo)
      .then((data) => {
        if (active) {
          setResult({
            repo,
            revision,
            data,
            error: '',
          })
        }
      })
      .catch((error) => {
        if (active) {
          setResult({
            repo,
            revision,
            data: null,
            error:
              error.message ||
              'Could not load this repository.',
          })
        }
      })

    return () => {
      active = false
    }
  }, [repo, revision])

  const reload = useCallback(() => {
    invalidateAnalysis(repo)
    setRevision((previous) => previous + 1)
  }, [repo])

  const current =
    result?.repo === repo &&
    result?.revision === revision
      ? result
      : null

  return {
    data: current?.data ?? null,
    loading: !current,
    error: current?.error ?? '',
    reload,
    repo,
  }
}
