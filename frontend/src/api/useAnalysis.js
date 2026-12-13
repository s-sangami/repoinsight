import { useCallback, useEffect, useRef, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { getAnalysis } from './client'

export default function useAnalysis() {
  const [params] = useSearchParams()
  const fromUrl = params.get('repo')
  let repo = fromUrl
  try {
    if (fromUrl) sessionStorage.setItem('repo', fromUrl)
    else repo = sessionStorage.getItem('repo')
  } catch { /* storage unavailable */ }
  const [result, setResult] = useState(null)
  const request = useRef(0)
  const load = useCallback(() => {
    const id = ++request.current
    setResult({ repo, loading: true, data: null, error: '' })
    getAnalysis(repo).then(data => {
      if (request.current === id) setResult({ repo, data, loading: false, error: '' })
    }).catch(e => {
      if (request.current === id) setResult({ repo, data: null, loading: false, error: e.message || 'Could not load this repository.' })
    })
  }, [repo])
  useEffect(() => {
    load()
    return () => { request.current++ }
  }, [load])
  const current = result?.repo === repo ? result : null
  return { data: current?.data ?? null, loading: current?.loading ?? true, error: current?.error ?? '', reload: load, repo }
}
