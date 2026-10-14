import type { ReactNode } from 'react';
import { cn } from '@/lib/utils';

export function SparkVital({
  label,
  value,
  unit,
  tone = 'default',
}: {
  label: string;
  value: string;
  unit?: string;
  tone?: 'danger' | 'warn' | 'ok' | 'default';
}) {
  return (
    <div>
      <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">{label}</p>
      <p
        className={cn(
          'm-0 font-mono text-3xl font-semibold tabular-nums leading-none text-foreground',
          tone === 'danger' && 'text-[color:var(--wt-danger)]',
          tone === 'warn' && 'text-[color:var(--wt-warn)]',
          tone === 'ok' && 'text-[color:var(--wt-ok)]',
        )}
      >
        {value}
        {unit ? <span className="ml-1 text-base font-normal text-muted-foreground">{unit}</span> : null}
      </p>
    </div>
  );
}

export function DeskSparkFrame({
  eyebrow,
  title,
  status,
  summary,
  action,
  vitals,
  main,
  aside,
}: {
  eyebrow: string;
  title: ReactNode;
  status?: ReactNode;
  summary?: ReactNode;
  action?: ReactNode;
  vitals?: ReactNode;
  main: ReactNode;
  aside?: ReactNode;
}) {
  return (
    <div className="flex min-h-0 min-w-0 flex-1 flex-col">
      <header className="shrink-0 border-b border-border bg-[color:var(--wt-bg3)] px-4 py-3">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0">
            <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
              {eyebrow}
            </p>
            <div className="mt-1 flex flex-wrap items-center gap-2">
              <h2 className="m-0 font-heading text-xl font-bold text-foreground">{title}</h2>
              {status}
            </div>
            {summary ? (
              <div className="mt-2 max-w-[62ch] font-mono text-xs leading-relaxed text-muted-foreground">
                {summary}
              </div>
            ) : null}
          </div>
          {action ? <div className="shrink-0">{action}</div> : null}
        </div>
        {vitals ? (
          <div className="mt-4 flex flex-wrap gap-x-6 gap-y-3" aria-label="Capture vitals">
            {vitals}
          </div>
        ) : null}
      </header>
      <div className="grid min-h-0 flex-1 grid-cols-1 gap-4 p-4 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
        <div className="min-h-0 min-w-0">{main}</div>
        {aside ? <aside className="min-h-0 min-w-0 lg:border-l lg:border-border lg:pl-4">{aside}</aside> : null}
      </div>
    </div>
  );
}
