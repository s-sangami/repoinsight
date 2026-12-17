
import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { SearchIcon, AlertIcon, UsersIcon, NetworkIcon } from '../components/ui/icons'

import { GITHUB_APP_INSTALL_URL } from '../config'
import { USE_MOCK, invalidateAnalysis } from '../api/client'

const GITHUB_URL = /^https:\/\/github\.com\/[\w.-]+\/[\w.-]+\/?$/

const FEATURES = [
  {
    icon: AlertIcon,
    title: 'Risk scores',
    text: 'Every file gets a score, so you know which ones to review first.',
  },
  {
    icon: UsersIcon,
    title: 'Ownership and churn',
    text: 'See who changes a file and how often it changes.',
  },
  {
    icon: NetworkIcon,
    title: 'Files that change together',
    text: 'Spot hidden links between files before they cause bugs.',
  },
]

export default function InputPage() {
  const [url, setUrl] = useState('')
  const [error, setError] = useState('')
  const navigate = useNavigate()

  function handleSubmit(e) {
    e.preventDefault()
    const trimmed = url.trim()

    if (!GITHUB_URL.test(trimmed)) {
      setError('Enter a valid URL like https://github.com/owner/repo')
      return
    }

    setError('')
    invalidateAnalysis(trimmed)
    navigate(`/dashboard?repo=${encodeURIComponent(trimmed)}`)
  }

  return (
    <div className="mx-auto max-w-5xl px-4 py-14 md:px-6 md:py-24">
      <div className="mx-auto max-w-2xl text-center">
        <span className="inline-flex items-center gap-2 rounded-full border border-brand-200 bg-white/80 px-3.5 py-1.5 text-xs font-semibold text-brand-700 shadow-sm">
          <span className="h-1.5 w-1.5 rounded-full bg-brand-500" />
          AI-powered repository analysis
        </span>

        <h1 className="mt-6 text-4xl font-bold leading-tight tracking-tight md:text-6xl">
          Know which files to{' '}
          <span className="bg-linear-to-r from-brand-600 to-violet-600 bg-clip-text text-transparent">
            review first
          </span>
        </h1>

        <p className="mx-auto mt-5 max-w-xl text-base text-muted md:text-lg">
          Paste a GitHub repository to identify potentially risky files and
          understand code quality through AI-powered analysis.
        </p>

        <form
          onSubmit={handleSubmit}
          className="card mt-10 flex flex-col gap-2 p-2 sm:flex-row sm:items-center"
        >
          <div className="relative flex-1">
            <SearchIcon className="pointer-events-none absolute left-4 top-1/2 h-5 w-5 -translate-y-1/2 text-slate-400" />
            <input
              id="repository-url"
              name="repoUrl"
              type="text"
              value={url}
              onChange={(e) => setUrl(e.target.value)}
              placeholder="https://github.com/owner/repo"
              aria-label="GitHub repository URL"
              className="w-full rounded-xl bg-transparent py-3.5 pl-12 pr-4 text-sm outline-none placeholder:text-slate-400"
            />
          </div>

          <button type="submit" className="btn btn-primary !px-7 !py-3.5">
            Analyze
          </button>
        </form>

        <div className="mt-5 flex flex-wrap justify-center gap-3">
          <a href={GITHUB_APP_INSTALL_URL} target="_blank" rel="noopener noreferrer" className="btn btn-outline">Install RepoInsight</a>
          <Link to="/installed" className="btn btn-outline">My Repositories</Link>
        </div>
        {USE_MOCK && <p className="mt-3 text-sm text-muted">Demo mode: try pallets/flask, psf/requests, psf/black or expressjs/express. Results are offline fixtures.</p>}
        {error && (
          <p className="mt-3 text-sm font-medium text-red-600" role="alert">
            {error}
          </p>
        )}
      </div>

      <div className="mt-16 grid gap-4 md:grid-cols-3">
        {FEATURES.map(({ icon: Icon, title, text }) => (
          <div key={title} className="card p-6">
            <span className="flex h-10 w-10 items-center justify-center rounded-xl bg-brand-50 text-brand-600">
              <Icon />
            </span>
            <h2 className="mt-4 font-semibold">{title}</h2>
            <p className="mt-1 text-sm text-muted">{text}</p>
          </div>
        ))}
      </div>
    </div>
  )
}
