
import {
  BarChart,
  Bar,
  XAxis,
  YAxis,
  Tooltip,
  CartesianGrid,
  ResponsiveContainer,
  Cell,
} from 'recharts'

const colors = {
  low: '#22c55e',
  medium: '#f59e0b',
  high: '#ef4444',
}

const capitalize = (value) =>
  String(value).charAt(0).toUpperCase() + String(value).slice(1)

export default function RiskDistribution({
  summary,
  activeLevel,
  onSelect,
}) {
  const data = ['low', 'medium', 'high'].map((level) => ({
    level,
    count: summary?.[level] ?? 0,
  }))

  return (
    <section className="card h-full p-5 md:p-6">
      <h2 className="section-title">Risk distribution</h2>
      <p className="page-sub mt-1">
        Click a bar to filter the table. Click again to clear.
      </p>

      <div className="mt-4 h-64 w-full">
        <ResponsiveContainer width="100%" height="100%">
          <BarChart data={data} margin={{ top: 8, right: 8, left: -12, bottom: 0 }}>
            <CartesianGrid vertical={false} stroke="#e2e8f0" strokeDasharray="4 4" />
            <XAxis
              dataKey="level"
              tickFormatter={capitalize}
              tickLine={false}
              axisLine={false}
              tick={{ fill: '#64748b', fontSize: 13 }}
            />
            <YAxis
              allowDecimals={false}
              tickLine={false}
              axisLine={false}
              tick={{ fill: '#64748b', fontSize: 12 }}
            />
            <Tooltip
              cursor={{ fill: 'rgba(99,102,241,0.06)' }}
              labelFormatter={capitalize}
              contentStyle={{
                borderRadius: 12,
                border: '1px solid #e2e8f0',
                boxShadow: '0 8px 24px -12px rgba(15,23,42,0.25)',
              }}
            />

            <Bar
              dataKey="count"
              name="Files"
              cursor="pointer"
              radius={[10, 10, 0, 0]}
              maxBarSize={72}
              onClick={(item) => {
                const selectedLevel = item?.level

                if (selectedLevel) {
                  onSelect(
                    activeLevel === selectedLevel
                      ? 'all'
                      : selectedLevel
                  )
                }
              }}
            >
              {data.map((item) => (
                <Cell
                  key={item.level}
                  fill={colors[item.level]}
                  opacity={
                    activeLevel === 'all' ||
                    activeLevel === item.level
                      ? 1
                      : 0.4
                  }
                />
              ))}
            </Bar>
          </BarChart>
        </ResponsiveContainer>
      </div>
    </section>
  )
}
