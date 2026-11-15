
import { useState } from 'react'
import { Link } from 'react-router-dom'
import useAnalysis from '../api/useAnalysis'
import RiskDistribution from '../components/RiskDistribution'
import FileTable from '../components/FileTable'
import RiskBadge from '../components/RiskBadge'
import Loader from '../components/Loader'
import ErrorBox from '../components/ErrorBox'

const PAGE_SIZE = 50

function StatCard({ label, value }) {
  return (
    <div className="bg-white rounded-lg shadow p-4">
      <p className="text-sm text-gray-500">{label}</p>
      <p className="text-2xl font-bold">{value ?? 0}</p>
    </div>
  )
}

function getRepoParts(repoValue) {
  if (!repoValue) return []

  const cleaned = String(repoValue)
    .replace(/^https?:\/\/github\.com\//i, '')
    .replace(/\.git$/i, '')
    .replace(/\/+$/, '')

  return cleaned.split('/').filter(Boolean).slice(0, 2)
}

function getSummary(data, files) {
  if (data.summary) return data.summary

  // Fallback for older mock data that does not contain summary.
  const high = files.filter((file) => file.riskLevel === 'high').length
  const medium = files.filter((file) => file.riskLevel === 'medium').length
  const low = files.filter((file) => file.riskLevel === 'low').length
  const unreliable = files.filter((file) => file.reliable === false).length

  const averageRisk = files.length
    ? files.reduce((total, file) => total + (Number(file.riskScore) || 0), 0) / files.length
    : 0

  return {
    filesScored: files.length,
    high,
    medium,
    low,
    unreliable,
    averageRisk,
  }
}

export default function Dashboard() {
  const { data, loading, error, reload } = useAnalysis()
  const [level, setLevel] = useState('all')
  const [visibleCount, setVisibleCount] = useState(PAGE_SIZE)

  if (loading) return <Loader />
  if (error) return <ErrorBox message={error} onRetry={reload} />

  if (!data || !Array.isArray(data.files) || data.files.length === 0) {
    return (
      <ErrorBox message="No analyzable files were found for this repository." />
    )
  }

  const files = data.files
  const summary = getSummary(data, files)
  const repoParts = getRepoParts(data.repo)

  const settingsPath =
    repoParts.length === 2
      ? `/settings/${encodeURIComponent(repoParts[0])}/${encodeURIComponent(repoParts[1])}`
      : null

  const visible =
    level === 'all'
      ? files
      : files.filter((file) => file.riskLevel === level)

  const displayedFiles = visible.slice(0, visibleCount)

  const top3 = [...files]
    .sort((a, b) => b.riskScore - a.riskScore)
    .slice(0, 3)

  return (
    <div className="max-w-6xl mx-auto p-4 md:p-6 space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold break-all">
            {data.repo}
          </h1>
          <p className="text-sm text-gray-500">
            Scores show potential areas of concern, not guaranteed bugs.
          </p>
        </div>

        {settingsPath && (
          <Link
            to={settingsPath}
            className="border border-blue-600 text-blue-600 px-4 py-2 rounded text-sm hover:bg-blue-50"
          >
            Repository Settings
          </Link>
        )}
      </div>

      {files.length < 10 && (
        <div
          role="status"
          className="rounded-lg border border-blue-200 bg-blue-50 p-3 text-sm text-blue-800"
        >
          <p className="font-semibold">Small repository notice</p>
          <p>
            Risk levels are relative within this small set.
          </p>
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-3 gap-4">
        <div className="grid grid-cols-1 sm:grid-cols-3 lg:grid-cols-1 gap-4">
          <StatCard
            label="Files scored"
            value={summary.filesScored}
          />
          <StatCard
            label="High-risk files"
            value={summary.high}
          />
          <StatCard
            label="Average risk score"
            value={Number(summary.averageRisk || 0).toFixed(1)}
          />
        </div>

        <div className="lg:col-span-2">
          <RiskDistribution
            summary={summary}
            activeLevel={level}
            onSelect={setLevel}
          />
        </div>
      </div>

      <div className="bg-white rounded-lg shadow p-4">
        <h2 className="text-lg font-semibold mb-2">
          Review these first
        </h2>

        <ul className="divide-y">
          {top3.map((file) => (
            <li
              key={file.path}
              className="py-2 flex items-center justify-between gap-3"
            >
              <Link
                to={`/file?path=${encodeURIComponent(file.path)}`}
                className="text-blue-600 hover:underline text-sm break-all"
              >
                {file.path}
              </Link>

              <div className="flex items-center gap-2 shrink-0">
                <span className="font-mono text-sm">
                  {file.riskScore}
                </span>
                <RiskBadge level={file.riskLevel} />
              </div>
            </li>
          ))}
        </ul>
      </div>

      <div className="flex flex-wrap items-center gap-3">
        <select
          value={level}
          onChange={(event) => {
            setLevel(event.target.value)
            setVisibleCount(PAGE_SIZE)
          }}
          className="border rounded px-3 py-2 bg-white w-full sm:w-auto"
        >
          <option value="all">All risk levels</option>
          <option value="high">High</option>
          <option value="medium">Medium</option>
          <option value="low">Low</option>
        </select>

        <span className="text-sm text-gray-500">
          Showing {displayedFiles.length} of {visible.length} files
        </span>
      </div>

      <FileTable files={displayedFiles} />

      {displayedFiles.length < visible.length && (
        <div className="text-center">
          <button
            type="button"
            onClick={() => setVisibleCount((count) => count + PAGE_SIZE)}
            className="border border-blue-600 text-blue-600 hover:bg-blue-50 px-5 py-2 rounded text-sm"
          >
            Show more files
          </button>
        </div>
      )}
    </div>
  )
}
