
import { useState } from 'react'
import { Link } from 'react-router-dom'
import useAnalysis from '../api/useAnalysis'
import { USE_MOCK } from '../api/client'
import RiskDistribution from '../components/RiskDistribution'
import FileTable from '../components/FileTable'
import RiskBadge from '../components/RiskBadge'
import Loader from '../components/Loader'
import ErrorBox from '../components/ErrorBox'
import { FilesIcon, AlertIcon, GaugeIcon, InfoIcon, CogIcon } from '../components/ui/icons'

const PAGE_SIZE = 50

const TONES = {
  brand: 'bg-brand-50 text-brand-600',
  red: 'bg-red-50 text-red-600',
  violet: 'bg-violet-50 text-violet-600',
}

function StatCard({ label, value, icon: Icon, tone = 'brand' }) {
  return (
    <div className="card flex items-center gap-4 p-5">
      <span className={`flex h-11 w-11 shrink-0 items-center justify-center rounded-xl ${TONES[tone]}`}>
        <Icon />
      </span>
      <div>
        <p className="text-sm text-muted">{label}</p>
        <p className="text-2xl font-bold tracking-tight">{value ?? 0}</p>
      </div>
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
    <div className="page">
      <div className="relative overflow-hidden rounded-2xl bg-linear-to-br from-brand-700 via-brand-600 to-violet-600 p-6 text-white shadow-card md:p-8">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="min-w-0">
            <p className="text-sm font-medium text-brand-100">Repository analysis</p>
            <h1 className="mt-1 break-all text-2xl font-bold tracking-tight md:text-3xl">
              {data.repo}
            </h1>
            <p className="mt-2 text-sm text-brand-100">
              Scores show potential areas of concern, not guaranteed bugs.
            </p>
          </div>

          {settingsPath && (
            <Link
              to={settingsPath}
              className="btn border border-white/30 bg-white/10 text-white backdrop-blur hover:bg-white/20"
            >
              <CogIcon className="h-4 w-4" />
              Repository Settings
            </Link>
          )}
        </div>
      </div>

      {USE_MOCK && <p className="text-sm text-muted">Demo mode: offline fixture scores, not live repository analysis.</p>}
      {files.length < 10 && (
        <div
          role="status"
          className="flex gap-3 rounded-2xl border border-brand-200 bg-brand-50 p-4 text-sm text-brand-800"
        >
          <InfoIcon className="mt-0.5 h-5 w-5 shrink-0" />
          <div>
            <p className="font-semibold">Small repository notice</p>
            <p>Risk levels are relative within this small set.</p>
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 gap-4 sm:grid-cols-3">
        <StatCard
          label="Files scored"
          value={summary.filesScored}
          icon={FilesIcon}
          tone="brand"
        />
        <StatCard
          label="High-risk files"
          value={summary.high}
          icon={AlertIcon}
          tone="red"
        />
        <StatCard
          label="Average risk score"
          value={Number(summary.averageRisk || 0).toFixed(1)}
          icon={GaugeIcon}
          tone="violet"
        />
      </div>

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-5">
        <div className="lg:col-span-3">
          <RiskDistribution
            summary={summary}
            activeLevel={level}
            onSelect={setLevel}
          />
        </div>

        <div className="card p-5 md:p-6 lg:col-span-2">
          <h2 className="section-title">Review these first</h2>
          <p className="page-sub mt-1">The three highest scores.</p>

          <ol className="mt-4 space-y-3">
            {top3.map((file, index) => (
              <li
                key={file.path}
                className="flex items-center justify-between gap-3 rounded-xl border border-line p-3 transition hover:border-brand-200 hover:bg-brand-50/40"
              >
                <div className="flex min-w-0 items-center gap-3">
                  <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-brand-50 text-xs font-bold text-brand-700">
                    {index + 1}
                  </span>
                  <Link
                    to={`/file?path=${encodeURIComponent(file.path)}`}
                    className="link break-all text-sm"
                  >
                    {file.path}
                  </Link>
                </div>

                <div className="flex shrink-0 flex-col items-end gap-1">
                  <span className="font-mono text-sm font-semibold">
                    {file.riskScore}
                  </span>
                  <RiskBadge level={file.riskLevel} />
                </div>
              </li>
            ))}
          </ol>
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3">
        <select
         id="risk-level-filter"
         name="riskLevel"
         aria-label="Filter by risk level"
         value={level}
          onChange={(event) => {
            setLevel(event.target.value)
            setVisibleCount(PAGE_SIZE)
          }}
          className="input !w-full sm:!w-auto"
        >
          <option value="all">All risk levels</option>
          <option value="high">High</option>
          <option value="medium">Medium</option>
          <option value="low">Low</option>
        </select>

        <span className="text-sm text-muted">
          Showing {displayedFiles.length} of {visible.length} files
        </span>
      </div>

      <FileTable files={displayedFiles} />

      {displayedFiles.length < visible.length && (
        <div className="text-center">
          <button
            type="button"
            onClick={() => setVisibleCount((count) => count + PAGE_SIZE)}
            className="btn btn-outline"
          >
            Show more files
          </button>
        </div>
      )}
    </div>
  )
}
