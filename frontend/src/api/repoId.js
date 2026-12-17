export function parseRepoId(value) {
  const clean = (value || '').trim().replace(/^https?:\/\/github\.com\//i, '').replace(/\/+$/, '').replace(/\.git$/i, '')
  if (!/^[\w.-]+\/[\w.-]+$/.test(clean)) return null
  const [owner, repo] = clean.split('/')
  if (['.', '..'].includes(owner) || ['.', '..'].includes(repo)) return null
  return { owner, repo }
}
