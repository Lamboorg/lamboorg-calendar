/** A small morphing "symbiote" blob used as the loading indicator. */
export function Spinner({ size = 16, className = '' }: { size?: number; className?: string }) {
  return <span className={`blob-spinner ${className}`} style={{ width: size, height: size }} aria-label="Loading" />
}
