import { useState } from 'react'
import { NavLink, useSearchParams } from 'react-router-dom'
import { LogoMark } from './ui/icons'

const links = [
  { to: '/', label: 'Home', end: true },
  { to: '/dashboard', label: 'Dashboard' },
  { to: '/onboarding', label: 'Onboarding' },
  { to: '/chat', label: 'AI Chat' },
  { to: '/installed', label: 'My Repositories' },
]

const linkClass = ({ isActive }) =>
  'block rounded-lg px-3.5 py-2 text-sm font-medium transition ' +
  (
    isActive
      ? 'bg-brand-50 text-brand-700'
      : 'text-slate-600 hover:bg-slate-100 hover:text-ink'
  )

export default function Navbar() {
  const [open, setOpen] = useState(false)
  const [params] = useSearchParams()

  const repo = params.get('repo')

  function destination(path) {
    if (
      repo &&
      ['/dashboard', '/onboarding', '/chat'].includes(path)
    ) {
      return path + '?repo=' + encodeURIComponent(repo)
    }

    return path
  }

  return (
    <nav className="sticky top-0 z-30 border-b border-line bg-white/80 backdrop-blur">
      <div className="mx-auto flex max-w-6xl items-center justify-between px-4 py-3 md:px-6">
        <span className="flex items-center gap-2.5 text-lg font-bold tracking-tight">
          <LogoMark />
          RepoInsight
        </span>

        {/* Desktop links */}
        <div className="hidden gap-1 md:flex">
          {links.map(l => (
            <NavLink
              key={l.to}
              to={destination(l.to)}
              end={l.end}
              className={linkClass}
            >
              {l.label}
            </NavLink>
          ))}
        </div>

        {/* Mobile menu button */}
        <button
          type="button"
          className="rounded-lg border border-line bg-white px-3 py-1.5 text-sm font-medium text-slate-700 md:hidden"
          onClick={() => setOpen(!open)}
          aria-label="Toggle menu"
          aria-expanded={open}
          aria-controls="mobile-navigation"
        >
          {open ? 'Close' : 'Menu'}
        </button>
      </div>

      {/* Mobile links */}
      {open && (
        <div
          id="mobile-navigation"
          className="space-y-1 px-4 pb-3 md:hidden"
        >
          {links.map(l => (
            <NavLink
              key={l.to}
              to={destination(l.to)}
              end={l.end}
              className={linkClass}
              onClick={() => setOpen(false)}
            >
              {l.label}
            </NavLink>
          ))}
        </div>
      )}
    </nav>
  )
}