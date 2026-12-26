
import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import {
  API_BASE_URL,
  getAnalysis,
  USE_MOCK,
  getRepoSettings,
  saveRepoSettings,
} from '../api/client'
import Loader from '../components/Loader'
import { GITHUB_APP_INSTALL_URL } from '../config'

const DEFAULT_SETTINGS = {
  highThreshold: 65,
  mutedFiles: [],
}

export default function Settings() {
  const { owner, repo } = useParams()
  const repoId = `${owner}/${repo}`

  const [analysisResult, setAnalysisResult] = useState(null)
  const data = analysisResult?.repoId === repoId ? analysisResult.data : null
  const analysisLoading = analysisResult?.repoId !== repoId
  useEffect(() => {
    let active = true
    getAnalysis(`https://github.com/${owner}/${repo}`).then(data => {
      if (active) setAnalysisResult({ repoId, data })
    }).catch(() => {
      if (active) setAnalysisResult({ repoId, data: null })
    })
    return () => { active = false }
  }, [owner, repo, repoId])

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
  const summary = data?.summary ?? (data && files.length ? {
    filesScored: files.length,
    high: files.filter(f => f.riskLevel === 'high').length,
    medium: files.filter(f => f.riskLevel === 'medium').length,
    low: files.filter(f => f.riskLevel === 'low').length,
    averageRisk: files.reduce((sum, f) => sum + Number(f.riskScore || 0), 0) / files.length,
  } : null)

  // Show loading screen
  if (loading) {
    return <Loader text="Checking access..." />
  }

  // 401 - Sign in required
  if (accessError === 401) {
    return (
      <div className="card mx-auto mt-12 max-w-lg space-y-4 p-8 text-center">
        <h1 className="text-xl font-bold">Sign in required</h1>

        <p className="text-sm text-muted">
          Sign in with GitHub to open the settings for{' '}
          <span className="font-medium break-all">{repoId}</span>.
        </p>

        <a
          href={`${API_BASE_URL}/auth/github/login?repo=${encodeURIComponent(repoId)}`}
          className="btn btn-dark"
        >
          Sign in with GitHub
        </a>
      </div>
    )
  }

  // 403 - Not a repository admin
  if (accessError === 403) {
    return (
      <div className="card mx-auto mt-12 max-w-lg space-y-4 p-8 text-center">
        <h1 className="text-xl font-bold">Not a repository admin</h1>

        <p className="text-sm text-muted">
          Only a repository admin who has installed the app can change
          settings for{' '}
          <span className="font-medium break-all">{repoId}</span>.
        </p>

        <div className="flex flex-wrap justify-center gap-3">
          <a
            href={GITHUB_APP_INSTALL_URL}
            target="_blank"
            rel="noopener noreferrer"
            className="btn btn-primary"
          >
            Install RepoInsight
          </a>

          <Link
            to="/"
            className="btn btn-outline"
          >
            Back to home
          </Link>
        </div>
      </div>
    )
  }

  return (
    <div className="mx-auto w-full max-w-5xl space-y-6 px-4 py-8 md:px-6 md:py-10">

      {/* Page heading */}
      <div className="flex flex-wrap justify-between items-center gap-3">
        <div>
          <h1 className="page-title">
            Repository Settings
          </h1>

          <p className="text-sm text-muted mt-1 break-all">
            {repoId}
          </p>
        </div>

        <Link
          to={`/dashboard?repo=${encodeURIComponent(
            `https://github.com/${repoId}`
          )}`}
          className="link text-sm"
        >
          ← Back to Dashboard
        </Link>
      </div>

      {/* Error message */}
      {error && (
        <div className="rounded-xl border border-red-200 bg-red-50 p-3 text-sm text-red-700">
          {error}
        </div>
      )}

      {USE_MOCK && <p className="text-sm text-muted">Demo mode: settings are stored locally; risk overview shows fixture scores, not recalculated settings.</p>}
      {/* Risk overview */}
      <section className="card space-y-3 p-6">
        <h2 className="text-lg font-semibold">
          Risk Overview
        </h2>

        {summary ? (
          <div className="grid grid-cols-2 md:grid-cols-3 gap-4">
            <div>
              <p className="text-sm text-muted">Files Scored</p>
              <p className="text-2xl font-bold">
                {summary.filesScored ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-muted">High Risk</p>
              <p className="text-2xl font-bold text-red-600">
                {summary.high ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-muted">Medium Risk</p>
              <p className="text-2xl font-bold text-amber-600">
                {summary.medium ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-muted">Low Risk</p>
              <p className="text-2xl font-bold text-green-600">
                {summary.low ?? 0}
              </p>
            </div>

            <div>
              <p className="text-sm text-muted">Average Risk</p>
              <p className="text-2xl font-bold">
                {Number(summary.averageRisk ?? 0).toFixed(1)}
              </p>
            </div>
          </div>
        ) : (
          <p className="text-sm text-muted">
            {analysisLoading ? 'Loading risk summary...' : 'No existing analysis summary available for this repository.'}
          </p>
        )}
      </section>

      {/* High risk threshold */}
      <section className="card space-y-4 p-6">
        <div>
          <h2 className="text-lg font-semibold">
            High Risk Threshold
          </h2>

          <p className="text-sm text-muted mt-1">
            Set the minimum score at which a file is considered high risk.
          </p>
        </div>

        <div className="flex items-center justify-between">
          <span className="text-sm text-muted">
            High risk starts at
          </span>

          <span className="text-2xl font-bold text-brand-600">
            {highThreshold}
          </span>
        </div>

        <input
          id="high-risk-threshold"
          name="highThreshold"
          aria-label="High risk threshold"
          type="range"
          min="41"
          max="100"
          value={highThreshold}
          onChange={(e) =>
            setHighThreshold(Number(e.target.value))
          }
          className="w-full accent-brand-600"
        />

        <div className="flex justify-between text-xs text-muted">
          <span>41</span>
          <span>100</span>
        </div>

        <p className="text-sm text-muted">
          Medium risk threshold is fixed at 40.
        </p>
      </section>

      {/* Muted files */}
      <section className="card space-y-4 p-6">
        <div>
          <h2 className="text-lg font-semibold">
            Muted Files
          </h2>

          <p className="text-sm text-muted mt-1">
            Select files that should be excluded from risk notifications.
          </p>
        </div>

        {analysisLoading ? (
          <p className="text-sm text-muted">
            Loading repository files...
          </p>
        ) : files.length > 0 ? (
          <div className="space-y-2 max-h-72 overflow-y-auto">
            {files.map((file) => (
              <label
                key={file.path}
                className="flex cursor-pointer items-center gap-3 rounded-xl border border-line p-3 transition hover:border-brand-200 hover:bg-brand-50/50"
              >
                <input
                  name="mutedFiles"
                  value={file.path}
                  type="checkbox"
                  checked={mutedFiles.includes(file.path)}
                  onChange={() => toggleMutedFile(file.path)}
                  className="accent-brand-600"
                />

                <span className="text-sm break-all">
                  {file.path}
                </span>
              </label>
            ))}
          </div>
        ) : (
          <p className="text-sm text-muted">
            No analysed files available for this repository.
          </p>
        )}

        {mutedFiles.filter(path => !files.some(file => file.path === path)).map(path => (
          <label key={path} className="flex items-center gap-2 text-sm break-all">
            <input
              name="mutedFiles"
              value={path}
              type="checkbox"
              checked
              onChange={() => toggleMutedFile(path)}
            />
            {path} (saved; not in current file list)
          </label>
        ))}
        <p className="text-sm text-muted">
          {mutedFiles.length} file(s) selected
        </p>
      </section>

      {/* Save and reset */}
      <div className="flex flex-wrap items-center gap-3">
        <button
          onClick={handleSave}
          disabled={saving || loading}
          className="btn btn-primary"
        >
          {saving ? 'Saving...' : 'Save Settings'}
        </button>

        <button
          onClick={handleReset}
          disabled={saving}
          className="btn btn-outline"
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
