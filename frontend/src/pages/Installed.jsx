
import { useEffect, useState } from 'react'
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
      <div className="min-h-[60vh] flex items-center justify-center">
        <p className="text-gray-500">
          Loading your GitHub repositories...
        </p>
      </div>
    )
  }

  if (error?.status === 401) {
    return (
      <div className="max-w-xl mx-auto text-center p-8 mt-12">
        <h1 className="text-2xl font-bold mb-3">
          Sign in required
        </h1>

        <p className="text-gray-600 mb-6">
          Your GitHub session is missing or has expired.
          Please sign in again to view your repositories.
        </p>

        <a
          href={`${API_BASE_URL}/auth/github/login`}
          className="inline-block bg-gray-900 text-white px-5 py-2.5 rounded-lg hover:bg-gray-800"
        >
          Sign in with GitHub
        </a>
      </div>
    )
  }

  if (error) {
    return (
      <div className="max-w-xl mx-auto text-center p-8 mt-12">
        <h1 className="text-2xl font-bold mb-3">
          Could not load repositories
        </h1>

        <p className="text-red-600 mb-6">
          {error.message || 'Something went wrong.'}
        </p>

        <button
          onClick={() => window.location.reload()}
          className="bg-blue-600 text-white px-5 py-2.5 rounded-lg hover:bg-blue-700"
        >
          Try again
        </button>
      </div>
    )
  }

  return (
    <div className="max-w-5xl mx-auto p-4 md:p-8">
      <div className="mb-8">
        <h1 className="text-3xl font-bold mb-2">
          Your GitHub repositories
        </h1>

        <p className="text-gray-600">
          Select a repository to open its RepoInsight settings.
        </p>
      </div>

      {installations.length === 0 ? (
        <div className="bg-white rounded-xl shadow-sm border p-8 text-center">
          <h2 className="text-xl font-semibold mb-2">
            No installations found
          </h2>

          <p className="text-gray-500 mb-5">
            No GitHub App installations or repositories were found
            for your account.
          </p>

          <Link
            to="/"
            className="text-blue-600 hover:underline"
          >
            Back to home
          </Link>
        </div>
      ) : (
        <div className="space-y-6">
          {installations.map((installation) => (
            <section
              key={installation.installationId}
              className="bg-white rounded-xl border shadow-sm p-5 md:p-6"
            >
              <div className="flex flex-wrap items-center justify-between gap-3 mb-5">
                <div>
                  <p className="text-xs text-gray-500 uppercase tracking-wide">
                    GitHub account
                  </p>

                  <h2 className="text-xl font-semibold">
                    {installation.account}
                  </h2>
                </div>

                <span className="text-sm text-gray-500">
                  {installation.repositories.length} repositories
                </span>
              </div>

              {installation.repositories.length === 0 ? (
                <p className="text-gray-500 text-sm">
                  No repositories available under this installation.
                </p>
              ) : (
                <div className="space-y-3">
                  {installation.repositories.map((fullName) => (
                    <div
                      key={fullName}
                      className="flex flex-wrap items-center justify-between gap-3 border rounded-lg p-4 hover:border-blue-300 transition"
                    >
                      <div>
                        <p className="font-medium text-gray-900">
                          {fullName.split('/').slice(1).join('/')}
                        </p>

                        <p className="text-xs text-gray-500">
                          {fullName}
                        </p>
                      </div>

                      <button
                        onClick={() => openRepository(fullName)}
                        className="bg-blue-600 text-white px-4 py-2 rounded-lg text-sm hover:bg-blue-700"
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
