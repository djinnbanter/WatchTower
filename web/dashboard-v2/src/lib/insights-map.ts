import type { BuildStorageTreemapTreeInput } from '../features/insights/panels/storage-treemap-tree.ts';
import { localizeHourOfWeekCells, localizeHourRows } from './datetime.ts';
import { asArray, asRecord, str } from './utils.ts';

export type InsightsWindow = '7d' | '30d';

export function finiteNum(v: unknown): number | undefined {
  if (typeof v === 'number' && Number.isFinite(v)) return v;
  if (typeof v === 'string' && v.trim() !== '') {
    const n = Number(v);
    if (Number.isFinite(n)) return n;
  }
  return undefined;
}

function dashRecord(dash: unknown): Record<string, unknown> {
  return asRecord(dash);
}

export type SummaryMapped = {
  tpsAvg?: number;
  msptP95?: number;
  lowTpsMin?: number;
  playersPeak?: number;
  sampleMinutes?: number;
  stickyCount?: number;
  outlierCount?: number;
  relatedCount?: number;
  compare: Record<string, { current?: number; prior?: number; delta?: number }>;
};

export function mapSummary(
  dash: unknown,
  window: InsightsWindow,
): { ok: true; summary: SummaryMapped; window: InsightsWindow } | { ok: false } {
  const d = dashRecord(dash);
  const ext = asRecord(d.summary_extended);
  const basic = asRecord(d.summary);
  const raw = Object.keys(ext).length ? ext : basic;
  if (!Object.keys(raw).length) return { ok: false };

  const related = asArray(d.related_events);
  const compareRaw = asRecord(asRecord(d.period_compare).deltas);
  const compare: SummaryMapped['compare'] = {};
  for (const [key, val] of Object.entries(compareRaw)) {
    const row = asRecord(val);
    compare[key] = {
      current: finiteNum(row.current),
      prior: finiteNum(row.prior),
      delta: finiteNum(row.delta),
    };
  }

  return {
    ok: true,
    window,
    summary: {
      tpsAvg: finiteNum(raw.tps_avg) ?? finiteNum(raw.avg_tps),
      msptP95: finiteNum(raw.mspt_p95) ?? finiteNum(raw.p95_mspt),
      lowTpsMin: finiteNum(raw.low_tps_minutes),
      playersPeak: finiteNum(raw.players_peak),
      sampleMinutes: finiteNum(raw.sample_minutes),
      stickyCount: finiteNum(raw.sticky_episode_count),
      outlierCount: finiteNum(raw.outlier_count),
      relatedCount: finiteNum(d.related_event_count) ?? (related.length ? related.length : undefined),
      compare,
    },
  };
}

export type DailySeriesRow = {
  date: string;
  day: string;
  tps?: number;
  mspt?: number;
  heap?: number;
  cpu?: number;
  lowTps?: number;
  playersPeak?: number;
};

export function mapDailySeries(
  dash: unknown,
): { ok: true; rows: DailySeriesRow[] } | { ok: false } {
  const series = asArray<Record<string, unknown>>(dashRecord(dash).daily_series);
  if (!series.length) return { ok: false };
  const rows: DailySeriesRow[] = series.map((d) => {
    const date = str(d.date);
    const dateObj = new Date(date);
    const day = Number.isNaN(dateObj.getTime())
      ? date
      : dateObj.toLocaleDateString('en-US', { weekday: 'short' });
    return {
      date,
      day,
      tps: finiteNum(d.tps_avg),
      mspt: finiteNum(d.mspt_avg),
      heap: finiteNum(d.heap_avg),
      cpu: finiteNum(d.cpu_avg),
      lowTps: finiteNum(d.low_tps_minutes),
      playersPeak: finiteNum(d.players_peak),
    };
  });
  return { ok: true, rows };
}

export type TakeawayRow = {
  id: string;
  title: string;
  detail: string;
  severity: 'ok' | 'warn' | 'info';
  tab: string;
};

export function mapTakeaways(dash: unknown): TakeawayRow[] {
  return asArray<Record<string, unknown>>(dashRecord(dash).insights).map((ins, idx) => {
    const sev = str(ins.severity);
    const severity: TakeawayRow['severity'] =
      sev === 'warning' || sev === 'warn' ? 'warn' : sev === 'ok' ? 'ok' : 'info';
    return {
      id: str(ins.id, String(idx)),
      title: str(ins.title),
      detail: str(ins.detail),
      severity,
      tab: str(ins.tab, 'overview'),
    };
  });
}

export const HEATMAP_DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'] as const;

export type HeatmapGrid = (number | null)[][];

export function emptyHeatmapGrid(): HeatmapGrid {
  return Array.from({ length: 7 }, () => Array.from({ length: 24 }, () => null));
}

export type HourRowMapped = {
  rank: number;
  hour: string;
  hourUtc: number;
  avgPlayers?: number;
  avgMspt?: number;
  maxPlayers?: number;
  label: string;
};

function cellsFromHourOfWeek(cells: unknown): Array<Record<string, unknown>> {
  if (!Array.isArray(cells)) return [];
  return cells.filter((c): c is Record<string, unknown> => !!c && typeof c === 'object' && !Array.isArray(c));
}

export function mapHourOfWeekToGrid(
  cells: unknown,
  timeZone: string,
  now: Date = new Date(),
): { ok: true; mspt: HeatmapGrid; tps: HeatmapGrid; players: HeatmapGrid } | { ok: false } {
  const raw = cellsFromHourOfWeek(cells);
  if (!raw.length) return { ok: false };
  const localized = localizeHourOfWeekCells(raw, timeZone, now);
  if (!localized.length) return { ok: false };

  const mspt = emptyHeatmapGrid();
  const tps = emptyHeatmapGrid();
  const players = emptyHeatmapGrid();
  let painted = 0;
  for (const row of localized) {
    const dow = finiteNum(row.dow);
    const hour = finiteNum(row.hour_utc);
    if (dow == null || hour == null || dow < 0 || dow > 6 || hour < 0 || hour > 23) continue;
    const di = Math.trunc(dow);
    const hi = Math.trunc(hour);
    const m = finiteNum(row.avg_mspt);
    const t = finiteNum(row.avg_tps);
    const p = finiteNum(row.avg_players);
    if (m != null) mspt[di]![hi] = m;
    if (t != null) tps[di]![hi] = t;
    if (p != null) players[di]![hi] = p;
    if (m != null || t != null || p != null) painted += 1;
  }
  if (!painted) return { ok: false };
  return { ok: true, mspt, tps, players };
}

function mapHourRow(row: Record<string, unknown>, rank: number): HourRowMapped {
  const hourUtc = finiteNum(row.hour_utc) ?? 0;
  return {
    rank,
    hourUtc,
    hour: `${String(hourUtc).padStart(2, '0')}:00`,
    avgPlayers: finiteNum(row.avg_players),
    avgMspt: finiteNum(row.avg_mspt),
    maxPlayers: finiteNum(row.max_players),
    label: str(row.label),
  };
}

export function mapBusyQuiet(
  busyQuiet: unknown,
  timeZone: string,
  now: Date = new Date(),
): { busy: HourRowMapped[]; quiet: HourRowMapped[] } {
  const bq = asRecord(busyQuiet);
  const busyUtc = asArray<Record<string, unknown>>(bq.busy_hours);
  const quietUtc = asArray<Record<string, unknown>>(bq.quiet_hours);
  const busy = localizeHourRows(busyUtc, timeZone, now).map((row, i) => mapHourRow(row, i + 1));
  const quiet = localizeHourRows(quietUtc, timeZone, now).map((row, i) => mapHourRow(row, i + 1));
  return { busy, quiet };
}

export type PlayerBinMapped = {
  band: string;
  minutes?: number;
  share?: number;
  avgMspt?: number;
  avgTps?: number;
  avgHeap?: number;
  avgCpu?: number;
  outliers?: number;
};

export function mapPlayerBins(
  dash: unknown,
): { ok: true; bins: PlayerBinMapped[] } | { ok: false } {
  const binsRaw = asArray<Record<string, unknown>>(dashRecord(dash).player_bins);
  if (!binsRaw.length) return { ok: false };
  return {
    ok: true,
    bins: binsRaw.map((b) => ({
      band: str(b.players_band, str(b.band)),
      minutes: finiteNum(b.minutes),
      share: finiteNum(b.share),
      avgMspt: finiteNum(b.mspt_avg) ?? finiteNum(b.avgMspt),
      avgTps: finiteNum(b.tps_avg) ?? finiteNum(b.avgTps),
      avgHeap: finiteNum(b.heap_avg) ?? finiteNum(b.avgHeap),
      avgCpu: finiteNum(b.cpu_avg) ?? finiteNum(b.avgCpu),
      outliers: finiteNum(b.outliers),
    })),
  };
}

export type StickyMapped = {
  narrative: string;
  durationMin?: number;
  peakMspt?: number;
  startedAt: string;
};

export type OutlierMapped = {
  ts: string;
  msptAvg?: number;
  playersMax?: number;
  reason: string;
  memUsedGbAvg?: number;
};

export type CorrelationMapped = {
  id: string;
  label: string;
  r?: number;
  detail: string;
  severity: string;
};

export type RelatedMapped = {
  title: string;
  detail: string;
  ts: string;
  tabLink: string;
};

export function mapIncidents(dash: unknown): {
  sticky: StickyMapped[];
  outliers: OutlierMapped[];
  correlations: CorrelationMapped[];
  related: RelatedMapped[];
  empty: boolean;
} {
  const d = dashRecord(dash);
  const sticky = asArray<Record<string, unknown>>(d.sticky_lag).map((s) => ({
    narrative: str(s.narrative),
    durationMin: finiteNum(s.duration_min),
    peakMspt: finiteNum(s.peak_mspt),
    startedAt: str(s.started_at),
  }));
  const outliers = asArray<Record<string, unknown>>(d.outlier_minutes).map((o) => ({
    ts: str(o.ts, str(o.at)),
    msptAvg: finiteNum(o.mspt_avg),
    playersMax: finiteNum(o.players_max),
    reason: str(o.reason),
    memUsedGbAvg: finiteNum(o.mem_used_gb_avg),
  }));
  const correlations = asArray<Record<string, unknown>>(d.correlations).map((c, i) => ({
    id: str(c.id, String(i)),
    label: str(c.label, str(c.title, `${str(c.x)} vs ${str(c.y)}`)),
    r: finiteNum(c.r) ?? finiteNum(c.coefficient),
    detail: str(c.detail, str(c.description)),
    severity: str(c.severity, 'info'),
  }));
  const related = asArray<Record<string, unknown>>(d.related_events).map((e) => ({
    title: str(e.title, str(e.label, str(e.type))),
    detail: str(e.detail, str(e.at)),
    ts: str(e.ts, str(e.at)),
    tabLink: str(e.tab_link),
  }));
  return {
    sticky,
    outliers,
    correlations,
    related,
    empty: !sticky.length && !outliers.length && !correlations.length && !related.length,
  };
}

export type ModChangeMapped = {
  id: string;
  kind: 'added' | 'removed' | 'updated';
  name: string;
  version: string;
  prevVersion?: string;
  jar: string;
  sizeBytes?: number;
  mtime: unknown;
};

export function mapModDiff(ops: unknown): ModChangeMapped[] {
  const diff = asRecord(asRecord(asRecord(ops).mods_inventory).diff);
  const tagged: Array<{ row: Record<string, unknown>; _kind: ModChangeMapped['kind'] }> = [
    ...asArray<Record<string, unknown>>(diff.added).map((row) => ({ row, _kind: 'added' as const })),
    ...asArray<Record<string, unknown>>(diff.removed).map((row) => ({ row, _kind: 'removed' as const })),
    ...asArray<Record<string, unknown>>(diff.changed).map((row) => ({ row, _kind: 'updated' as const })),
  ];
  return tagged.map(({ row, _kind }, idx) => ({
    id: str(row.mod_id, `mod_${idx}`),
    kind: _kind,
    name: str(row.display_name, str(row.name, str(row.mod_id, 'Mod'))),
    version: str(row.version),
    prevVersion: row.prev_version != null ? str(row.prev_version) : undefined,
    jar: str(row.jar, `${str(row.mod_id, 'mod')}.jar`),
    sizeBytes: finiteNum(row.size),
    mtime: row.mtime,
  }));
}

const CHUNK_WRITE_KINDS = new Set([
  'pregen_outrunning_disk',
  'chunk_save_backlog',
  'heavy_chunk_generation',
]);

export type WorldDimMapped = {
  id: string;
  label: string;
  entities?: number;
  items?: number;
  living?: number;
  loadedChunks?: number;
  spawnChunks?: number;
  forcedChunks?: number;
  modForcedChunks?: number;
  players?: number;
  topTypes: { type: string; count?: number }[];
};

export type WorldClassifierMapped = {
  kind: string;
  dimension: string;
  headline: string;
  detail: string;
  severity: string;
};

export type WorldMapped = {
  learning: boolean;
  scannedAt?: string;
  censusAt?: string;
  pollInterval?: string;
  dimensions: WorldDimMapped[];
  classifiers: WorldClassifierMapped[];
  chunkWrite: WorldClassifierMapped[];
  compare?: { quiet?: number; busy?: number; peak?: number; ready: boolean };
};

export function mapWorldPressure(
  ops: unknown,
  dash: unknown,
): { ok: true; world: WorldMapped } | { ok: false } {
  const wp = asRecord(asRecord(ops).world_pressure);
  const dimsRaw = asArray<Record<string, unknown>>(wp.dimensions);
  if (!Object.keys(wp).length && !dimsRaw.length) return { ok: false };

  const pollInterval =
    str(wp.poll_interval) || (finiteNum(wp.poll_interval_s) != null ? `${finiteNum(wp.poll_interval_s)}s` : '');

  const classifiers = asArray<Record<string, unknown>>(wp.classifiers).map((c) => ({
    kind: str(c.kind),
    dimension: str(c.dimension),
    headline: str(c.headline),
    detail: str(c.detail),
    severity: str(c.severity),
  }));

  const cmp = asRecord(asRecord(dash).world_pressure_compare);
  const quiet = asRecord(cmp.quiet);
  const busy = asRecord(cmp.busy);
  const peak = asRecord(cmp.peak);
  const quietVal = finiteNum(quiet.entities_p95);
  const busyVal = finiteNum(busy.entities_p95);
  const peakVal = finiteNum(peak.entities_max);
  const samples = finiteNum(quiet.sample_minutes) ?? finiteNum(busy.sample_minutes);
  const ready = (samples != null && samples > 0) || (peakVal != null && peakVal > 0);

  return {
    ok: true,
    world: {
      learning: wp.learning === true,
      scannedAt: str(wp.scanned_at) || undefined,
      censusAt: str(wp.census_at) || undefined,
      pollInterval: pollInterval || undefined,
      dimensions: dimsRaw.map((d) => ({
        id: str(d.id),
        label: str(d.label, str(d.id)),
        entities: finiteNum(d.entities),
        items: finiteNum(d.items),
        living: finiteNum(d.living),
        loadedChunks: finiteNum(d.loaded_chunks),
        spawnChunks: finiteNum(d.spawn_chunks),
        forcedChunks: finiteNum(d.forced_chunks),
        modForcedChunks: finiteNum(d.mod_forced_chunks),
        players: finiteNum(d.players),
        topTypes: asArray<Record<string, unknown>>(d.top_types).map((t) => ({
          type: str(t.type),
          count: finiteNum(t.count),
        })),
      })),
      classifiers,
      chunkWrite: classifiers.filter((c) => CHUNK_WRITE_KINDS.has(c.kind)),
      compare: { quiet: quietVal, busy: busyVal, peak: peakVal, ready },
    },
  };
}

function shareRowsOf(
  rows: Record<string, unknown>[],
): BuildStorageTreemapTreeInput['dims'] {
  return rows
    .map((row) => {
      const gb = finiteNum(row.gb) ?? (finiteNum(row.mb) != null ? finiteNum(row.mb)! / 1024 : undefined);
      return {
        key: str(row.id, str(row.path, str(row.label))),
        label: str(row.label, str(row.id, str(row.path))).replace(/^minecraft:/, ''),
        path: str(row.path, '—'),
        gb: gb ?? 0,
      };
    })
    .filter((r) => r.gb > 0)
    .sort((a, b) => b.gb - a.gb);
}

export function mapStorageTreeInputs(
  live: unknown,
  facts: unknown,
  ops: unknown,
): { ok: true; input: BuildStorageTreemapTreeInput } | { ok: false } {
  const optional = asRecord(asRecord(facts).optional);
  const storage = asRecord(optional.storage);
  const liveLatest = asRecord(asRecord(live).latest);
  const backupsLive = asRecord(asRecord(ops).backups_live);
  const inventory = asRecord(backupsLive.inventory_summary);

  const dimsLive = asArray<Record<string, unknown>>(liveLatest.by_dimension);
  const dimsFacts = asArray<Record<string, unknown>>(storage.by_dimension);
  const dims = shareRowsOf(dimsLive.length ? dimsLive : dimsFacts);
  const logsRows = shareRowsOf(asArray<Record<string, unknown>>(storage.by_logs));
  const otherRows = shareRowsOf(asArray<Record<string, unknown>>(storage.by_other));
  const modsLive = asArray<Record<string, unknown>>(liveLatest.by_mods);
  const modsFacts = asArray<Record<string, unknown>>(storage.by_mods);
  const modsRows = shareRowsOf(modsLive.length ? modsLive : modsFacts);

  const worldGb = finiteNum(storage.world_gb) ?? finiteNum(liveLatest.world_gb);
  const modsGb = finiteNum(storage.mods_gb);
  const logsGb =
    finiteNum(storage.logs_gb) ?? (finiteNum(storage.logs_mb) != null ? finiteNum(storage.logs_mb)! / 1024 : undefined);
  const totalGb = finiteNum(storage.total_gb) ?? finiteNum(storage.server_dir_gb);
  const backupsGb = finiteNum(inventory.total_gb);

  const accounted = [worldGb, modsGb, logsGb].reduce<number>((s, n) => s + (n ?? 0), 0);
  const otherGb =
    totalGb != null ? Math.max(0, totalGb - accounted) : undefined;
  const otherForTree = otherGb != null && otherGb >= 0.05 ? otherGb : undefined;

  const backupRows = asArray<Record<string, unknown>>(backupsLive.inventory)
    .map((f) => {
      const file = str(f.file, str(f.filename)).trim();
      const gb = finiteNum(f.size_gb) ?? (finiteNum(f.size_mb) != null ? finiteNum(f.size_mb)! / 1024 : undefined);
      if (!file || gb == null || !(gb > 0)) return null;
      return { key: `bak:${str(f.path, file)}`, label: file, path: str(f.path, file), gb };
    })
    .filter((r): r is { key: string; label: string; path: string; gb: number } => r != null);

  const hasAny =
    worldGb != null ||
    modsGb != null ||
    logsGb != null ||
    totalGb != null ||
    dims.length > 0 ||
    modsRows.length > 0 ||
    logsRows.length > 0 ||
    (backupsGb != null && backupsGb > 0);

  if (!hasAny) return { ok: false };

  return {
    ok: true,
    input: {
      totalGb: totalGb ?? NaN,
      worldGb: worldGb ?? NaN,
      modsGb: modsGb ?? NaN,
      logsGb: logsGb ?? NaN,
      otherGb: otherForTree ?? NaN,
      dims,
      mods: modsRows,
      logs: logsRows,
      otherRows,
      backups: backupRows,
      backupsGb: backupsGb ?? NaN,
      includeBackups: backupsGb != null && backupsGb > 0,
    },
  };
}
