import { useEffect, useState } from 'react'
import mermaid from 'mermaid'

mermaid.initialize({
  startOnLoad: false,
  theme: 'base',
  securityLevel: 'strict',
  themeVariables: {
    fontFamily: 'Inter, system-ui, sans-serif',
    primaryColor: '#eef2ff',
    primaryBorderColor: '#a5b4fc',
    primaryTextColor: '#0f172a',
    lineColor: '#94a3b8',
  },
})

const shortName = (p) => p.split('/').pop().replace(/"/g, '')
let counter = 0

export default function DependencyGraph({ file }) {
  const [svg, setSvg] = useState('')

  useEffect(() => {
    if (!file.coChanged || file.coChanged.length === 0) {
      setSvg('')
      return
    }

    const lines = ['graph LR', `  F0["${shortName(file.path)}"]:::main`]
    file.coChanged.forEach((p, i) => {
      lines.push(`  F${i + 1}["${shortName(p)}"]`)
      lines.push(`  F0 --- F${i + 1}`)
    })
    lines.push('  classDef main fill:#e0e7ff,stroke:#4f46e5,stroke-width:2px')

    mermaid
      .render(`graph-${counter++}`, lines.join('\n'))
      .then(({ svg }) => setSvg(svg))
      .catch(() => setSvg(''))
  }, [file])

  return (
    <div className="card p-5 md:p-6">
      <h2 className="section-title mb-4">Files that often change together</h2>
      {svg ? (
        <div className="overflow-x-auto" dangerouslySetInnerHTML={{ __html: svg }} />
      ) : (
        <p className="page-sub">No co-changed files found.</p>
      )}
    </div>
  )
}