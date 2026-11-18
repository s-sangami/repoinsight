export default function Loader({ text = 'Analyzing repository...' }) {
  return (
    <div
      className="flex min-h-[50vh] flex-col items-center justify-center gap-4 p-12 text-muted"
      role="status"
    >
      <span className="h-10 w-10 animate-spin rounded-full border-4 border-brand-100 border-t-brand-600" />
      <span className="text-sm font-medium">{text}</span>
    </div>
  )
}
