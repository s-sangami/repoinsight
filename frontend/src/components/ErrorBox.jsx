import { Link } from 'react-router-dom'
import { AlertIcon } from './ui/icons'

export default function ErrorBox({ message, onRetry }) {
  return (
    <div className="card mx-auto mt-12 max-w-xl p-8 text-center">
      <span className="mx-auto flex h-12 w-12 items-center justify-center rounded-full bg-red-50 text-red-600">
        <AlertIcon className="h-6 w-6" />
      </span>

      <h2 className="mt-4 text-lg font-semibold">Something went wrong</h2>
      <p className="mt-2 text-sm text-muted">{message}</p>

      <div className="mt-6 flex flex-wrap justify-center gap-3">
        {onRetry && (
          <button onClick={onRetry} className="btn btn-primary">
            Try again
          </button>
        )}
        <Link to="/" className="btn btn-outline">
          Enter another repository
        </Link>
      </div>
    </div>
  )
}
