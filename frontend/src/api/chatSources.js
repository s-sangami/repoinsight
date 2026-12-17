import { unified } from 'unified'
import remarkParse from 'remark-parse'

export function normalizeSources(sources) {
  const seen = new Set()
  return (Array.isArray(sources) ? sources : []).filter(source => {
    if (!source || !Number.isSafeInteger(source.n) || source.n < 1 ||
      typeof source.file !== 'string' || !source.file.trim() ||
      !Number.isSafeInteger(source.startLine) || source.startLine < 1 ||
      !Number.isSafeInteger(source.endLine) || source.endLine < source.startLine ||
      seen.has(source.n)) return false
    seen.add(source.n)
    return true
  }).map(source => ({
    ...source,
    riskLevel: ['HIGH', 'MEDIUM', 'LOW'].includes(source.riskLevel) ? source.riskLevel : null,
  }))
}

// Use the same Markdown AST rules for discovery and rendered links. Code, links,
// and HTML are not evidence citations. External links/images cannot load or navigate.
function transform(tree, valid, prefix, cited) {
  function visit(node) {
    if (!node.children) return
    node.children = node.children.flatMap(child => {
      if (child.type === 'text') return child.value.split(/(\[\d+\])/g).filter(Boolean).map(part => {
        const match = part.match(/^\[(\d+)\]$/)
        if (!match || !valid.has(match[1])) return { type: 'text', value: part }
        cited.add(Number(match[1]))
        return { type: 'link', url: '#' + prefix + '-' + match[1], children: [{ type: 'text', value: part }] }
      })
      if (['link', 'linkReference', 'image', 'imageReference'].includes(child.type)) {
        // Keep labels as non-citation text, not navigable model-controlled URLs.
        return child.children || [{ type: 'text', value: child.alt || '' }]
      }
      if (!['code', 'inlineCode', 'html'].includes(child.type)) visit(child)
      return [child]
    })
  }
  visit(tree)
}

export function splitSources(answer, rawSources) {
  const sources = normalizeSources(rawSources)
  const cited = new Set()
  const tree = unified().use(remarkParse).parse(typeof answer === 'string' ? answer : '')
  transform(tree, new Set(sources.map(s => String(s.n))), 'source', cited)
  return {
    cited: sources.filter(s => cited.has(s.n)),
    other: sources.filter(s => !cited.has(s.n)),
  }
}

export function citationPlugin(sources, prefix) {
  return () => tree => transform(tree, new Set(sources.map(s => String(s.n))), prefix, new Set())
}
