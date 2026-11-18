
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
    <div className="card p-5 md:p-6">
      <h2 className="section-title mb-4">
        Commits per month (last 12 months)
      </h2>

      {!data || data.length === 0 ? (
        <p className="page-sub">
          No change history available for this file.
        </p>
      ) : (
        <div className="h-56">
          <ResponsiveContainer width="100%" height="100%">
            <LineChart data={chartData}>
              <CartesianGrid vertical={false} stroke="#e2e8f0" strokeDasharray="4 4" />

              <XAxis
                dataKey="month"
                tickFormatter={formatMonth}
                tick={{ fontSize: 11, fill: '#64748b' }}
                tickLine={false}
                axisLine={false}
                interval={1}
              />

              <YAxis allowDecimals={false} tickLine={false} axisLine={false} tick={{ fontSize: 12, fill: '#64748b' }} />

              <Tooltip
                labelFormatter={formatMonth}
                contentStyle={{ borderRadius: 12, border: '1px solid #e2e8f0' }}
              />

              <Line
                type="monotone"
                dataKey="commits"
                stroke="#6366f1"
                strokeWidth={2.5}
                dot={false}
                activeDot={{ r: 5 }}
              />
            </LineChart>
          </ResponsiveContainer>
        </div>
      )}
    </div>
  )
}
