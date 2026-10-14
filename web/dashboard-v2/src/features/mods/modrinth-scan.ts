export const MODRINTH_SCAN_STAGES = [
  { id: 'prepare', label: 'Preparing scan' },
  { id: 'hash', label: 'Hashing jars' },
  { id: 'cache', label: 'Checking cache' },
  { id: 'version_files', label: 'Looking up version files' },
  { id: 'projects', label: 'Fetching projects' },
  { id: 'compat', label: 'Checking compatible updates' },
  { id: 'impact', label: 'Analyzing pack impact' },
  { id: 'persist', label: 'Saving results' },
  { id: 'done', label: 'Done' },
] as const;

export type StageStatus = 'done' | 'active' | 'pending';

export function stageIndex(stageId: string | null | undefined): number {
  if (!stageId) return -1;
  return MODRINTH_SCAN_STAGES.findIndex((s) => s.id === stageId);
}

export function stageStatus(
  stageId: string,
  activeId: string | null | undefined,
  running: boolean,
  success: boolean | null | undefined,
): StageStatus {
  const idx = stageIndex(stageId);
  const activeIdx = stageIndex(activeId);
  if (!running && success === true) return 'done';
  if (!running && success === false && idx <= activeIdx) return 'done';
  if (!running && success === false && idx > activeIdx) return 'pending';
  if (idx < activeIdx) return 'done';
  if (idx === activeIdx) return 'active';
  return 'pending';
}

export function formatEta(seconds: number | null | undefined): string | null {
  if (seconds == null || !Number.isFinite(seconds)) return null;
  const sec = Math.max(0, Math.round(seconds));
  if (sec < 60) return `~${sec}s`;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return s ? `~${m}m ${s}s` : `~${m}m`;
}

export function pct(n: number | null | undefined): string {
  if (n == null || !Number.isFinite(Number(n))) return '—';
  return `${Math.round(Number(n))}%`;
}

export const MODRINTH_STAGE_BANDS = [
  { id: 'hash', label: 'Hash', stageIds: ['prepare', 'hash', 'cache'] },
  { id: 'lookup', label: 'Lookup', stageIds: ['version_files', 'projects'] },
  { id: 'compat', label: 'Updates', stageIds: ['compat'] },
  { id: 'impact', label: 'Impact', stageIds: ['impact', 'persist', 'done'] },
] as const;

export function bandStatus(
  band: (typeof MODRINTH_STAGE_BANDS)[number],
  activeId: string | null | undefined,
  running: boolean,
  success: boolean | null | undefined,
): StageStatus {
  const statuses = band.stageIds.map((id) => stageStatus(id, activeId, running, success));
  if (statuses.some((s) => s === 'active')) return 'active';
  if (statuses.every((s) => s === 'done')) return 'done';
  if (statuses.every((s) => s === 'pending')) return 'pending';
  return 'active';
}

function cell(row: Record<string, unknown>, key: string): string {
  const v = row[key];
  if (v == null) return '';
  const s = String(v).trim();
  return s;
}

export function scanRowId(row: Record<string, unknown>): string {
  return cell(row, 'id') || cell(row, 'mod_id');
}

export function scanRowTitle(row: Record<string, unknown>): string {
  return (
    cell(row, 'modrinth_title') ||
    cell(row, 'display_name') ||
    cell(row, 'title') ||
    scanRowId(row) ||
    'Unknown jar'
  );
}

export function scanRowMatched(row: Record<string, unknown>): boolean {
  return Boolean(
    cell(row, 'modrinth_project_id') || cell(row, 'modrinth_slug') || cell(row, 'modrinth_url'),
  );
}

export function scanRowOutdated(row: Record<string, unknown>): boolean {
  return row.modrinth_outdated === true;
}

export function classifyScanRows(rows: Record<string, unknown>[]): {
  matched: Record<string, unknown>[];
  unmatched: Record<string, unknown>[];
  outdated: Record<string, unknown>[];
} {
  const matched = rows.filter(scanRowMatched);
  const unmatched = rows.filter((r) => scanRowId(r) && !scanRowMatched(r));
  const outdated = rows.filter(scanRowOutdated);
  if (outdated.length || matched.length) {
    return { matched, unmatched, outdated };
  }
  return { matched: [], unmatched: [], outdated: rows };
}

export function modrinthLookupLead(opts: {
  coverage: number | null;
  matched: number | null;
  jars: number | null;
  outdated: number | null;
  unmatched: number | null;
  scanned: boolean;
}): string {
  if (!opts.scanned) {
    return 'Run a scan to match jars against Modrinth. WatchTower never downloads them.';
  }
  const cov =
    opts.coverage != null && Number.isFinite(opts.coverage)
      ? `${Math.round(opts.coverage)}%`
      : opts.jars && opts.matched != null
        ? `${opts.matched} of ${opts.jars}`
        : null;
  const newer =
    opts.outdated != null && opts.outdated > 0
      ? opts.outdated === 1
        ? '1 has a newer build.'
        : `${opts.outdated} have a newer build.`
      : 'No newer builds in this scan.';
  if (cov) return `${cov} of this pack is on Modrinth. ${newer}`;
  return newer;
}
