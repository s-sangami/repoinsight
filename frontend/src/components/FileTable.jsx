
import { useState } from 'react'
import { Link } from 'react-router-dom'
import RiskBadge from './RiskBadge'

function LimitedHistoryBadge() {
  return (
    <span className="inline-block text-xs text-gray-500 bg-gray-100 rounded px-2 py-1">
      Limited history
    </span>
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
      <p className="bg-white rounded-lg shadow p-6 text-gray-500">
        No files match this filter.
      </p>
    )
  }

  return (
    <>
      {/* Mobile: sort controls and cards */}
      <div className="md:hidden space-y-3">
        <div className="flex gap-2">
          <select
            value={sortKey}
            onChange={(event) => setSortKey(event.target.value)}
            className="border rounded px-2 py-1 text-sm bg-white flex-1"
          >
            <option value="riskScore">Sort by score</option>
            <option value="path">Sort by name</option>
          </select>

          <button
            onClick={() => setAsc(!asc)}
            className="border rounded px-3 py-1 text-sm bg-white"
          >
            {asc ? 'Ascending ▲' : 'Descending ▼'}
          </button>
        </div>

        <ul className="space-y-3">
          {sorted.map((file) => (
            <li
              key={file.path}
              className="bg-white rounded-lg shadow p-3"
            >
              <Link
                to={detailLink(file.path)}
                className="text-blue-600 break-all text-sm hover:underline"
              >
                {file.path}
              </Link>

              <div className="flex flex-wrap items-center justify-between gap-2 mt-2">
                <span className="font-mono text-sm">
                  Score: {file.riskScore}
                </span>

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
      <div className="hidden md:block bg-white rounded-lg shadow overflow-x-auto">
        <table className="min-w-full text-sm">
          <thead className="bg-gray-100 text-left">
            <tr>
              <th
                className="p-3 cursor-pointer"
                onClick={() => toggleSort('path')}
              >
                File{arrow('path')}
              </th>

              <th
                className="p-3 cursor-pointer whitespace-nowrap"
                onClick={() => toggleSort('riskScore')}
              >
                Potential risk score{arrow('riskScore')}
              </th>

              <th className="p-3">Level</th>
              <th className="p-3">History</th>
            </tr>
          </thead>

          <tbody>
            {sorted.map((file) => (
              <tr
                key={file.path}
                className="border-t hover:bg-gray-50"
              >
                <td className="p-3 max-w-lg">
                  <Link
                    to={detailLink(file.path)}
                    className="text-blue-600 hover:underline break-all"
                    title={file.path}
                  >
                    {file.path}
                  </Link>
                </td>

                <td className="p-3 font-mono">
                  {file.riskScore}
                </td>

                <td className="p-3">
                  <RiskBadge level={file.riskLevel} />
                </td>

                <td className="p-3">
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
