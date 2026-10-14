import { numeric, type SparkFinding, type SparkSource, type UnknownRecord } from './model.ts';

export const WORLD_BUSY_CHUNK_CAP = 36;

export const COMPARE_OTHER_CAP = 3;

export const COMPARE_BAR_COLORS = [
  'var(--wt-ch-tps)',
  'var(--wt-ch-mspt)',
  'var(--wt-ch-cpu)',
  'var(--wt-ch-heap)',
] as const;

export function isAttentionSeverity(severity: string): boolean {
  return (
    severity === 'critical'
    || severity === 'danger'
    || severity === 'error'
    || severity === 'warn'
    || severity === 'warning'
  );
}

export function sourceIdFromFinding(findingId: string): string {
  const match = /^spark\.source\.([^.]+)/.exec(findingId);
  return match?.[1] ?? '';
}

export function isInternalEvidencePath(path: string): boolean {
  const p = path.trim();
  if (!p) return true;
  if (/^[a-z][a-z0-9_]*(\.[a-z0-9_]+)+$/i.test(p)) return true;
  if (p.includes('_rollups') || p.startsWith('context.') || p.startsWith('analysis.')) return true;
  return false;
}

export function hotspotTypeSharePct(hotspot: UnknownRecord): number | null {
  const top = numeric(hotspot.top_count, NaN);
  const total = numeric(hotspot.total_entities, NaN);
  if (!Number.isFinite(top) || !Number.isFinite(total) || top <= 0 || total <= 0) return null;
  return (top / total) * 100;
}

export type FindingListEntry =
  | { kind: 'group'; id: string; label: string }
  | { kind: 'finding'; id: string; finding: SparkFinding; rank: number };

export function findingListEntries(rows: SparkFinding[]): FindingListEntry[] {
  const attention = rows.filter((row) => isAttentionSeverity(row.severity));
  const context = rows.filter((row) => !isAttentionSeverity(row.severity));
  const out: FindingListEntry[] = [];
  if (attention.length) {
    out.push({ kind: 'group', id: 'group-start', label: 'Start here' });
    attention.forEach((finding, index) => {
      out.push({ kind: 'finding', id: finding.id, finding, rank: index + 1 });
    });
  }
  if (context.length) {
    out.push({ kind: 'group', id: 'group-context', label: 'Also noted' });
    context.forEach((finding, index) => {
      out.push({
        kind: 'finding',
        id: finding.id,
        finding,
        rank: attention.length + index + 1,
      });
    });
  }
  return out;
}

export type RankedSourceRow = {
  id: string;
  label: string;
  detail: string;
  value: number;
  altValue: number;
  altLabel: string;
};

export function rankSourcesForDesk(
  rows: SparkSource[],
  metric: 'own' | 'involvement',
  limit = 15,
): RankedSourceRow[] {
  return rows
    .slice()
    .sort((a, b) => (metric === 'own' ? b.ownPct - a.ownPct : b.involvementPct - a.involvementPct))
    .slice(0, limit)
    .map((source) => ({
      id: source.id,
      label: source.label,
      detail: source.topLabel || `${source.methodCount} sampled methods`,
      value: metric === 'own' ? source.ownPct : source.involvementPct,
      altValue: metric === 'own' ? source.involvementPct : source.ownPct,
      altLabel: metric === 'own' ? 'on stack' : 'own code',
    }));
}

export function modOwnPctSeries(
  current: SparkSource[],
  others: SparkSource[][],
  limit = 8,
): Array<{ id: string; label: string; values: number[] }> {
  return current.slice(0, limit).map((source) => ({
    id: source.id,
    label: source.label,
    values: [
      source.ownPct,
      ...others.map((list) => list.find((item) => item.id === source.id)?.ownPct ?? 0),
    ],
  }));
}

export function modOwnPctPairs(
  current: SparkSource[],
  other: SparkSource[],
  limit = 8,
): Array<{ id: string; label: string; current: number; other: number }> {
  return modOwnPctSeries(current, [other], limit).map((row) => ({
    id: row.id,
    label: row.label,
    current: row.values[0] ?? 0,
    other: row.values[1] ?? 0,
  }));
}

export function toggleCompareOther(selected: string[], path: string): string[] {
  if (selected.includes(path)) return selected.filter((item) => item !== path);
  if (selected.length >= COMPARE_OTHER_CAP) return selected;
  return [...selected, path];
}

export function compareDeltaTone(
  current: number,
  other: number,
  lowerBetter: boolean,
): 'better' | 'worse' | 'same' {
  const delta = current - other;
  if (delta === 0) return 'same';
  const better = (delta < 0) === lowerBetter;
  return better ? 'better' : 'worse';
}

export function mergeCompareConfigColumns(
  pairwise: Array<Array<{ key: string; baseline: string; target: string }>>,
): Array<{ key: string; current: string; others: string[] }> {
  const keys = new Set<string>();
  for (const pack of pairwise) {
    for (const row of pack) keys.add(row.key);
  }
  return [...keys].map((key) => {
    let current = '—';
    const others = pairwise.map((pack) => {
      const row = pack.find((item) => item.key === key);
      if (!row) return '—';
      current = row.target || '—';
      return row.baseline || '—';
    });
    return { key, current, others };
  });
}

export function shortProfileLabel(fileName: string): string {
  const base = fileName.replace(/\.sparkprofile$/i, '');
  const stamped = /^(.*?)(?:_profile)?-?(\d{4}-\d{2}-\d{2})[_-](\d{2}[.:]\d{2}[.:]\d{2})$/.exec(base);
  if (stamped) {
    const prefix = stamped[1]?.replace(/[_-]+$/g, '') || 'profile';
    return `${prefix} · ${stamped[3]?.replaceAll(':', '.')}`;
  }
  if (base.length <= 44) return base;
  return `${base.slice(0, 22)}…${base.slice(-16)}`;
}

export function confidenceLabel(value: string): string {
  if (value === 'observed') return 'Measured';
  if (value === 'correlated') return 'Likely related';
  if (value === 'contextual') return 'Worth checking';
  return value;
}

export function severityLabel(value: string): string {
  if (value === 'critical' || value === 'danger' || value === 'error') return 'Critical';
  if (value === 'warn' || value === 'warning' || value === 'degraded') return 'Warn';
  if (value === 'info') return 'Info';
  if (value === 'ok' || value === 'healthy' || value === 'good') return 'Ok';
  return value ? value.charAt(0).toUpperCase() + value.slice(1) : 'Note';
}

export function severityTone(value: string): 'ok' | 'warn' | 'danger' | 'neutral' {
  if (value === 'critical' || value === 'danger' || value === 'error') return 'danger';
  if (value === 'warn' || value === 'warning' || value === 'degraded') return 'warn';
  if (value === 'ok' || value === 'healthy' || value === 'good') return 'ok';
  return 'neutral';
}
