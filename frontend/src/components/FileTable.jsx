
import { useState } from 'react'
import { Link } from 'react-router-dom'
import RiskBadge from './RiskBadge'

const BAR = {
  low: 'bg-green-500',
  medium: 'bg-amber-500',
  high: 'bg-red-500',
}

function LimitedHistoryBadge() {
  return (
    <span className="inline-block rounded-md bg-slate-100 px-2 py-1 text-xs text-slate-500">
      Limited history
    </span>
  )
}

function FilePath({ path }) {
  const cut = path.lastIndexOf('/')
  const dir = cut >= 0 ? path.slice(0, cut + 1) : ''
  const name = cut >= 0 ? path.slice(cut + 1) : path

  return (
    <>
      <span className="text-slate-400">{dir}</span>
      <span className="font-semibold">{name}</span>
    </>
  )
}

function ScoreBar({ score, level }) {
  const width = Math.min(100, Math.max(0, Number(score) || 0))

  return (
    <div className="flex items-center gap-3">
      <span className="w-9 font-mono text-sm font-semibold">{score}</span>
      <div className="h-1.5 w-24 overflow-hidden rounded-full bg-slate-100">
        <div
          className={`h-full rounded-full ${BAR[level] || 'bg-slate-400'}`}
          style={{ width: `${width}%` }}
        />
      </div>
    </div>
  )
}

export default function FileTable({ files }) {
  const [sortKey, setSortKey] = useState('riskScore')
  const [asc, setAsc] = useState(false)

  const sorted = [...files].sort((a, b) => {
    const x = a[sortKey]
    const y = b[sortKey]
    const result = typeof x === 'string' ? x.localeCompare(y) : x - y
    return asc ? result : -result
  })

  function toggleSort(key) {
    if (key === sortKey) {
      setAsc(!asc)
    } else {
      setSortKey(key)
      setAsc(false)
    }
  }

  const arrow = (key) =>
    key === sortKey ? (asc ? ' ▲' : ' ▼') : ''

  const detailLink = (path) =>
    `/file?path=${encodeURIComponent(path)}`

  if (files.length === 0) {
    return (
      <p className="card p-8 text-center text-muted">
        No files match this filter.
      </p>
    )
  }

  return (
    <>
      {/* Mobile: sort controls and cards */}
      <div className="space-y-3 md:hidden">
        <div className="flex gap-2">
          <select
            id="file-sort"
            name="fileSort"
            aria-label="Sort files"
            value={sortKey}
            onChange={(event) => setSortKey(event.target.value)}
            className="input flex-1 !py-2"
          >
            <option value="riskScore">Sort by score</option>
            <option value="path">Sort by name</option>
          </select>

          <button
            onClick={() => setAsc(!asc)}
            className="btn btn-outline !py-2"
          >
            {asc ? 'Ascending ▲' : 'Descending ▼'}
          </button>
        </div>

        <ul className="space-y-3">
          {sorted.map((file) => (
            <li key={file.path} className="card p-4">
              <Link
                to={detailLink(file.path)}
                className="link break-all text-sm"
              >
                <FilePath path={file.path} />
              </Link>

              <div className="mt-3 flex flex-wrap items-center justify-between gap-2">
                <ScoreBar score={file.riskScore} level={file.riskLevel} />
                <RiskBadge level={file.riskLevel} />
              </div>

              {file.reliable === false && (
                <div className="mt-2">
                  <LimitedHistoryBadge />
                </div>
              )}
            </li>
          ))}
        </ul>
      </div>

      {/* Tablet and desktop: table */}
      <div className="card hidden overflow-x-auto md:block">
        <table className="min-w-full text-sm">
          <thead className="bg-slate-50 text-left text-xs font-semibold text-slate-500">
            <tr>
              <th
                className="cursor-pointer p-4 hover:text-ink"
                onClick={() => toggleSort('path')}
              >
                File{arrow('path')}
              </th>

              <th
                className="cursor-pointer whitespace-nowrap p-4 hover:text-ink"
                onClick={() => toggleSort('riskScore')}
              >
                Potential risk score{arrow('riskScore')}
              </th>

              <th className="p-4">Level</th>
              <th className="p-4">History</th>
            </tr>
          </thead>

          <tbody>
            {sorted.map((file) => (
              <tr
                key={file.path}
                className="border-t border-line transition hover:bg-brand-50/40"
              >
                <td className="max-w-lg p-4">
                  <Link
                    to={detailLink(file.path)}
                    className="link break-all"
                    title={file.path}
                  >
                    <FilePath path={file.path} />
                  </Link>
                </td>

                <td className="p-4">
                  <ScoreBar score={file.riskScore} level={file.riskLevel} />
                </td>

                <td className="p-4">
                  <RiskBadge level={file.riskLevel} />
                </td>

                <td className="p-4">
                  {file.reliable === false && (
                    <LimitedHistoryBadge />
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  )
}
