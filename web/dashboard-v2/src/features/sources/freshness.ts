import { str } from '@/lib/utils';

export function freshnessTone(
  iso: string | null,
  warnMinutes: number,
): 'ok' | 'warn' | 'danger' {
  if (!iso) return 'danger';
  const t = Date.parse(iso);
  if (!Number.isFinite(t)) return 'danger';
  const minutes = (Date.now() - t) / 60_000;
  if (minutes < warnMinutes) return 'ok';
  if (minutes < warnMinutes * 3) return 'warn';
  return 'danger';
}

export function secondsUntil(
  lastIso: string | null,
  intervalSec: number | null,
  nowMs: number,
): number | null {
  if (!lastIso || intervalSec == null || !Number.isFinite(intervalSec) || intervalSec <= 0) {
    return null;
  }
  const last = Date.parse(lastIso);
  if (!Number.isFinite(last)) return null;
  return Math.max(0, Math.round((last + intervalSec * 1000 - nowMs) / 1000));
}

export function pickIso(...candidates: unknown[]): string | null {
  for (const c of candidates) {
    const s = str(c).trim();
    if (s && Number.isFinite(Date.parse(s))) return s;
  }
  return null;
}
