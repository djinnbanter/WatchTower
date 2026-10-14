import type { Tone } from '../fixtures.ts';
import { asRecord, str } from './utils.ts';

export function resolveDeskServerName(
  meta: Record<string, unknown>,
  facts: Record<string, unknown>,
): string {
  const server = asRecord(facts.server);
  const factsMeta = asRecord(facts.meta);
  return str(meta.server_name) || str(server.name) || str(factsMeta.hostname) || '';
}

export function formatUptime(seconds: number | null | undefined): string {
  if (seconds == null || Number.isNaN(Number(seconds))) return '';
  const s = Math.max(0, Math.floor(Number(seconds)));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (h > 48) return `${Math.floor(h / 24)}d ${h % 24}h`;
  if (h > 0) return `${h}h ${m}m`;
  if (m > 0) return `${m}m`;
  return `${s}s`;
}

export function uptimeFromPayloads(
  live: Record<string, unknown>,
  facts: Record<string, unknown>,
): string {
  const latest = asRecord(live.latest);
  const system = asRecord(facts.system);
  const sec = latest.java_uptime_sec ?? system.uptime_seconds ?? system.uptime_sec;
  const n = typeof sec === 'number' ? sec : Number(sec);
  // 0 means the host could not report uptime (no /proc on Windows), not a server that just started.
  if (!Number.isFinite(n) || n <= 0) return '';
  return formatUptime(n);
}

export function loaderSubline(facts: Record<string, unknown>, settings: Record<string, unknown>): string {
  const meta = asRecord(facts.meta);
  const loader = str(meta.loader);
  const port = settings.dashboard_port ?? settings.port;
  const parts: string[] = [];
  if (loader) parts.push(loader);
  if (port != null && String(port).trim()) parts.push(`:${String(port)}`);
  return parts.join(' · ');
}

export function scorecardTone(grade: string): Tone {
  const g = grade.toLowerCase();
  if (g === 'critical' || g === 'danger') return 'danger';
  if (g === 'degraded' || g === 'warning' || g === 'warn') return 'warn';
  if (g === 'healthy' || g === 'ok' || g === 'good') return 'ok';
  return 'default';
}

/**
 * Letter for the Overview grade tile. The jar sends only scorecard.grade
 * (healthy / degraded / critical); a letter from the server wins when present.
 * Unknown status stays empty so the tile fails closed.
 */
export function gradeLetter(serverLetter: string, grade: string): string {
  const letter = serverLetter.trim();
  if (letter && letter !== '—') return letter;
  const g = grade.toLowerCase();
  if (g === 'critical') return 'F';
  if (g === 'degraded') return 'C';
  if (g === 'healthy') return 'A';
  return '';
}
