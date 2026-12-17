import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { getOnboarding } from './client'
import { parseRepoId } from './repoId'

export default function useOnboarding() {
  const [params] = useSearchParams()
  let selected = params.get('repo')
  try { selected ||= sessionStorage.getItem('repo') } catch { /* unavailable */ }
  const parsed = parseRepoId(selected)
  const repo = parsed ? `${parsed.owner}/${parsed.repo}` : null
  const [revision, setRevision] = useState(0)
  const [result, setResult] = useState(null)
  useEffect(() => {
    if (!repo) return
    const controller = new AbortController()
    let timer
    const [owner, name] = repo.split('/')
    async function load(attempt = 0) {
      try {
        const data = await getOnboarding(owner, name, {signal:controller.signal, attempt})
        if (controller.signal.aborted) return
        setResult(previous => ({
          repo, revision, data,
          previouslyReady: data?.indexStatus?.state === 'ready' ||
            (['pending', 'failed'].includes(data?.indexStatus?.state) && previous?.repo === repo && previous.previouslyReady === true),
          timedOut: data?.indexStatus?.state === 'pending' && attempt >= 59,
        }))
        if (data?.indexStatus?.state === 'pending' && attempt < 59) timer = setTimeout(() => load(attempt + 1), 3000)
      } catch (error) {
        if (!controller.signal.aborted) setResult({repo, revision, error})
      }
    }
    load()
    return () => { controller.abort(); clearTimeout(timer) }
  }, [repo, revision])
  const current = result?.repo === repo && result?.revision === revision ? result : null
  return {repo, revision, data:current?.data, error:current?.error, timedOut:current?.timedOut,
    previouslyReady: current?.previouslyReady === true, loading:Boolean(repo && !current),
    reload:() => setRevision(v => v+1),
    invalidateReady:() => setResult(previous => previous?.repo === repo ? {...previous, previouslyReady:false} : previous),
  }
}
