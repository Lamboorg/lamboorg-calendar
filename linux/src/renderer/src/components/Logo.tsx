/** The Lamboorg claw mark (same shape as resources/icon.svg). Uses currentColor. */
export function LogoMark({ size = 22, className }: { size?: number; className?: string }) {
  return (
    <svg className={className} width={size} height={size} viewBox="8 2 56 64" aria-hidden="true">
      <path
        fill="currentColor"
        d="M20 4C25 18 28 31 27 41C26.6 45 29 47 33 46.4C41 45.2 50 41.5 60 36C51 46.5 38 55.5 22 58C14.5 59.2 10.5 54.5 11.2 47.5C12.6 33 15.5 18 20 4Z"
      />
      <path
        fill="currentColor"
        d="M25.2 55.6C27.6 56.4 29.4 57.6 29.6 60.4C29.8 63 28 64.6 26.4 64.2C24.8 63.8 24.4 61.6 25 59.6C25.3 58.4 25.4 57 25.2 55.6Z"
      />
    </svg>
  )
}

export function Wordmark({ className }: { className?: string }) {
  return (
    <span className={`wordmark ${className ?? ''}`}>
      LAMBOORG<span className="wordmark__thin"> CALENDAR</span>
    </span>
  )
}
