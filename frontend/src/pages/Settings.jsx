
import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import {
  API_BASE_URL,
  getRepoSettings,
  saveRepoSettings,
} from '../api/client'
import useAnalysis from '../api/useAnalysis'
import Loader from '../components/Loader'
import { GITHUB_APP_INSTALL_URL } from '../config'

const DEFAULT_SETTINGS = {
  highThreshold: 65,
  mutedFiles: [],
}

export default function Settings() {
  const { owner, repo } = useParams()
  const repoId = `${owner}/${repo}`

  const { data, loading: analysisLoading } = useAnalysis()

  const [highThreshold, setHighThreshold] = useState(65)
  const [mutedFiles, setMutedFiles] = useState([])
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const [accessError, setAccessError] = useState(null)

  // Load saved repository settings
  useEffect(() => {
    let active = true

    async function loadSettings() {
      try {
        setLoading(true)
        setError('')
        setAccessError(null)

        const settings = await getRepoSettings(owner, repo)

        if (active) {
          setHighThreshold(settings.highThreshold ?? 65)
          setMutedFiles(settings.mutedFiles ?? [])
        }
      } catch (err) {
        if (active) {
          if (err.status === 401 || err.status === 403) {
            setAccessError(err.status)
          } else {
            setError(
              err.message || 'Could not load repository settings.'
            )
          }
        }
      } finally {
        if (active) {
          setLoading(false)
        }
      }
    }

    loadSettings()

    return () => {
      active = false
    }
  }, [owner, repo])

  // Add or remove a muted file
  function toggleMutedFile(path) {
    setMutedFiles((current) =>
      current.includes(path)
        ? current.filter((file) => file !== path)
        : [...current, path]
    )
  }

  // Save settings
  async function handleSave() {
    try {
      setSaving(true)
      setMessage('')
      setError('')

      await saveRepoSettings(owner, repo, {
        highThreshold,
        mutedFiles,
      })

      setMessage('Settings saved successfully!')
    } catch (err) {
      setError(
        err.message || 'Could not save settings.'
      )
    } finally {
      setSaving(false)
    }
  }

  // Reset settings
  function handleReset() {
    setHighThreshold(DEFAULT_SETTINGS.highThreshold)
    setMutedFiles([...DEFAULT_SETTINGS.mutedFiles])
    setMessage('')
    setError('')
  }

  const files = data?.files || []
  const summary = data?.summary

  // Show loading screen
  if (loading) {
    return <Loader text="Checking access..." />
  }

  // 401 - Sign in required
  if (accessError === 401) {
    return (
      <div className="max-w-lg mx-auto p-6 mt-10 bg-white rounded-xl shadow text-center space-y-4">
        <h1 className="text-xl font-bold">Sign in required</h1>

        <p className="text-sm text-gray-600">
          Sign in with GitHub to open the settings for{' '}
          <span className="font-medium break-all">{repoId}</span>.
        </p>

        <a
          href={`${API_BASE_URL}/auth/github/login?repo=${encodeURIComponent(repoId)}`}
          className="bg-gray-900 text-white px-5 py-2.5 rounded-lg hover:bg-gray-800 inline-block"
        >
          Sign in with GitHub
        </a>
      </div>
    )
  }

  // 403 - Not a repository admin
  if (accessError === 403) {
    return (
      <div className="max-w-lg mx-auto p-6 mt-10 bg-white rounded-xl shadow text-center space-y-4">
        <h1 className="text-xl font-bold">Not a repository admin</h1>

        <p className="text-sm text-gray-600">
          Only a repository admin who has installed the app can change
          settings for{' '}
          <span className="font-medium break-all">{repoId}</span>.
        </p>

        <div className="flex flex-wrap justify-center gap-3">
          <a
            href={GITHUB_APP_INSTALL_URL}
            target="_blank"
            rel="noopener noreferrer"
            className="bg-blue-600 text-white px-5 py-2.5 rounded-lg hover:bg-blue-700"
          >
            Install RepoInsight
          </a>

          <Link
            to="/"
            className="border border-gray-300 px-5 py-2.5 rounded-lg hover:bg-gray-100"
          >
            Back to home
          </Link>
        </div>
      </div>
    )
  }

  return (
    <div className="max-w-5xl mx-auto p-4 md:p-6 space-y-6">

      {/* Page heading */}
      <div className="flex flex-wrap justify-between items-center gap-3">
        <div>
          <h1 className="text-2xl font-bold">
            Repository Settings
          </h1>

          <p className="text-sm text-gray-500 mt-1 break-all">
            {repoId}
          </p>
        </div>

        <Link
          to={`/dashboard?repo=${encodeURIComponent(
            data?.repo || repoId
          )}`}
          className="text-blue-600 hover:underline text-sm font-medium"
        >
          ← Back to Dashboard
        </Link>
      </div>

      {/* Error message */}
      {error && (
        <div className="bg-red-50 border border-red-200 text-red-700 p-3 rounded-lg">
          {error}
        </div>
      )}

      {/* Risk overview */}
      <section className="bg-white rounded-xl shadow p-5 space-y-3">
        <h2 className="text-lg font-semibold">
          Risk Overview
        </h2>

        {summary ? (
          <div className="grid grid-cols-2 md:grid-cols-3 gap-4">
            <div>
              <p className="text-sm text-gray-500">Files Scored</p>
              <p className="text-2xl font-bold">
                {summary.filesScored ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-gray-500">High Risk</p>
              <p className="text-2xl font-bold text-red-600">
                {summary.high ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-gray-500">Medium Risk</p>
              <p className="text-2xl font-bold text-yellow-600">
                {summary.medium ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-gray-500">Low Risk</p>
              <p className="text-2xl font-bold text-green-600">
                {summary.low ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-gray-500">Average Risk</p>
              <p className="text-2xl font-bold">
                {summary.averageRisk ?? 0}
              </p>
            </div>
          </div>
        ) : (
          <p className="text-sm text-gray-500">
            Risk summary will be displayed when analysis summary data is available.
          </p>
        )}
      </section>

      {/* High risk threshold */}
      <section className="bg-white rounded-xl shadow p-5 space-y-4">
        <div>
          <h2 className="text-lg font-semibold">
            High Risk Threshold
          </h2>

          <p className="text-sm text-gray-500 mt-1">
            Set the minimum score at which a file is considered high risk.
          </p>
        </div>

        <div className="flex items-center justify-between">
          <span className="text-sm text-gray-600">
            High risk starts at
          </span>

          <span className="text-2xl font-bold text-blue-600">
            {highThreshold}
          </span>
        </div>

        <input
          type="range"
          min="41"
          max="100"
          value={highThreshold}
          onChange={(e) =>
            setHighThreshold(Number(e.target.value))
          }
          className="w-full accent-blue-600"
        />

        <div className="flex justify-between text-xs text-gray-500">
          <span>41</span>
          <span>100</span>
        </div>

        <p className="text-sm text-gray-500">
          Medium risk threshold is fixed at 40.
        </p>
      </section>

      {/* Muted files */}
      <section className="bg-white rounded-xl shadow p-5 space-y-4">
        <div>
          <h2 className="text-lg font-semibold">
            Muted Files
          </h2>

          <p className="text-sm text-gray-500 mt-1">
            Select files that should be excluded from risk notifications.
          </p>
        </div>

        {analysisLoading ? (
          <p className="text-sm text-gray-500">
            Loading repository files...
          </p>
        ) : files.length > 0 ? (
          <div className="space-y-2 max-h-72 overflow-y-auto">
            {files.map((file) => (
              <label
                key={file.path}
                className="flex items-center gap-3 p-3 rounded-lg border border-gray-200 hover:bg-gray-50 cursor-pointer"
              >
                <input
                  type="checkbox"
                  checked={mutedFiles.includes(file.path)}
                  onChange={() => toggleMutedFile(file.path)}
                  className="accent-blue-600"
                />

                <span className="text-sm break-all">
                  {file.path}
                </span>
              </label>
            ))}
          </div>
        ) : (
          <p className="text-sm text-gray-500">
            No repository files available.
          </p>
        )}

        <p className="text-sm text-gray-500">
          {mutedFiles.length} file(s) selected
        </p>
      </section>

      {/* Save and reset */}
      <div className="flex flex-wrap items-center gap-3">
        <button
          onClick={handleSave}
          disabled={saving || loading}
          className="bg-blue-600 text-white px-5 py-2.5 rounded-lg hover:bg-blue-700 disabled:opacity-50"
        >
          {saving ? 'Saving...' : 'Save Settings'}
        </button>

        <button
          onClick={handleReset}
          disabled={saving}
          className="border border-gray-300 px-5 py-2.5 rounded-lg hover:bg-gray-100 disabled:opacity-50"
        >
          Reset
        </button>

        {message && (
          <p className="text-sm text-green-600">
            {message}
          </p>
        )}
      </div>

    </div>
  )
}
