
import { Link, useSearchParams } from 'react-router-dom'
import useAnalysis from '../api/useAnalysis'
import Loader from '../components/Loader'
import ErrorBox from '../components/ErrorBox'
import RiskBadge from '../components/RiskBadge'
import ChurnChart from '../components/ChurnChart'
import OwnershipChart from '../components/OwnershipChart'
import DependencyGraph from '../components/DependencyGraph'
import { ArrowLeftIcon } from '../components/ui/icons'

const RING = { low: '#22c55e', medium: '#f59e0b', high: '#ef4444' }

function ScoreRing({ score, level }) {
  const value = Math.min(100, Math.max(0, Number(score) || 0))
  const radius = 36
  const circumference = 2 * Math.PI * radius

  return (
    <div className="relative h-24 w-24 shrink-0">
      <svg viewBox="0 0 88 88" className="h-24 w-24 -rotate-90" aria-hidden="true">
        <circle cx="44" cy="44" r={radius} fill="none" stroke="#e2e8f0" strokeWidth="8" />
        <circle
          cx="44"
          cy="44"
          r={radius}
          fill="none"
          stroke={RING[level] || '#6366f1'}
          strokeWidth="8"
          strokeLinecap="round"
          strokeDasharray={circumference}
          strokeDashoffset={circumference - (circumference * value) / 100}
        />
      </svg>
      <span className="absolute inset-0 flex items-center justify-center font-mono text-xl font-bold">
        {score}
      </span>
    </div>
  )
}

export default function FileDetail() {
  const [params] = useSearchParams()
  const path = params.get('path')
  const { data, loading, error, reload } = useAnalysis()

  if (loading) {
    return <Loader text="Loading file details..." />
  }

  if (error) {
    return <ErrorBox message={error} onRetry={reload} />
  }

  const file = data.files.find((f) => f.path === path)

  if (!file) {
    return (
      <div className="card mx-auto mt-12 max-w-md p-8 text-center">
        <p className="font-semibold">File not found.</p>
        <Link to="/dashboard" className="btn btn-primary mt-5">
          Back to dashboard
        </Link>
      </div>
    )
  }

  return (
    <div className="page">
      <Link
        to="/dashboard"
        className="link inline-flex items-center gap-1.5 text-sm"
      >
        <ArrowLeftIcon className="h-4 w-4" />
        Back to dashboard
      </Link>

      <div className="card p-6 md:p-8">
        <div className="flex flex-col gap-6 sm:flex-row sm:items-center">
          <ScoreRing score={file.riskScore} level={file.riskLevel} />

          <div className="min-w-0">
            <h1 className="break-all text-xl font-bold tracking-tight md:text-2xl">
              {file.path}
            </h1>

            <div className="mt-3 flex flex-wrap items-center gap-3">
              <RiskBadge level={file.riskLevel} />
              <span className="text-sm text-muted">Potential risk score</span>
            </div>
          </div>
        </div>

        {file.reliable === false && (
          <div className="mt-5 rounded-xl border border-amber-300 bg-amber-50 p-3 text-sm text-amber-800">
            <strong>Limited history:</strong> This file’s risk analysis may be less reliable because there is not enough history.
          </div>
        )}

        <h2 className="section-title mb-3 mt-6">
          Why this file was flagged
        </h2>

        <ul className="space-y-2 text-sm text-slate-700">
          {file.reasons.map((r) => (
            <li key={r} className="flex gap-3">
              <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-brand-500" />
              <span>{r}</span>
            </li>
          ))}
        </ul>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <ChurnChart data={file.churnHistory} />
        <OwnershipChart data={file.ownership} />
      </div>

      <DependencyGraph file={file} />
    </div>
  )
}
