import { BarChart, Bar, XAxis, YAxis, Tooltip, ResponsiveContainer } from 'recharts'

export default function OwnershipChart({ data }) {
  return (
    <div className="card p-5 md:p-6">
      <h2 className="section-title mb-4">Ownership %</h2>
      {!data || data.length === 0 ? (
        <p className="page-sub">No ownership data available.</p>
      ) : (
        <div className="h-56">
          <ResponsiveContainer width="100%" height="100%">
            <BarChart data={data} layout="vertical" margin={{ left: 10 }}>
              <XAxis type="number" domain={[0, 100]} unit="%" tickLine={false} axisLine={false} tick={{ fontSize: 12, fill: '#64748b' }} />
              <YAxis type="category" dataKey="author" width={110} tickLine={false} axisLine={false} tick={{ fontSize: 12, fill: '#334155' }} />
              <Tooltip cursor={{ fill: 'rgba(99,102,241,0.06)' }} formatter={(v) => `${v}%`} contentStyle={{ borderRadius: 12, border: '1px solid #e2e8f0' }} />
              <Bar dataKey="percent" fill="#6366f1" radius={[0, 8, 8, 0]} barSize={18} />
            </BarChart>
          </ResponsiveContainer>
        </div>
      )}
    </div>
  )
}