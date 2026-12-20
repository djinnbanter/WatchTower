/** One stroke glyph on the Desk's 20 unit grid (stroke 1.75, square caps). Rail and Settings draw theirs with this. */
export function Glyph({ d, size = 18, className }: { d: string; size?: number; className?: string }) {
  return (
    <svg
      aria-hidden="true"
      className={className}
      width={size}
      height={size}
      viewBox="0 0 20 20"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.75"
      strokeLinecap="square"
      style={{ flex: 'none' }}
    >
      <path d={d} />
    </svg>
  );
}
