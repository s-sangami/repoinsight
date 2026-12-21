
import ReactMarkdown from 'react-markdown'
import { Link } from 'react-router-dom'
import useOnboarding from '../api/useOnboarding'
import { hasPreviousReadyGuide } from '../api/indexStatus'
import { USE_MOCK } from '../api/client'
import Loader from '../components/Loader'
import ErrorBox from '../components/ErrorBox'
import RiskBadge from '../components/RiskBadge'

const NOTE =
  'AI-generated overview. It may contain inaccuracies, so verify against the code.'

const DEMOS = !USE_MOCK ? [] : [
  'pallets/flask',
  'psf/requests',
  'psf/black',
  'expressjs/express',
  'pallets/click',
  ...[
    'pending',
    'failed',
    'pending-older',
    'failed-older',
    'stale',
    'notindexed',
    'nooverview',
    'noguide',
    'missing',
  ].map(s => `demo-account/${s}`),
]

export default function Onboarding() {
  const {
    repo,
    data,
    error,
    loading,
    reload,
    timedOut,
  } = useOnboarding()

  const state = data?.indexStatus?.state
  const previousGuide = hasPreviousReadyGuide(data)
  const showReadyGuide = state === 'ready' || previousGuide

  const guide =
    typeof data?.guide === 'string'
      ? data.guide.trim()
      : ''

  const note = data?.note || NOTE

  const isClickFixture =
    USE_MOCK && repo?.toLowerCase() === 'pallets/click'

  // Real backend guides already contain risk and owner sections.
  const hasCompleteGuide =
    showReadyGuide &&
    Boolean(guide) &&
    (!USE_MOCK || isClickFixture)

  const showStructuredDetails = !hasCompleteGuide

  // Remove the repeated disclaimer from the Markdown guide.
  // Display it separately near the overview.
  const displayGuide = guide
    .split('\n')
    .filter(line => {
      const cleaned = line
        .trim()
        .replace(/^[_*]+|[_*]+$/g, '')

      return cleaned !== note.trim()
    })
    .join('\n')
    .replace(/\n---\s*$/, '')
    .trim()

  return (
    <div className="page max-w-4xl">
      <h1 className="page-title">
        Onboarding guide
      </h1>

      {repo && (
        <p className="page-sub break-all">
          {repo}
        </p>
      )}

      {USE_MOCK && (
        <section className="card p-4 space-y-2">
          <strong>Sample / Demo Mode</strong>

          <p className="text-sm text-muted">
            Offline fixtures and simulated indexing
            states, not live repository analysis.
          </p>

          <div className="flex flex-wrap gap-2">
            {DEMOS.map(id => (
              <Link
                key={id}
                className="link text-sm"
                to={`/onboarding?repo=${encodeURIComponent(id)}`}
              >
                {id}
              </Link>
            ))}
          </div>
        </section>
      )}

      {!repo ? (
        <section className="card p-6">
          Select a repository first.{' '}
          <Link className="link" to="/">
            Go to home
          </Link>
        </section>
      ) : loading ? (
        <Loader text="Loading onboarding guide..." />
      ) : error ? (
        <ErrorBox
          message={
            error.status === 404 &&
            error.code === 'REPO_NOT_FOUND'
              ? 'Analyse this repo first.'
              : error.message
          }
          onRetry={reload}
        />
      ) : !data ||
        ![
          'ready',
          'pending',
          'not_indexed',
          'failed',
        ].includes(state) ? (
        <ErrorBox
          message="Unexpected onboarding response."
          onRetry={reload}
        />
      ) : (
        <>
          {isClickFixture && (
            <section className="card p-4">
              <strong>Recorded backend response</strong>

              <p className="text-sm text-muted">
                This sample uses an actual saved backend
                response for pallets/click. It is not
                a live analysis.
              </p>
            </section>
          )}

          {data.resultStale && (
            <p
              role="alert"
              className="card p-4 text-amber-800"
            >
              Analysis may be outdated.
            </p>
          )}

          {state === 'pending' && (
            <section
              className="card p-5"
              role="status"
            >
              {previousGuide
                ? 'Showing the previous index; a newer run is pending.' + (timedOut ? ' Check again later.' : '')
                : timedOut
                  ? 'Guide is still preparing. Check again later.'
                  : 'Preparing the guide...'}

              {timedOut && (
                <button
                  className="btn btn-outline"
                  onClick={reload}
                >
                  Check again
                </button>
              )}
            </section>
          )}

          {state === 'failed' && previousGuide && (
            <section className="card p-5 text-amber-800" role="status">
              <p>Showing the previous index; a newer run failed.</p>
              {data.indexStatus.error && <p className="text-sm">{data.indexStatus.error}</p>}
              <button className="btn btn-outline mt-2" onClick={reload}>Check again</button>
            </section>
          )}

          {state === 'failed' && !previousGuide && (
            <ErrorBox
              message={
                data.indexStatus.error ||
                'Indexing failed.'
              }
              onRetry={reload}
            />
          )}

          {state === 'not_indexed' && (
            <p className="card p-4">
              Repository scored; overview is not ready.
            </p>
          )}

          {showReadyGuide && !data.overview && (
            <p className="card p-4">
              AI overview is unavailable.
              Available scoring information is shown below.
            </p>
          )}

          {showReadyGuide &&
            (guide || data.overview) && (
              <section className="card p-6 space-y-3 break-words [&_h1]:text-xl [&_h1]:font-bold [&_h2]:text-lg [&_h2]:font-semibold [&_h3]:font-semibold [&_ul]:list-disc [&_ul]:pl-5 [&_ol]:list-decimal [&_ol]:pl-5 [&_a]:underline [&_pre]:overflow-auto">

                <p className="text-sm text-muted">
                  {note}
                </p>

                {displayGuide ? (
                  <ReactMarkdown skipHtml>
                    {displayGuide}
                  </ReactMarkdown>
                ) : data.overview ? (
                  <>
                    <h2 className="section-title">
                      Overview
                    </h2>

                    <p>{data.overview}</p>
                  </>
                ) : null}
              </section>
            )}

          {showStructuredDetails &&
            (state !== 'failed' || previousGuide) &&
            Array.isArray(data.riskyFiles) &&
            data.riskyFiles.length > 0 && (
              <section className="card p-5 space-y-3">
                <h2 className="section-title">
                  Risky files
                </h2>

                {data.riskyFiles.map(f => (
                  <div
                    key={f.path}
                    className="border-b border-line pb-3 break-all"
                  >
                    <p className="font-medium">
                      {f.path}
                    </p>

                    <RiskBadge
                      level={String(
                        f.riskLevel || 'unknown'
                      ).toLowerCase()}
                    />

                    {' '}
                    <span>{f.riskScore ?? '-'}</span>

                    {f.reliable === false && (
                      <span className="text-sm text-muted">
                        {' - Limited history'}
                      </span>
                    )}

                    <p className="text-sm text-muted">
                      {f.topOwner || 'Owner unavailable'}
                    </p>

                    {Array.isArray(f.reasons) && (
                      <p className="text-sm">
                        {f.reasons.join(' | ')}
                      </p>
                    )}
                  </div>
                ))}
              </section>
            )}

          {showStructuredDetails &&
            (state !== 'failed' || previousGuide) &&
            Array.isArray(data.whoToAsk) &&
            data.whoToAsk.length > 0 && (
              <section className="card p-5 space-y-3">
                <h2 className="section-title">
                  Who to ask
                </h2>

                {data.whoToAsk.map(o => (
                  <div key={o.author}>
                    <strong>{o.author}</strong>

                    <p className="text-sm text-muted break-all">
                      {Array.isArray(o.files)
                        ? o.files.join(', ')
                        : ''}
                    </p>
                  </div>
                ))}
              </section>
            )}

          {!(showReadyGuide &&
            (guide || data.overview)) && (
            <p className="page-sub">{note}</p>
          )}
        </>
      )}
    </div>
  )
}
