import type { ReactNode } from 'react';
import { Plate } from './Plate';

/** Shared page chrome — Live header pattern for every POC page. */
export function PageHeader({
  group,
  title,
  sub,
  aside,
}: {
  group: string;
  title: string;
  sub: string;
  aside?: ReactNode;
}) {
  return (
    <header className="flex flex-wrap items-end justify-between gap-4 px-0.5">
      <div className="min-w-0">
        <p className="wt-meta text-[0.68rem] text-[color:var(--wt-accent)] font-semibold">{group}</p>
        <h1 className="mt-1.5 wt-display text-[clamp(1.5rem,3.5vw,2.25rem)] text-[color:var(--wt-text)] tracking-tight">
          {title}
        </h1>
        <p className="mt-1 max-w-[75ch] text-xs text-[color:var(--wt-text-mid)] font-mono leading-relaxed">{sub}</p>
      </div>
      {aside ? <div className="flex flex-col items-end gap-2.5">{aside}</div> : null}
    </header>
  );
}

/**
 * Shared desk hero — Live Health | Signals plate.
 * Left: verdict. Right: signal list / secondary panel + optional CTA.
 */
export function DeskHero({
  label,
  title,
  titleColor,
  detail,
  sideLabel,
  side,
  sideClassName = 'bg-[color:var(--wt-bg0)]',
}: {
  label: string;
  title: ReactNode;
  titleColor?: string;
  detail: ReactNode;
  sideLabel: string;
  side: ReactNode;
  sideClassName?: string;
}) {
  return (
    <Plate powerBeam={true} className="grid gap-px overflow-hidden bg-[color:var(--wt-line)] lg:grid-cols-[minmax(0,0.9fr)_minmax(0,1.1fr)]">
      <div className="bg-[color:var(--wt-bg1)] px-6 py-6 md:px-7 md:py-7">
        <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)]">{label}</p>
        <div
          className="mt-2 m-0 wt-display text-[clamp(2rem,5vw,3rem)] leading-none"
          style={titleColor ? { color: titleColor } : undefined}
        >
          {title}
        </div>
        <div className="mt-3 text-xs leading-relaxed text-[color:var(--wt-text-mid)]">
          {detail}
        </div>
      </div>
      <div className={`${sideClassName} px-6 py-6 md:px-7 md:py-7`}>
        <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)]">{sideLabel}</p>
        {side}
      </div>
    </Plate>
  );
}

/** Clean signal row with semantic status beacon dot (Zero left-border stripes). */
export function DeskSignal({
  title,
  detail,
  toneColor: color,
}: {
  title: ReactNode;
  detail?: ReactNode;
  toneColor: string;
}) {
  return (
    <li className="bg-[color:var(--wt-bg1)] px-3 py-2.5 border border-[color:var(--wt-line)] transition-colors hover:border-[color:var(--wt-line-strong)]">
      <div className="flex items-center gap-2">
        <span
          className="h-2 w-2 rounded-full shrink-0"
          style={{ backgroundColor: color }}
        />
        <p className="m-0 text-xs font-semibold text-[color:var(--wt-text)] truncate">{title}</p>
      </div>
      {detail ? (
        <p className="mt-1 m-0 text-[0.7rem] leading-snug text-[color:var(--wt-text-mid)] font-mono">
          {detail}
        </p>
      ) : null}
    </li>
  );
}
