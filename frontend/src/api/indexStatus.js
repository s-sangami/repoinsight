// Backend teammate confirmed from code: a newer pending/failed run can
// coexist with a previous ready guide. No-ready pending/failed has null guide
// and overview and empty risk/owner lists. not_indexed may contain scoring,
// so never treat that state (or a scoring SHA) as ready.
export function hasPreviousReadyGuide(data) {
  if (!['pending', 'failed'].includes(data?.indexStatus?.state)) return false
  return Boolean(
    (typeof data.guide === 'string' && data.guide.trim()) ||
    (typeof data.overview === 'string' && data.overview.trim()) ||
    (Array.isArray(data.riskyFiles) && data.riskyFiles.length) ||
    (Array.isArray(data.whoToAsk) && data.whoToAsk.length)
  )
}
