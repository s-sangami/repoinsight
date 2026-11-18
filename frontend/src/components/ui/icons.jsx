function Svg({ className = 'h-5 w-5', children }) {
  return (
    <svg
      width="20"
      height="20"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      className={className}
    >
      {children}
    </svg>
  )
}

export function SearchIcon({ className }) {
  return (
    <Svg className={className}>
      <circle cx="11" cy="11" r="7" />
      <path d="m20 20-3.5-3.5" />
    </Svg>
  )
}

export function FilesIcon({ className }) {
  return (
    <Svg className={className}>
      <path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z" />
      <path d="M14 3v5h5" />
    </Svg>
  )
}

export function AlertIcon({ className }) {
  return (
    <Svg className={className}>
      <path d="M12 3 2.5 20h19z" />
      <path d="M12 10v4M12 17.5v.01" />
    </Svg>
  )
}

export function GaugeIcon({ className }) {
  return (
    <Svg className={className}>
      <path d="M4 16a8 8 0 1 1 16 0" />
      <path d="m12 16 4-5" />
    </Svg>
  )
}

export function ArrowLeftIcon({ className }) {
  return (
    <Svg className={className}>
      <path d="M19 12H5m6-6-6 6 6 6" />
    </Svg>
  )
}

export function UsersIcon({ className }) {
  return (
    <Svg className={className}>
      <circle cx="9" cy="8" r="3.5" />
      <path d="M2.5 20a6.5 6.5 0 0 1 13 0M16 4.5a3.5 3.5 0 0 1 0 7M18 14.5a6.5 6.5 0 0 1 3.5 5.5" />
    </Svg>
  )
}

export function NetworkIcon({ className }) {
  return (
    <Svg className={className}>
      <circle cx="12" cy="5" r="2.5" />
      <circle cx="5" cy="19" r="2.5" />
      <circle cx="19" cy="19" r="2.5" />
      <path d="m11 7.3-5 9.4M13 7.3l5 9.4M7.5 19h9" />
    </Svg>
  )
}

export function CogIcon({ className }) {
  return (
    <Svg className={className}>
      <circle cx="12" cy="12" r="3" />
      <path d="M12 2v3M12 19v3M4.2 4.2l2.1 2.1M17.7 17.7l2.1 2.1M2 12h3M19 12h3M4.2 19.8l2.1-2.1M17.7 6.3l2.1-2.1" />
    </Svg>
  )
}

export function InfoIcon({ className }) {
  return (
    <Svg className={className}>
      <circle cx="12" cy="12" r="9" />
      <path d="M12 11v5M12 7.5v.01" />
    </Svg>
  )
}

export function LogoMark({ className = 'h-8 w-8' }) {
  return (
    <span
      className={`${className} inline-flex items-center justify-center rounded-xl text-white shadow-sm`}
      style={{
        backgroundImage:
          'linear-gradient(135deg, var(--color-brand-600), var(--color-violet-600))',
      }}
    >
      <SearchIcon className="h-4 w-4" />
    </span>
  )
}
