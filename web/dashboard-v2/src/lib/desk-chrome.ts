import { cn } from './utils';

/** Instrument channel inks — match styles.css --wt-ch-* */
export const WT_INK = {
  tps: 'var(--wt-ch-tps)',
  mspt: 'var(--wt-ch-mspt)',
  heap: 'var(--wt-ch-heap)',
  cpu: 'var(--wt-ch-cpu)',
  players: 'var(--wt-ch-players)',
  disk: 'var(--wt-ch-disk)',
} as const;

export type WtSeverity = 'ok' | 'warn' | 'info' | 'danger' | 'neutral';

export function wtSeverityBadge(severity: WtSeverity, extra?: string) {
  return cn(
    'border font-mono',
    severity === 'ok' &&
      'text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)]',
    severity === 'warn' &&
      'text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]',
    severity === 'info' &&
      'text-[color:var(--wt-info)] border-[color:color-mix(in_srgb,var(--wt-info)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-info)_10%,transparent)]',
    severity === 'danger' &&
      'text-[color:var(--wt-danger)] border-[color:color-mix(in_srgb,var(--wt-danger)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-danger)_10%,transparent)]',
    severity === 'neutral' &&
      'text-[color:var(--wt-text-mid)] border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]',
    extra,
  );
}

export function wtSegmentToggle(active: boolean) {
  return cn(
    'border px-2.5 py-1 font-heading text-xs transition-colors cursor-pointer',
    active
      ? 'border-[color:var(--wt-accent)] bg-[color:var(--wt-accent-soft)] text-[color:var(--wt-accent)] font-bold'
      : 'border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] text-muted-foreground hover:text-foreground hover:border-[color:color-mix(in_srgb,var(--wt-accent)_35%,var(--wt-line))]',
  );
}

export function wtRowHighlight(kind: 'warn' | 'ok' | false) {
  if (kind === 'warn') return 'bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,var(--wt-bg1))]';
  if (kind === 'ok') return 'bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,var(--wt-bg1))]';
  return '';
}

/** Darker chrome for plate title bars so they sit off the card face. */
export const WT_PLATE_HEAD_BG = 'bg-[color:var(--wt-bg3)]';
