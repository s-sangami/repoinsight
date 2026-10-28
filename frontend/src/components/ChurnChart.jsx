
import {
  LineChart,
  Line,
  XAxis,
  YAxis,
  Tooltip,
  CartesianGrid,
  ResponsiveContainer,
} from 'recharts'

function fillMissingMonths(data) {
  if (!data || data.length === 0) return []

  const months = new Map(
    data.map((item) => [item.month, item.commits])
  )

  const latest = [...months.keys()].sort().pop()

  if (!latest) return []

  const [year, month] = latest.split('-').map(Number)
  const result = []

  for (let i = 11; i >= 0; i--) {
    const date = new Date(year, month - 1 - i, 1)

    const key = `${date.getFullYear()}-${String(
      date.getMonth() + 1
    ).padStart(2, '0')}`

    result.push({
      month: key,
      commits: months.get(key) ?? 0,
    })
  }

  return result
}

function formatMonth(value) {
  const [year, month] = value.split('-').map(Number)

  return new Date(year, month - 1, 1).toLocaleDateString(
    'en-US',
    {
      month: 'short',
      year: 'numeric',
    }
  )
}

export default function ChurnChart({ data }) {
  const chartData = fillMissingMonths(data)

  return (
    <div className="bg-white rounded-lg shadow p-4">
      <h2 className="text-lg font-semibold mb-2">
        Commits per month (last 12 months)
      </h2>

      {!data || data.length === 0 ? (
        <p className="text-sm text-gray-500">
          No change history available for this file.
        </p>
      ) : (
        <div className="h-56">
          <ResponsiveContainer width="100%" height="100%">
            <LineChart data={chartData}>
              <CartesianGrid strokeDasharray="3 3" />

              <XAxis
                dataKey="month"
                tickFormatter={formatMonth}
                tick={{ fontSize: 11 }}
                interval={1}
              />

              <YAxis allowDecimals={false} />

              <Tooltip
                labelFormatter={formatMonth}
              />

              <Line
                type="monotone"
                dataKey="commits"
                stroke="#ef4444"
                strokeWidth={2}
                dot={false}
              />
            </LineChart>
          </ResponsiveContainer>
        </div>
      )}
    </div>
  )
}
