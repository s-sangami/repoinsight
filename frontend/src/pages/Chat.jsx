import { useEffect, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import ReactMarkdown from 'react-markdown'
import { askRepoQuestion, USE_MOCK } from '../api/client'
import { parseRepoId } from '../api/repoId'
import RiskBadge from '../components/RiskBadge'
import useOnboarding from '../api/useOnboarding'
import { chatAvailability, chatErrorMessage, validQuestion } from '../api/chatState'
import { splitSources, citationPlugin } from '../api/chatSources'

const DEMOS = [
  'pallets/flask',
  'pallets/click',
  'psf/requests',
  'demo-account/missing',
  'demo-account/notindexed',
  'demo-account/pending',
  'demo-account/failed',
  'demo-account/pending-older',
  'demo-account/failed-older',
  'demo-account/chatdisabled',
  'demo-account/stale',
  'demo-account/nooverview',
  'demo-account/toolarge',
  'demo-account/ratelimited',
  'demo-account/unavailable',
]

const QUESTIONS = [
  'Explain the repository architecture.',
  'Which files should I understand first?',
  'How does the main functionality work?',
  'Which files require extra care when modifying?',
]

// Render AI answers and citations.
function ChatAnswer({ data, id, stale }) {
  const { cited, other } = splitSources(data.answer, data.sources)

  const prefix = 'source-' + id

  const [activeSource, setActiveSource] = useState(null)

  function handleCitation(event, href) {
    if (!href?.startsWith('#' + prefix + '-')) {
      return
    }

    const targetId = href.slice(1)
    const target = document.getElementById(targetId)

    if (!target) return

    event.preventDefault()

    setActiveSource(targetId)

    target.focus({ preventScroll: true })

    target.scrollIntoView({
      block: 'nearest',
      behavior: 'auto',
    })
  }

  return (
    <div className="min-w-0 space-y-4">

      {/* Markdown answer */}
      <div className="break-words text-sm leading-relaxed sm:text-base [&_h1]:mb-3 [&_h1]:text-xl [&_h1]:font-bold [&_h2]:mb-2 [&_h2]:text-lg [&_h2]:font-semibold [&_h3]:font-semibold [&_p]:mb-3 [&_ul]:list-disc [&_ul]:pl-5 [&_ol]:list-decimal [&_ol]:pl-5 [&_a]:text-brand-600 [&_a]:underline [&_pre]:overflow-auto [&_pre]:rounded-xl [&_pre]:bg-slate-100 [&_pre]:p-4">

        <ReactMarkdown
          skipHtml
          remarkPlugins={[
            citationPlugin(cited, prefix),
          ]}
          components={{
            a: ({ href, children }) => (
              <a
                href={href}
                onClick={event =>
                  handleCitation(event, href)
                }
              >
                {children}
              </a>
            ),
          }}
        >
          {data.answer}
        </ReactMarkdown>
      </div>

      {cited.length === 0 && <p className="text-sm text-muted">No sources cited in this answer.</p>}
      {cited.length > 0 && (
        <section className="space-y-2">
          <h3 className="section-title">Cited sources ({cited.length})</h3>
          {cited.map(source => <SourceCard key={source.n} source={source} prefix={prefix} activeSource={activeSource} />)}
        </section>
      )}
      {other.length > 0 && (
        <details className="rounded-xl border border-line p-3">
          <summary className="cursor-pointer font-semibold text-sm">Other retrieved files ({other.length})</summary>
          <p className="my-2 text-xs text-muted">Retrieved for context, but not cited as evidence in this answer.</p>
          <div className="space-y-2">
            {other.map(source => <SourceCard key={source.n} source={source} prefix={prefix} activeSource={activeSource} />)}
          </div>
        </details>
      )}
      {stale && <p role="status" className="text-sm text-amber-800">Answers reflect commit {data.meta?.commitSha || 'reported by the index (commit unavailable)'}.</p>}

      {/* Response metadata */}
      <div className="space-y-1 border-t border-line pt-3 text-xs text-muted">
        <p>
          Model: {data.model || 'Unavailable'}
        </p>

        {data.meta?.commitSha && (
          <p className="break-all">
            Indexed commit: {data.meta.commitSha}
          </p>
        )}

        {data.meta?.indexedAt && (
          <p>
            Indexed at: {data.meta.indexedAt}
          </p>
        )}

        {data.meta?.chunksSearched != null && (
          <p>
            Chunks searched: {data.meta.chunksSearched}
          </p>
        )}
      </div>
    </div>
  )
}

function SourceCard({ source, prefix, activeSource }) {
  const sourceId = prefix + '-' + source.n
  return (
    <div id={sourceId} tabIndex={-1} className={'scroll-mt-4 rounded-xl border p-3 transition-colors ' + (activeSource === sourceId ? 'border-brand-500 bg-brand-50' : 'border-line bg-slate-50')}>
      <p className="break-all text-sm font-semibold">[{source.n}] {source.file}</p>
      <div className="mt-2 flex flex-wrap items-center gap-2">
        <span className="text-xs text-muted">Lines {source.startLine}–{source.endLine}</span>
        {source.riskLevel ? <RiskBadge level={source.riskLevel.toLowerCase()} /> : <span className="text-xs text-muted">Not scored</span>}
      </div>
    </div>
  )
}

// User question bubble.
function UserMessage({ question }) {
  return (
    <div className="flex justify-end">
      <div className="min-w-0 max-w-[90%] rounded-2xl rounded-tr-sm bg-brand-600 px-4 py-3 text-sm text-white sm:max-w-[75%]">
        <p className="mb-1 text-xs font-semibold">
          You
        </p>

        <p className="whitespace-pre-wrap break-words">
          {question}
        </p>
      </div>
    </div>
  )
}

// AI avatar.
function AIAvatar() {
  return (
    <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-brand-100 text-xs font-bold text-brand-700 sm:h-10 sm:w-10">
      AI
    </div>
  )
}

// Main chat workspace.
function ChatPanel({ repo }) {
  const [question, setQuestion] = useState('')
  const [messages, setMessages] = useState([])
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState(null)
  const onboarding = useOnboarding()
  const [rejectedRevision, setRejectedRevision] = useState(null)
  const rejectedIndex = rejectedRevision === onboarding.revision
  const availability = chatAvailability({ ...onboarding, rejectedIndex })
  const canSend = availability.enabled && !loading
  const checkStatus = () => onboarding.reload()

  const requestRef = useRef(null)
  const nextId = useRef(0)
  const conversationRef = useRef(null)
  const latestMessageRef = useRef(null)
  const inputRef = useRef(null)

  // Automatically expand and shrink the textarea.
  useEffect(() => {
    const textarea = inputRef.current

    if (!textarea) return

    textarea.style.height = 'auto'
    textarea.style.overflowY = 'hidden'

    const height = textarea.scrollHeight

    textarea.style.height =
      Math.min(height, 160) + 'px'

    textarea.style.overflowY =
      height > 160 ? 'auto' : 'hidden'
  }, [question])

  // Cancel active requests when leaving the page.
  useEffect(() => {
    return () => {
      requestRef.current?.abort()
      requestRef.current = null
    }
  }, [])

  // Scroll to the beginning of the latest question.
  useEffect(() => {
    const container = conversationRef.current
    const latest = latestMessageRef.current

    if (!container) return

    if (latest) {
      const top =
        latest.getBoundingClientRect().top -
        container.getBoundingClientRect().top +
        container.scrollTop

      container.scrollTo({
        top: Math.max(0, top - 16),
        behavior: 'auto',
      })
    } else {
      container.scrollTop = 0
    }
  }, [messages, loading, error])

  async function sendQuestion(event) {
    event.preventDefault()

    const text = question.trim()

    if (
      !canSend ||
      !validQuestion(text) ||
      requestRef.current
    ) {
      return
    }

    const controller = new AbortController()
    requestRef.current = controller

    setLoading(true)
    setError(null)

    try {
      const data = await askRepoQuestion(
        repo.owner,
        repo.repo,
        text,
        { signal: controller.signal }
      )

      if (controller.signal.aborted) return

      if (!data || typeof data.answer !== 'string') {
        throw new Error('Unexpected Chat response.')
      }

      const id = nextId.current++

      setMessages(previous => [
        ...previous,
        {
          id,
          question: text,
          data,
          stale: Boolean(onboarding.data?.resultStale || onboarding.data?.indexStatus?.state !== 'ready' ||
            (data.meta?.commitSha && onboarding.data?.indexStatus?.commitSha && data.meta.commitSha !== onboarding.data.indexStatus.commitSha)),
        },
      ])

      setQuestion('')
    } catch (err) {
      if (!controller.signal.aborted) {
        if (['REPO_NOT_INDEXED', 'REPO_NOT_FOUND'].includes(err.code)) {
          setRejectedRevision(onboarding.revision)
        }
        setError({
          message: chatErrorMessage(err),
          code: err.code,
          question: text,
        })
      }
    } finally {
      if (requestRef.current === controller) {
        requestRef.current = null
        setLoading(false)
      }
    }
  }

  function clearChat() {
    requestRef.current?.abort()
    requestRef.current = null

    setMessages([])
    setQuestion('')
    setError(null)
    setLoading(false)
  }

  function selectQuestion(text) {
    if (!canSend) return
    setQuestion(text)
    inputRef.current?.focus()
  }

  // Enter sends the question.
  // Shift + Enter inserts a new line.
  function handleKeyDown(event) {
    if (
      event.key === 'Enter' &&
      !event.shiftKey &&
      !event.nativeEvent.isComposing
    ) {
      event.preventDefault()

      if (canSend && validQuestion(question)) {
        event.currentTarget.form?.requestSubmit()
      }
    }
  }

  const repoId = repo.owner + '/' + repo.repo

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-white">

      {/* Compact chat header */}
      <header className="shrink-0 border-b border-line bg-white">
        <div className="mx-auto flex w-full max-w-6xl flex-wrap items-center justify-between gap-2 px-4 py-3 sm:px-6">

          <div className="min-w-0">
            <h1 className="text-base font-bold sm:text-lg">
              AI Repository Chat
            </h1>

            <p className="break-all text-xs text-muted sm:text-sm">
              {repoId}
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">

            {USE_MOCK && (
              <span className="rounded-full bg-brand-50 px-3 py-1 text-xs font-medium text-brand-700">
                Demo mode
              </span>
            )}

            <button
              type="button"
              className="btn btn-outline"
              onClick={clearChat}
            >
              Clear chat
            </button>
          </div>
        </div>
      </header>

      {/* Main conversation area */}
      <div
        ref={conversationRef}
        className="min-h-0 flex-1 overflow-y-auto overscroll-contain"
      >
        <div className="mx-auto w-full max-w-5xl space-y-6 px-4 py-5 sm:px-8 sm:py-8">

          {/* Collapsible demo selector */}
          {USE_MOCK && (
            <details className="rounded-xl border border-brand-200 bg-brand-50 px-4 py-3 text-sm">
              <summary className="cursor-pointer font-medium text-brand-700">
                Sample repositories and error demos
              </summary>

              <p className="mt-3 text-xs text-muted">
                Simulated answers and citations.
                No live AI or repository retrieval is performed.
              </p>

              <div className="mt-3 flex flex-wrap gap-3">
                {DEMOS.map(id => (
                  <Link
                    key={id}
                    className="link text-sm"
                    to={
                      '/chat?repo=' +
                      encodeURIComponent(id)
                    }
                  >
                    {id}
                  </Link>
                ))}
              </div>
            </details>
          )}

          <section role="status" className="rounded-xl border border-line bg-slate-50 p-3 text-sm">
            <p>{availability.message}</p>
            <div className="mt-2 flex flex-wrap gap-3">
              {availability.analyse && <Link to="/" className="link">Analyse repository</Link>}
              <Link to={'/onboarding?repo=' + encodeURIComponent(repoId)} className="link">Onboarding status</Link>
              <button type="button" disabled={onboarding.loading} onClick={checkStatus} className="link disabled:opacity-50">Check again</button>
            </div>
          </section>

          {/* Welcome screen */}
          {messages.length === 0 && !loading && !error && (
            <section className="mx-auto max-w-2xl space-y-6 py-8 sm:py-14">

              <div className="space-y-3 text-center">
                <div className="mx-auto flex h-16 w-16 items-center justify-center rounded-2xl bg-brand-100 text-xl font-bold text-brand-700">
                  RI
                </div>

                <h2 className="text-xl font-bold sm:text-2xl">
                  What would you like to know?
                </h2>

                <p className="text-sm leading-relaxed text-muted">
                  Explore your repository, understand its
                  architecture and discover important files
                  with source-backed AI answers.
                </p>
              </div>

              <div className="grid gap-3 sm:grid-cols-2">
                {QUESTIONS.map(text => (
                  <button
                    key={text}
                    type="button"
                    className="rounded-xl border border-line bg-white p-4 text-left text-sm transition-colors hover:border-brand-400 hover:bg-brand-50"
                    disabled={!canSend}
                    onClick={() => selectQuestion(text)}
                  >
                    {text}
                  </button>
                ))}
              </div>

              <p className="text-center text-xs leading-relaxed text-muted">
                AI-generated answers may contain inaccuracies.
                Verify answers against the cited source code.
                Each question is answered independently.
              </p>
            </section>
          )}

          {/* Conversation history */}
          <div
            className="space-y-10"
            aria-live="polite"
          >
            {messages.map((message, index) => (
              <article
                key={message.id}
                ref={
                  index === messages.length - 1 &&
                  !loading &&
                  !error
                    ? latestMessageRef
                    : null
                }
                className="space-y-5"
              >
                <UserMessage
                  question={message.question}
                />

                <div className="flex items-start gap-3 sm:gap-4">
                  <AIAvatar />

                  <section className="min-w-0 flex-1 space-y-3 pt-1">
                    <p className="font-semibold text-brand-700">
                      RepoInsight AI
                    </p>

                    <ChatAnswer
                      data={message.data}
                      id={message.id}
                      stale={message.stale}
                    />
                  </section>
                </div>
              </article>
            ))}

            {/* Loading state */}
            {loading && (
              <article
                ref={latestMessageRef}
                className="space-y-5"
              >
                <UserMessage
                  question={question.trim()}
                />

                <div className="flex items-start gap-3 sm:gap-4">
                  <AIAvatar />

                  <section
                    className="min-w-0 flex-1 space-y-3 pt-1"
                    role="status"
                  >
                    <p className="font-semibold text-brand-700">
                      RepoInsight AI
                    </p>

                    <p className="text-sm font-medium">
                      Preparing your answer...
                    </p>

                    <p className="text-sm text-muted">
                      {USE_MOCK
                        ? 'Preparing simulated response.'
                        : 'Searching indexed repository context.'}
                    </p>

                    <div className="h-2 max-w-sm overflow-hidden rounded-full bg-brand-100">
                      <div className="h-full w-1/2 animate-pulse rounded-full bg-brand-500" />
                    </div>
                  </section>
                </div>
              </article>
            )}

            {/* Error state */}
            {error && (
              <article
                ref={latestMessageRef}
                className="space-y-5"
              >
                <UserMessage
                  question={error.question}
                />

                <div className="flex items-start gap-3 sm:gap-4">
                  <AIAvatar />

                  <section
                    role="alert"
                    className="min-w-0 flex-1 space-y-3 rounded-xl border border-red-200 bg-red-50 p-4 text-sm text-red-800"
                  >
                    <p>{error.message}</p>

                    {error.code === 'REPO_NOT_FOUND' && (
                      <Link
                        to="/"
                        className="link"
                      >
                        Analyse repository
                      </Link>
                    )}

                    {error.code === 'REPO_NOT_INDEXED' && (
                      <Link
                        className="link"
                        to={
                          '/onboarding?repo=' +
                          encodeURIComponent(repoId)
                        }
                      >
                        Check onboarding status
                      </Link>
                    )}
                  </section>
                </div>
              </article>
            )}
          </div>

          {messages.length > 0 && (
            <div className="h-6" aria-hidden="true" />
          )}
        </div>
      </div>

      {/* Compact expandable question composer */}
      <div className="shrink-0 border-t border-line bg-white px-3 py-2 sm:px-6">
        <div className="mx-auto w-full max-w-5xl">

          <form
            onSubmit={sendQuestion}
            className="space-y-2 rounded-2xl border border-line bg-white px-4 py-2 shadow-sm transition-colors focus-within:border-brand-400 focus-within:ring-2 focus-within:ring-brand-100"
          >
            <label
              htmlFor="chat-question"
              className="sr-only"
            >
              Your question
            </label>

            <textarea
              ref={inputRef}
              id="chat-question"
              name="question"
              rows={1}
              className="chat-textarea block min-h-10 max-h-40 w-full resize-none rounded-lg bg-transparent px-1 py-2 text-sm leading-6 placeholder:text-slate-400 sm:text-base"
              placeholder="Ask a question about this repository..."
              value={question}
              maxLength={2000}
              disabled={!canSend}
              onChange={event =>
                setQuestion(event.target.value)
              }
              onKeyDown={handleKeyDown}
            />

            <div className="flex items-center justify-between gap-3">

              <div className="flex flex-wrap items-center gap-3">
                <span className="text-xs text-muted">
                  {question.length}/2000 characters
                </span>

                <span className="hidden text-xs text-slate-400 sm:inline">
                  Shift + Enter for a new line
                </span>
              </div>

              {/* Send arrow button */}
              <button
                type="submit"
                aria-label={
                  loading
                    ? 'Preparing answer'
                    : 'Send question'
                }
                title={
                  loading
                    ? 'Preparing answer...'
                    : 'Send question'
                }
                disabled={!canSend || !validQuestion(question)}
                className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-brand-600 text-white transition-colors hover:bg-brand-700 disabled:cursor-not-allowed disabled:bg-slate-200 disabled:text-slate-400"
              >
                {loading ? (
                  <span className="h-5 w-5 animate-spin rounded-full border-2 border-current border-t-transparent" />
                ) : (
                  <svg
                    xmlns="http://www.w3.org/2000/svg"
                    width="22"
                    height="22"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="2.5"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <path d="M12 19V5" />
                    <path d="m5 12 7-7 7 7" />
                  </svg>
                )}
              </button>
            </div>
          </form>

          {/* AI disclaimer */}
          <p className="mt-2 text-center text-[11px] leading-relaxed text-muted">
            AI-generated answers may be inaccurate.
            Verify cited sources. Each question is independent.
          </p>
        </div>
      </div>
    </div>
  )
}

// Chat route.
export default function Chat() {
  const [params] = useSearchParams()

  let selected = params.get('repo')

  if (!selected) {
    try {
      selected = sessionStorage.getItem('repo')
    } catch {
      // Browser storage unavailable.
    }
  }

  const repo = parseRepoId(selected)

  return (
    <div className="flex h-full min-h-0 flex-col overflow-hidden">
      {repo ? (
        <ChatPanel
          key={
            (repo.owner + '/' + repo.repo).toLowerCase()
          }
          repo={repo}
        />
      ) : (
        <div className="flex min-h-0 flex-1 items-center justify-center overflow-y-auto p-6">
          <section className="card w-full max-w-lg space-y-4 p-6 text-center">

            <h1 className="page-title">
              AI Repository Chat
            </h1>

            <p className="text-sm text-muted">
              Select a valid repository to start asking
              questions about its codebase.
            </p>

            <Link
              to="/"
              className="btn btn-primary"
            >
              Analyse repository
            </Link>

            {USE_MOCK && (
              <div className="space-y-3 border-t border-line pt-4">
                <p className="text-sm font-semibold">
                  Try a sample repository
                </p>

                <div className="flex flex-wrap justify-center gap-3">
                  {DEMOS.map(id => (
                    <Link
                      key={id}
                      className="link text-sm"
                      to={
                        '/chat?repo=' +
                        encodeURIComponent(id)
                      }
                    >
                      {id}
                    </Link>
                  ))}
                </div>
              </div>
            )}
          </section>
        </div>
      )}
    </div>
  )
}