export function Mark({ height = 32, className }: { height?: number; className?: string }) {
  return (
    <svg
      aria-hidden="true"
      className={className}
      width={(height * 14) / 26.8}
      height={height}
      viewBox="9 1.6 14 26.8"
      style={{ flex: 'none', display: 'block', overflow: 'visible' }}
    >
      <g className="mark-b1">
        <polygon points="16,15.8 22,18.8 16,21.8 10,18.8" style={{ fill: 'var(--mk-1t)' }} />
        <polygon points="10,18.8 16,21.8 16,27.8 10,24.8" style={{ fill: 'var(--mk-1l)' }} />
        <polygon points="16,21.8 22,18.8 22,24.8 16,27.8" style={{ fill: 'var(--mk-1r)' }} />
      </g>
      <g className="mark-b2">
        <polygon points="16,9.0 22,12.0 16,15.0 10,12.0" style={{ fill: 'var(--mk-2t)' }} />
        <polygon points="10,12.0 16,15.0 16,21.0 10,18.0" style={{ fill: 'var(--mk-2l)' }} />
        <polygon points="16,15.0 22,12.0 22,18.0 16,21.0" style={{ fill: 'var(--mk-2r)' }} />
      </g>
      <g className="mark-b3">
        <polygon points="16,2.2 22,5.2 16,8.2 10,5.2" style={{ fill: 'var(--mk-3t)' }} />
        <polygon points="10,5.2 16,8.2 16,14.2 10,11.2" style={{ fill: 'var(--mk-3l)' }} />
        <polygon points="16,8.2 22,5.2 22,11.2 16,14.2" style={{ fill: 'var(--mk-3r)' }} />
      </g>
    </svg>
  );
}

export function Wordmark({ size = 15 }: { size?: number }) {
  return (
    <span className="wordmark" style={{ fontSize: size }}>
      <span className="wordmark-watch">WATCH</span>
      <span className="wordmark-tower">TOWER</span>
    </span>
  );
}
