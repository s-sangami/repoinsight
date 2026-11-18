
import { useEffect, useState } from 'react'
import Loader from '../components/Loader'
import { Link, useNavigate } from 'react-router-dom'
import {
  API_BASE_URL,
  getInstallations,
} from '../api/client'

export default function Installed() {
  const navigate = useNavigate()

  const [installations, setInstallations] = useState([])
  const [truncated, setTruncated] = useState(false)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState(null)

  useEffect(() => {
    let active = true

    async function loadInstallations() {
      try {
        const data = await getInstallations()

        if (active) {
          setInstallations(data.installations || [])
          setTruncated(Boolean(data.truncated))
          setError(null)
        }
      } catch (err) {
        if (active) {
          setError(err)
        }
      } finally {
        if (active) {
          setLoading(false)
        }
      }
    }

    loadInstallations()

    return () => {
      active = false
    }
  }, [])

  function openRepository(fullName) {
    const [owner, ...repoParts] = fullName.split('/')
    const repo = repoParts.join('/')

    if (owner && repo) {
      navigate(
        `/settings/${encodeURIComponent(owner)}/${encodeURIComponent(repo)}`
      )
    }
  }

  if (loading) {
    return (
      <Loader text="Loading your GitHub repositories..." />
    )
  }

  if (error?.status === 401) {
    return (
      <div className="card mx-auto mt-12 max-w-xl p-8 text-center">
        <h1 className="text-2xl font-bold tracking-tight mb-3">
          Sign in required
        </h1>

        <p className="text-muted mb-6">
          Your GitHub session is missing or has expired.
          Please sign in again to view your repositories.
        </p>

        <a
          href={`${API_BASE_URL}/auth/github/login`}
          className="btn btn-dark"
        >
          Sign in with GitHub
        </a>
      </div>
    )
  }

  if (error) {
    return (
      <div className="card mx-auto mt-12 max-w-xl p-8 text-center">
        <h1 className="text-2xl font-bold tracking-tight mb-3">
          Could not load repositories
        </h1>

        <p className="text-red-600 mb-6">
          {error.message || 'Something went wrong.'}
        </p>

        <button
          onClick={() => window.location.reload()}
          className="btn btn-primary"
        >
          Try again
        </button>
      </div>
    )
  }

  return (
    <div className="mx-auto w-full max-w-5xl px-4 py-8 md:px-6 md:py-10">
      <div className="mb-8">
        <h1 className="page-title mb-2">
          Your GitHub repositories
        </h1>

        <p className="text-muted">
          Select a repository to open its RepoInsight settings.
        </p>
      </div>

      {installations.length === 0 ? (
        <div className="card p-10 text-center">
          <h2 className="text-xl font-semibold mb-2">
            No installations found
          </h2>

          <p className="text-muted mb-5">
            No GitHub App installations or repositories were found
            for your account.
          </p>

          <Link
            to="/"
            className="link"
          >
            Back to home
          </Link>
        </div>
      ) : (
        <div className="space-y-6">
          {installations.map((installation) => (
            <section
              key={installation.installationId}
              className="card p-5 md:p-6"
            >
              <div className="flex flex-wrap items-center justify-between gap-3 mb-5">
                <div>
                  <p className="text-xs font-medium text-muted">
                    GitHub account
                  </p>

                  <h2 className="text-xl font-semibold">
                    {installation.account}
                  </h2>
                </div>

                <span className="rounded-full bg-brand-50 px-3 py-1 text-xs font-semibold text-brand-700">
                  {installation.repositories.length} repositories
                </span>
              </div>

              {installation.repositories.length === 0 ? (
                <p className="text-muted text-sm">
                  No repositories available under this installation.
                </p>
              ) : (
                <div className="space-y-3">
                  {installation.repositories.map((fullName) => (
                    <div
                      key={fullName}
                      className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-line p-4 transition hover:border-brand-300 hover:bg-brand-50/40"
                    >
                      <div>
                        <p className="font-medium text-ink">
                          {fullName.split('/').slice(1).join('/')}
                        </p>

                        <p className="text-xs text-muted">
                          {fullName}
                        </p>
                      </div>

                      <button
                        onClick={() => openRepository(fullName)}
                        className="btn btn-primary !py-2"
                      >
                        Open settings
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </section>
          ))}
        </div>
      )}

      {truncated && (
        <p className="mt-5 text-sm text-amber-700">
          Some repositories were omitted because the GitHub
          repository listing reached its display limit.
        </p>
      )}
    </div>
  )
}
