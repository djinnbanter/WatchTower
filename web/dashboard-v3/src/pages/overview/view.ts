import type {
  WireIssuesAcks,
  WireLive,
  WireOpsCache,
  WireOverviewMeta,
  WirePerformanceDashboard,
  WireRulebookLimits,
  WireWeeklyDigest,
} from '../../api/wire.gen';
import { hrefFor, type PageId } from '../../app/pages';
import { formatUptime } from '../../app/topStatus';
import { fmtNum, type BarTone, type Segment } from '../../kit/charts/boardChartsView';
import { formatAgo } from '../../kit/format';
import type { Tone } from '../../kit/Tag';
import { formatVital, NOT_REPORTED, type VitalKind } from '../../kit/vitalFormat';
import type { RestoreJob } from '../backups/types';
import { buildBackupsCard, type BackupsCard } from './backupsCard';
import { buildStorageTree } from '../insights/storageTree';
import { issuesNow, type IssueCard } from '../issues/view';
import { etaSeconds, etaShort, formatJobEta } from '../live/eta';
import { usualStartSec } from '../startup/usual';
import { lastStopBeforeBoot } from '../startup/view';

export const Q6_DEFAULT: Readonly<Record<string, number>> = Object.freeze({
  'limit.band.tps.warn': 18,
  'limit.band.tps.danger': 16,
  'limit.band.mspt.warn': 40,
  'limit.band.mspt.danger': 50,
  'limit.band.heap_pct.warn': 85,
  'limit.band.heap_pct.danger': 90,
  'limit.band.disk_pct.warn': 75,
  'limit.band.disk_pct.danger': 85,
});

export function limitsFromRoute(body: WireRulebookLimits | unknown): Record<string, number> {
  const out: Record<string, number> = {};
  const rows = (body as { limits?: unknown } | null)?.limits;
  if (!Array.isArray(rows)) return out;
  for (const r of rows) {
    const row = r as { name?: unknown; value?: unknown };
    if (typeof row?.name === 'string' && typeof row.value === 'number' && Number.isFinite(row.value)) {
      out[row.name] = row.value;
    }
  }
  return out;
}

export type OverviewInput = {
  meta?: WireOverviewMeta;
  live?: WireLive;
  ops?: WireOpsCache;
  digest?: WireWeeklyDigest;
  acks?: WireIssuesAcks;
  limits?: Record<string, number>;
  hostname?: string;
  /** /api/performance/dashboard?window=7d, for the tick bars on the This week card. */
  perf?: WirePerformanceDashboard;
  /** The newest test restore job (GET /api/backups/test-restore/status). Empty or missing when none ran. */
  restore?: RestoreJob;
};

/** A stat tile as the board draws it: label, big value, small note. */
export type CardTile = { label: string; value: string; note: string; tone?: 'serious' };

/** A SegmentBar: its parts, its spoken label and the caption written above it. */
export type CardBar = { segments: Segment[]; aria: string; caption: string };

export type OverviewVital = {
  key: 'tps' | 'mspt' | 'players' | 'heap';
  label: string;
  kind?: VitalKind;
  value: number | null;
  text: string;
  note: string;
  tone: Tone;
};

export type OverviewDriver = {
  id: string;
  message: string;
  detail?: string;
  href?: string;
};

export type StorageCard = {
  diskUsePct: number | null;
  freeGb: number | null;
  worldGb: number | null;
  totalGb: number | null;
  /** "About 19 days left at today's rate", from disk_projection.days_until_full. */
  sub: string | null;
  runwayText: string | null;
  dimensions: { id: string; label: string; gb: number }[];
  /** Backups, world, rest of the server, other files, free. Null when the disk total or free space is not known. */
  bar: CardBar | null;
  watch: boolean;
  href: string;
};

export type PregenJob = {
  id: 'chunky' | 'dh';
  label: string;
  status: 'active' | 'paused';
  /** "Overworld", or "LODs" for Distant Horizons. */
  dim: string;
  pct: number | null;
  pctText: string;
  eta?: string;
  /** "About 7 days 8 hours left". */
  etaText: string;
  aria: string;
  barTone: 'ink' | 'faint';
};

export type PregenCard = {
  jobs: PregenJob[];
  sub: string;
  running: number;
  nextDone: { value: string; note: string } | null;
  allDone: { value: string; note: string } | null;
  watch: boolean;
  href: string;
};

export type { BackupCell, BackupsCard } from './backupsCard';

export type LastStartCard = {
  totalSec: number | null;
  status: string;
  slowest?: { label: string; sec: number };
  sub: string;
  took: { value: string; note: string };
  /** Null until there are three starts to compare with. */
  change: { value: string; note: string } | null;
  slowestTile: { value: string; note: string } | null;
  bar: CardBar | null;
  watch: boolean;
  href: string;
};

export type WeekChart = {
  label: string;
  days: { day: string; ms: number; flag?: string; mark?: string }[];
  /** Top of the chart: the busiest day plus a quarter, rounded to a round number. */
  yMax: number;
  /** The budget line only shows when some day is past half the budget; below that it just squashes the bars. */
  showBudget: boolean;
  budget: { value: number; unit: string };
  caption: string;
};

export type WeekView = {
  verdict: string;
  tone: 'ok' | 'needs' | 'serious';
  /** Grade word for the chip, taken from the same tone as the verdict so the two never disagree. */
  statusWord: 'Good' | 'Watch' | 'Critical';
  stats: CardTile[];
  chart: WeekChart | null;
  historyNote?: string;
  link: { href: string; text: string };
  avgTickMs: number | null;
  crashes: number | null;
  modCount: number | null;
};

export type ThisWeekCard = {
  crashes: number | null;
  avgTickMs: number | null;
  p95TickMs: number | null;
  lowTpsMinutes7d: number | null;
  modCount: number | null;
  verdict: string;
  tone: WeekView['tone'];
  statusWord: WeekView['statusWord'];
  stats: CardTile[];
  chart: WeekChart | null;
  historyNote?: string;
  watch: boolean;
  href: string;
  link: string;
};

export type OverviewView = {
  serverName: string;
  plate: {
    tone: Tone;
    word: string;
    headline: string;
    detail?: string;
    checkedAt?: string;
    uptime?: string;
    restart?: { line: string; reasons: string[]; advice: string[] };
    showFix: boolean;
    fixHref?: string;
  };
  vitals: OverviewVital[];
  needs: { cards: IssueCard[]; total: number };
  cards: {
    storage: StorageCard | null;
    pregen: PregenCard | null;
    backups: BackupsCard | null;
    lastStart: LastStartCard | null;
    thisWeek: ThisWeekCard | null;
  };
  drivers: OverviewDriver[];
};

export function watch(card: { watch?: boolean } | null | undefined): boolean {
  return Boolean(card?.watch);
}

type Band = 'ok' | 'warn' | 'danger' | null;

function bandFor(name: 'tps' | 'mspt' | 'heap_pct' | 'disk_pct', value: number | null, limits: Record<string, number>): Band {
  if (value === null || !Number.isFinite(value)) return null;
  const warn = limits[`limit.band.${name}.warn`];
  const danger = limits[`limit.band.${name}.danger`];
  if (typeof warn !== 'number' || typeof danger !== 'number') return null;
  if (name === 'tps') return value < danger ? 'danger' : value < warn ? 'warn' : 'ok';
  if (name === 'disk_pct') return value >= danger ? 'danger' : value >= warn ? 'warn' : 'ok';
  return value > danger ? 'danger' : value > warn ? 'warn' : 'ok';
}

function bandTone(band: Band, okTone: Tone = 'good'): Tone {
  if (band === 'danger') return 'serious';
  if (band === 'warn') return 'needs';
  if (band === 'ok') return okTone;
  return 'neutral';
}

function gradeTone(grade: string | undefined): Tone {
  const g = (grade ?? '').toLowerCase();
  if (g === 'healthy' || g === 'good' || g === 'ok') return 'good';
  if (g === 'critical' || g === 'danger' || g === 'error') return 'serious';
  if (g === 'degraded' || g === 'warning' || g === 'warn') return 'needs';
  return 'neutral';
}

function formatClock(iso: string | undefined, timeZone?: string, withWeekday = false): string | undefined {
  if (!iso) return undefined;
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return undefined;
  try {
    const opts: Intl.DateTimeFormatOptions = {
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
      ...(withWeekday ? { weekday: 'short' } : {}),
      ...(timeZone ? { timeZone } : {}),
    };
    return new Intl.DateTimeFormat('en-GB', opts).format(d).replace(',', '');
  } catch {
    const hh = String(d.getHours()).padStart(2, '0');
    const mm = String(d.getMinutes()).padStart(2, '0');
    return `${hh}:${mm}`;
  }
}

function humanDim(id: string, label?: string): string {
  if (label && label.trim()) return label.trim();
  const s = id.replace(/^minecraft:/, '').replace(/^the_/, '');
  if (s === 'overworld') return 'Overworld';
  if (s === 'nether') return 'Nether';
  if (s === 'end') return 'End';
  return s.replace(/_/g, ' ');
}

type PregenShape = WireLive['chunky_pregen'] | WireLive['dh_pregen'];

/** LiveMetricsService.java:498-502 copies chunky_pregen and dh_pregen into /api/live. */
function parsePregen(raw: PregenShape | undefined, id: 'chunky' | 'dh'): PregenJob | null {
  if (!raw || typeof raw !== 'object') return null;
  const active = raw.pregen_active === true;
  const paused = raw.pregen_paused === true;
  if (!active && !paused) return null;
  const last = raw.last;
  const pctRaw = last?.pct;
  const pct = typeof pctRaw === 'number' && Number.isFinite(pctRaw) ? pctRaw : null;
  const rawDim = last && 'dimension' in last ? last.dimension : undefined;
  const dim = id === 'dh' ? 'LODs' : humanDim(typeof rawDim === 'string' ? rawDim : '') || 'World';
  const label = id === 'chunky' ? 'Chunky' : 'Distant Horizons';
  const secs = etaSeconds(last?.eta);
  const etaText = formatJobEta(last?.eta, paused);
  const pctText = pct !== null ? `${fmtNum(pct)}%` : NOT_REPORTED;
  return {
    id,
    label,
    status: paused ? 'paused' : 'active',
    dim,
    pct,
    pctText,
    eta: secs !== null ? etaShort(secs) : typeof last?.eta === 'string' && last.eta.trim() ? last.eta.trim() : undefined,
    etaText,
    aria: pct !== null ? `${label} ${dim}, ${pctText} done, ${etaText}` : `${label} ${dim}, ${etaText}`,
    barTone: id === 'chunky' ? 'ink' : 'faint',
  };
}

const COUNT_WORD = ['No', 'One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven', 'Eight', 'Nine'];

function buildPregen(live: WireLive | undefined): PregenCard | null {
  const jobs = [parsePregen(live?.chunky_pregen, 'chunky'), parsePregen(live?.dh_pregen, 'dh')].filter(
    (j): j is PregenJob => j !== null,
  );
  if (jobs.length === 0) return null;
  const n = jobs.filter((j) => j.status === 'active').length;
  const timed = jobs
    .map((j) => ({ j, sec: etaSeconds(j.id === 'chunky' ? live?.chunky_pregen?.last?.eta : live?.dh_pregen?.last?.eta) }))
    .filter((x): x is { j: PregenJob; sec: number } => x.sec !== null && x.j.status === 'active')
    .sort((x, y) => x.sec - y.sec);
  const tile = (x: { j: PregenJob; sec: number }) => ({ value: etaShort(x.sec), note: x.j.label });
  return {
    jobs,
    sub: n > 0 ? `${COUNT_WORD[n] ?? String(n)} ${n === 1 ? 'job' : 'jobs'} running in the background` : 'Pregen is paused',
    running: n,
    nextDone: timed.length > 0 ? tile(timed[0]!) : null,
    allDone: timed.length > 1 ? tile(timed[timed.length - 1]!) : null,
    watch: jobs.some((j) => j.status === 'paused'),
    href: hrefFor('live'),
  };
}

const DRIVER_TAB_MAP: Record<string, PageId> = {
  crashes: 'crashes',
  issues: 'issues',
  insights: 'insights',
  live: 'live',
  spark: 'spark',
  mods: 'mods',
  logs: 'logs',
  session: 'players',
  players: 'players',
};

function driverHref(tab: string | undefined): string | undefined {
  if (!tab) return undefined;
  const page = DRIVER_TAB_MAP[tab];
  return page ? hrefFor(page) : undefined;
}

/** The Last start bar has its own five colours, in the order the board draws them (R6). */
const START_TONES: BarTone[] = ['ink', 'ch-disk', 'ch-sand', 'ch-cpu', 'faint'];

const round1 = (n: number) => Math.round(n * 10) / 10;

/** "datapack / loot load" is read as "datapack and loot load". */
const spoken = (label: string) => label.replace(/\s*\/\s*/g, ' and ');

function lowerFirst(s: string): string {
  return s ? s[0]!.toLowerCase() + s.slice(1) : s;
}

function barAria(lead: string, segments: Segment[], unit: string): string {
  return `${lead}: ${segments.map((x) => `${lowerFirst(spoken(x.label))} ${fmtNum(x.value)}${unit}`).join(', ')}`;
}

/**
 * startup_profile is written by StartupProfileScanner.java:232-255 (total) and :355-384 (phases, slowest), with the
 * rolling history at :473-513. Phase ids and labels are StartupPhaseMarkers.java:15-33.
 */
function buildLastStart(ops: WireOpsCache | undefined, timeZone?: string): LastStartCard | null {
  const p = ops?.startup_profile;
  if (!p || typeof p !== 'object') return null;
  const totalSec = typeof p.total_sec === 'number' && Number.isFinite(p.total_sec) ? p.total_sec : null;
  const phases = Array.isArray(p.phases)
    ? p.phases
        .filter((ph) => typeof ph?.sec === 'number' && Number.isFinite(ph.sec) && ph.sec > 0)
        .map((ph) => ({
          id: typeof ph.id === 'string' ? ph.id : '',
          label: typeof ph.label === 'string' && ph.label ? ph.label : String(ph.id ?? 'Step'),
          sec: Number(ph.sec),
        }))
    : [];
  if (totalSec === null && phases.length === 0) return null;
  const topSlow = Array.isArray(p.slowest) ? p.slowest[0] : undefined;
  let slowest: { label: string; sec: number } | undefined;
  if (topSlow && typeof topSlow.sec === 'number' && Number.isFinite(topSlow.sec)) {
    const match = phases.find((ph) => ph.id === topSlow.phase || ph.label === topSlow.phase);
    slowest = {
      label: match?.label ?? (typeof topSlow.phase === 'string' && topSlow.phase ? topSlow.phase : 'Slowest step'),
      sec: topSlow.sec,
    };
  } else if (phases.length > 0) {
    const maxPh = phases.reduce((a, b) => (b.sec > a.sec ? b : a));
    slowest = { label: maxPh.label, sec: maxPh.sec };
  }
  const status = typeof p.status === 'string' && p.status ? p.status : 'unknown';

  const segments: Segment[] = phases.slice(0, 5).map((ph, i) => ({
    id: ph.id || `phase-${i}`,
    label: ph.label,
    value: round1(ph.sec),
    tone: START_TONES[i % START_TONES.length],
  }));
  const shown = totalSec ?? segments.reduce((a, x) => a + x.value, 0);
  const bar: CardBar | null =
    segments.length > 0
      ? {
          segments,
          aria: barAria(`Start took ${Math.round(shown)} seconds`, segments, ''),
          caption: `Where the ${Math.round(shown)} s went`,
        }
      : null;

  const doneAt = typeof p.done_at === 'string' ? p.done_at : undefined;
  const when = formatClock(doneAt, timeZone, true);
  const stop = lastStopBeforeBoot(ops);
  const after = stop.kind === 'unclean' ? ' after the crash' : stop.kind === 'clean' ? ' after a clean stop' : '';

  const history = Array.isArray(p.boot_history)
    ? p.boot_history.map((b) => b?.total_sec).filter((v): v is number => typeof v === 'number')
    : [];
  const usual = usualStartSec(history);
  let change: LastStartCard['change'] = null;
  if (usual !== null && totalSec !== null) {
    const d = round1(totalSec - usual);
    change = Math.abs(d) < 0.2
      ? { value: 'Same', note: `as the usual ${Math.round(usual)} s` }
      : { value: `${d > 0 ? '+' : '-'}${Math.abs(d).toFixed(1)} s`, note: `${d > 0 ? 'over' : 'under'} the usual ${Math.round(usual)} s` };
  }

  return {
    totalSec,
    status,
    slowest,
    sub: `${when ?? 'Time not reported'}${when ? after : ''}`,
    took: { value: totalSec !== null ? `${Math.round(totalSec)} s` : NOT_REPORTED, note: when ?? '' },
    change,
    slowestTile: slowest ? { value: `${slowest.sec.toFixed(1)} s`, note: slowest.label } : null,
    bar,
    watch: status !== 'ok' && status !== 'healthy',
    href: hrefFor('startup'),
  };
}

const finiteNum = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);

function weekdayOf(ms: number, zone: string | undefined, style: 'short' | 'long' = 'short'): string {
  try {
    return new Intl.DateTimeFormat('en-GB', { weekday: style, ...(zone ? { timeZone: zone } : {}) }).format(ms);
  } catch {
    return new Intl.DateTimeFormat('en-GB', { weekday: style }).format(ms);
  }
}

/** Disk bar tones, in the order the board draws them. Free is an outline; overview.css draws it. */
const DISK_TONES: Record<string, { label: string; tone: BarTone }> = {
  'seg-backups': { label: 'Backups', tone: 'ink' },
  'seg-world': { label: 'World', tone: 'ch-disk' },
  'seg-rest': { label: 'Rest of the server', tone: 'wash-disk-other' },
  'seg-disk-other': { label: 'Other files', tone: 'faint' },
  'seg-free': { label: 'Free', tone: 'ink' },
};

/**
 * Disk split from the numbers Insights already reads (storageTree.ts): live latest.disk_total_gb, disk_free_gb
 * (HostMetricsCollector.java:100-101, :182), storage.server_dir_gb and world_gb (DimensionStorageScanner.java:172),
 * and ops-cache backups_live.inventory_summary.total_gb (BackupWriters.java:85-93). Other files is what is left of the used disk.
 */
function buildDiskBar(live: WireLive | undefined, ops: WireOpsCache | undefined): { bar: CardBar | null; totalGb: number | null } {
  const tree = buildStorageTree({ live, ops, includeBackups: true });
  const totalGb = tree.diskTotalGb ?? null;
  if (totalGb === null || tree.diskSegments.length === 0) return { bar: null, totalGb };
  const segments: Segment[] = tree.diskSegments.map((d) => ({
    id: d.id,
    label: DISK_TONES[d.id]?.label ?? d.label,
    value: d.gb,
    tone: DISK_TONES[d.id]?.tone ?? 'faint',
  }));
  const spokenParts = segments.map((x) => `${lowerFirst(x.label)} ${fmtNum(x.value)} GB`).join(', ');
  return {
    totalGb,
    bar: {
      segments,
      aria: `Disk of ${fmtNum(totalGb)} GB: ${spokenParts}`,
      caption: `Disk, ${fmtNum(totalGb)} GB \u00b7 Backups, world, other files and free space`,
    },
  };
}

/** disk_projection.days_until_full (DiskProjectionAnalyzer.java:116-124). */
function runwayOf(ops: WireOpsCache | undefined): { sub: string | null; text: string | null } {
  const days = finiteNum(ops?.disk_projection?.days_until_full);
  if (days === null || days < 0) return { sub: null, text: null };
  if (days < 1) return { sub: "Less than a day left at today's rate", text: 'Under a day' };
  const n = Math.round(days);
  return { sub: `About ${n} ${n === 1 ? 'day' : 'days'} left at today's rate`, text: `${n} ${n === 1 ? 'day' : 'days'}` };
}

const dayOfMonth = (key: string): { day: string; mon: string } => {
  const d = new Date(`${key}T12:00:00Z`);
  const f = (o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', ...o }).format(d);
  return { day: f({ day: 'numeric' }), mon: f({ month: 'short' }) };
};

/** One short number for a tick time: one decimal under 10 ms, whole ms from there. Rounding never reorders values. */
function fmtMs(n: number): string {
  const v = n < 10 ? Math.round(n * 10) / 10 : Math.round(n);
  return `${v.toLocaleString('en-US', { maximumFractionDigits: 1 })} ms`;
}

const NICE_STEPS = [1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10];
/** The top of a chart: the biggest day plus a quarter, rounded up to a round number. */
export function niceYMax(maxMs: number): number {
  const top = maxMs * 1.25;
  if (!(top > 0)) return 1;
  const mag = Math.pow(10, Math.floor(Math.log10(top)));
  const step = NICE_STEPS.find((s) => s * mag >= top - 1e-9) ?? 10;
  return Math.round(step * mag * 1e6) / 1e6;
}

/** performance dashboard daily_series (PerformanceInsightEngine.java:899-918, one row per UTC day, mspt_avg). Average, busiest day and bars all read these same days. */
export function buildWeek(
  input: OverviewInput,
  limits: Record<string, number>,
  now: Date,
  timeZone: string | undefined,
): WeekView {
  const { meta, digest } = input;
  const latestDigest = digest?.history?.[0];
  const budget = finiteNum(input.perf?.mspt_warn) ?? limits['limit.band.mspt.danger'] ?? 50;

  const crashes = typeof latestDigest?.crashes?.count === 'number'
    ? latestDigest.crashes.count
    : typeof meta?.scorecard?.crashes?.unreviewed === 'number'
      ? meta.scorecard.crashes.unreviewed
      : null;
  const unreviewed = finiteNum(meta?.scorecard?.crashes?.unreviewed) ?? 0;
  const modCount = finiteNum(meta?.running_mod_count);

  const series = (input.perf?.daily_series ?? [])
    .filter((d) => /^\d{4}-\d{2}-\d{2}$/.test(d.date) && finiteNum(d.mspt_avg) !== null)
    .sort((a, b) => a.date.localeCompare(b.date))
    .slice(-7);
  const crashAtMs = meta?.crash_tldr?.at ? Date.parse(meta.crash_tldr.at) : NaN;
  const crashDay = Number.isFinite(crashAtMs) ? new Date(crashAtMs).toISOString().slice(0, 10) : null;
  const dayName = (date: string, style: 'short' | 'long') => weekdayOf(Date.parse(`${date}T12:00:00Z`), 'UTC', style);

  const days = series.map((d) => ({
    day: dayName(d.date, 'short'),
    ms: Math.round(d.mspt_avg * 10) / 10,
    ...(crashDay === d.date ? { flag: `Crash on ${dayName(d.date, 'long')}`, mark: 'crash' } : {}),
  }));
  const maxMs = series.length > 0 ? Math.max(...series.map((d) => d.mspt_avg)) : 0;

  let chart: WeekChart | null = null;
  let historyNote: string | undefined;
  if (series.length >= 3) {
    const f = dayOfMonth(series[0]!.date);
    const l = dayOfMonth(series[series.length - 1]!.date);
    chart = {
      label: 'Average tick time per day in ms',
      days,
      yMax: niceYMax(maxMs),
      showBudget: maxMs > budget / 2,
      budget: { value: budget, unit: 'ms' },
      caption: `Average tick time per day, ms · ${dayName(series[0]!.date, 'short')} ${f.day} to ${dayName(series[series.length - 1]!.date, 'short')} ${l.day} ${l.mon}`,
    };
  } else if (input.perf) {
    const n = series.length;
    historyNote = `Charts start after 3 days of history. ${n === 0 ? 'No days recorded yet.' : `${n} ${n === 1 ? 'day' : 'days'} so far.`}`;
  }

  // One source: with days, both numbers come from them. A saved digest average only stands in when there are none.
  const seriesAvg = series.length > 0 ? series.reduce((a, d) => a + d.mspt_avg, 0) / series.length : null;
  const avgTickMs = seriesAvg ?? finiteNum(latestDigest?.performance?.mspt_avg);
  const busiest = series.length > 0 ? series.reduce((a, d) => (d.mspt_avg > a.mspt_avg ? d : a)) : null;
  const todayUtc = now.toISOString().slice(0, 10);

  const stats: CardTile[] = [];
  if (crashes !== null) {
    const when = crashes > 0 && Number.isFinite(crashAtMs) ? formatClock(meta?.crash_tldr?.at, timeZone, true) : undefined;
    stats.push({
      label: 'Crashes',
      value: String(crashes),
      note: crashes > 0
        ? when ?? 'this week'
        : unreviewed > 0
          ? `${unreviewed} older ${unreviewed === 1 ? 'report needs' : 'reports need'} a look`
          : 'none this week',
      ...(crashes > 0 || unreviewed > 0 ? { tone: 'serious' as const } : {}),
    });
  }
  if (avgTickMs !== null) stats.push({ label: 'Average tick', value: fmtMs(avgTickMs), note: `budget ${fmtNum(budget)} ms` });
  if (busiest) {
    stats.push({
      label: 'Busiest day',
      value: fmtMs(busiest.mspt_avg),
      note: busiest.date === todayUtc ? 'today' : dayName(busiest.date, 'short'),
    });
  }
  if (modCount !== null) {
    const m = latestDigest?.mods;
    // The first scan lists every jar as "added". Older digests did not flag that, but more added than running mods cannot be a real week.
    const firstWeek = m?.baseline === true || ((m?.added ?? 0) > 0 && (m?.added ?? 0) >= modCount && !m?.changed);
    const bits = [
      m?.added ? `${m.added} added` : '',
      m?.changed ? `${m.changed} updated` : '',
      m?.removed ? `${m.removed} removed` : '',
    ].filter(Boolean);
    stats.push({
      label: 'Mods',
      value: String(modCount),
      note: firstWeek ? 'First week, nothing to compare yet' : bits.length > 0 ? bits.join(', ') : 'no changes this week',
    });
  }

  const over = series.filter((d) => d.mspt_avg > budget);
  let tone: WeekView['tone'];
  let verdict: string;
  if (unreviewed > 0) {
    tone = 'serious';
    verdict = `${unreviewed} crash ${unreviewed === 1 ? 'report needs' : 'reports need'} a look`;
  } else if ((crashes ?? 0) > 0) {
    tone = 'needs';
    verdict = `${crashes} ${crashes === 1 ? 'crash' : 'crashes'} this week, already reviewed.`;
  } else if (over.length > 0) {
    tone = 'needs';
    verdict = `Tick time went over the ${fmtNum(budget)} ms budget on ${over.map((d) => dayName(d.date, 'short')).join(', ')}.`;
  } else if (series.length > 0) {
    tone = 'ok';
    verdict = maxMs <= budget / 2 ? 'A calm week. Tick time stayed well under budget.' : `A calm week. Tick time stayed under the ${fmtNum(budget)} ms budget.`;
  } else {
    tone = 'ok';
    verdict = crashes === 0 ? 'No crashes this week.' : 'Not enough days recorded yet.';
  }
  const statusWord = tone === 'serious' ? 'Critical' : tone === 'needs' ? 'Watch' : 'Good';

  return {
    verdict,
    tone,
    statusWord,
    stats,
    chart,
    ...(historyNote ? { historyNote } : {}),
    link: { href: hrefFor('insights', { view: 'digest' }), text: 'Open the weekly digest in Insights' },
    avgTickMs,
    crashes,
    modCount,
  };
}

export function overviewView(input: OverviewInput, now: Date, timeZone?: string): OverviewView {
  const { meta, live, ops, digest, acks } = input;
  const limits = input.limits ?? Q6_DEFAULT;

  const status = meta?.status;
  const tone = gradeTone(status?.grade);
  const healthy = tone === 'good';
  const word = status?.grade_word || (healthy ? 'Healthy' : 'Not reported');

  const allNeeds = ops && acks ? issuesNow(ops, acks).needs : [];
  const needsCards = allNeeds;

  const lagLabel = meta?.lag_tldr?.label?.trim();
  const reasonMsg = status?.reasons?.[0]?.message?.trim();
  const headline = healthy
    ? 'All clear. The server is running well.'
    : lagLabel || reasonMsg || 'The server needs a look.';

  const checkedAt = formatClock(meta?.ops_cache_updated_at ?? status?.computed_at, timeZone);
  const uptimeSec =
    meta?.uptime?.java_uptime_sec ??
    (live?.latest as { java_uptime_sec?: number } | undefined)?.java_uptime_sec;
  const uptime = formatUptime(uptimeSec);

  const latest = live?.latest;
  const tps = typeof latest?.tps === 'number' && Number.isFinite(latest.tps) ? latest.tps : null;
  const mspt = typeof latest?.mspt === 'number' && Number.isFinite(latest.mspt) ? latest.mspt : null;
  const players = typeof latest?.players_online === 'number' && Number.isFinite(latest.players_online) ? latest.players_online : null;

  let detail: string | undefined;
  if (!healthy && meta?.lag_tldr?.narrative?.trim()) {
    detail = meta.lag_tldr.narrative.trim();
  } else if (healthy) {
    const bits: string[] = [];
    if (uptime && players !== null) bits.push(`Up ${uptime} with ${players} ${players === 1 ? 'player' : 'players'} on.`);
    else if (uptime) bits.push(`Up ${uptime}.`);
    else if (players !== null) bits.push(`${players} ${players === 1 ? 'player' : 'players'} on.`);
    if (checkedAt) bits.push(`Last checked ${checkedAt}.`);
    if (bits.length > 0) detail = bits.join(' ');
  }

  const quietStart = formatClock(meta?.restart_hygiene?.quiet_window?.next_start_at, timeZone, true);
  const restartReasons = (meta?.safe_restart?.reasons ?? [])
    .map((r) => r.detail?.trim() || r.label?.trim())
    .filter((x): x is string => Boolean(x));
  const rawAdvice = meta?.rule_advice;
  const advice = Array.isArray(rawAdvice)
    ? rawAdvice
        .map((a) => (typeof a?.title === 'string' ? a.title.trim() : ''))
        .filter(Boolean)
    : [];
  const restartHeadline = meta?.safe_restart?.headline?.trim();
  // SafeRestartAdvisor.java:208 writes context.players_online; the players blocker is reason id players_online.
  const notOk = meta?.safe_restart?.verdict !== 'ok';
  const onNow = meta?.safe_restart?.context?.players_online;
  const playersBlock = (meta?.safe_restart?.reasons ?? []).some((r) => r.id === 'players_online') && typeof onNow === 'number' && onNow > 0;
  const why = !notOk
    ? ''
    : playersBlock
      ? `Not now, ${onNow} ${onNow === 1 ? 'player is' : 'players are'} on.`
      : restartHeadline
        ? `${restartHeadline}.`
        : '';
  const restartLine = [quietStart ? `Best time to restart: ${quietStart}.` : '', why].filter(Boolean).join(' ');
  const restart = restartLine || restartReasons.length > 0 || advice.length > 0
    ? { line: restartLine, reasons: restartReasons, advice }
    : undefined;

  const showFix = !healthy && needsCards.length > 0;
  const fixHref = showFix ? hrefFor('issues', { view: 'active', issue: needsCards[0]!.key }) : undefined;

  const heapUsed = typeof latest?.heap_mb?.used === 'number' && Number.isFinite(latest.heap_mb.used) ? latest.heap_mb.used : null;
  const heapMax = typeof latest?.heap_mb?.max === 'number' && Number.isFinite(latest.heap_mb.max) && latest.heap_mb.max > 0 ? latest.heap_mb.max : null;
  const heapPct = heapUsed !== null && heapMax !== null ? Math.round((heapUsed / heapMax) * 100) : null;

  const tpsBand = bandFor('tps', tps, limits);
  const msptBand = bandFor('mspt', mspt, limits);
  const heapBand = bandFor('heap_pct', heapPct, limits);

  const vitals: OverviewVital[] = [
    {
      key: 'tps',
      label: 'TPS',
      kind: 'tps',
      value: tps,
      text: formatVital('tps', tps),
      note: tpsBand === 'danger' ? 'very slow' : tpsBand === 'warn' ? 'slow' : tps !== null ? 'steady' : '',
      tone: bandTone(tpsBand, 'good'),
    },
    {
      key: 'mspt',
      label: 'Tick time',
      kind: 'mspt',
      value: mspt,
      text: formatVital('mspt', mspt),
      note: msptBand === 'danger' ? 'laggy' : msptBand === 'warn' ? 'warm' : mspt !== null ? 'fine' : '',
      tone: bandTone(msptBand, 'good'),
    },
    {
      key: 'players',
      label: 'Players',
      kind: 'players',
      value: players,
      text: formatVital('players', players),
      note: players !== null ? 'online' : '',
      tone: 'neutral',
    },
    {
      key: 'heap',
      label: 'Heap',
      kind: 'percent',
      value: heapPct,
      text: formatVital('percent', heapPct),
      note: heapMax !== null ? `of ${formatVital('heap', heapMax / 1024)}` : '',
      tone: bandTone(heapBand, 'neutral'),
    },
  ];

  const diskPct = typeof latest?.disk_use_pct === 'number' && Number.isFinite(latest.disk_use_pct) ? latest.disk_use_pct : null;
  const freeGb = typeof meta?.disk_nudge?.disk_free_gb === 'number' && Number.isFinite(meta.disk_nudge.disk_free_gb)
    ? meta.disk_nudge.disk_free_gb
    : typeof latest?.disk_free_gb === 'number' && Number.isFinite(latest.disk_free_gb)
      ? latest.disk_free_gb
      : null;
  const worldGb = typeof latest?.world_gb === 'number' && Number.isFinite(latest.world_gb) ? latest.world_gb : null;
  const dims = (latest?.by_dimension ?? [])
    .filter((d) => typeof d?.gb === 'number' && Number.isFinite(d.gb))
    .slice(0, 3)
    .map((d, idx) => ({ id: d.id || `dim-${idx}`, label: humanDim(d.id, d.label), gb: d.gb }));
  const diskBand = bandFor('disk_pct', diskPct, limits);
  const disk = buildDiskBar(live, ops);
  const runway = runwayOf(ops);
  const storage: StorageCard | null =
    diskPct !== null || freeGb !== null || worldGb !== null || dims.length > 0
      ? {
          diskUsePct: diskPct,
          freeGb,
          worldGb,
          totalGb: disk.totalGb,
          sub: runway.sub,
          runwayText: runway.text,
          bar: disk.bar,
          dimensions: dims,
          watch: meta?.disk_nudge?.active === true || (diskBand !== null && diskBand !== 'ok'),
          href: hrefFor('storage'),
        }
      : null;

  const pregen = buildPregen(live);

  const backups = buildBackupsCard({ ops: input.ops, meta: input.meta, restore: input.restore, nowMs: now.getTime(), zone: timeZone });

  const lastStart = buildLastStart(ops, timeZone);

  const latestDigest = digest?.history?.[0];
  const scoreboard = meta?.scorecard?.performance;
  const week = buildWeek(input, limits, now, timeZone);
  const modCount = week.modCount;
  const crashes = week.crashes;
  const avgTickMs = week.avgTickMs;
  const p95TickMs = typeof scoreboard?.mspt_p95_24h === 'number' && Number.isFinite(scoreboard.mspt_p95_24h)
    ? scoreboard.mspt_p95_24h
    : null;
  const lowTpsMinutes7d = typeof scoreboard?.low_tps_minutes_7d === 'number' && Number.isFinite(scoreboard.low_tps_minutes_7d)
    ? scoreboard.low_tps_minutes_7d
    : typeof latestDigest?.performance?.low_tps_minutes === 'number'
      ? latestDigest.performance.low_tps_minutes
      : null;
  const thisWeek: ThisWeekCard | null =
    latestDigest || scoreboard || modCount !== null || week.chart
      ? {
          crashes,
          avgTickMs,
          p95TickMs,
          lowTpsMinutes7d,
          modCount,
          verdict: week.verdict,
          tone: week.tone,
          statusWord: week.statusWord,
          stats: week.stats,
          chart: week.chart,
          ...(week.historyNote ? { historyNote: week.historyNote } : {}),
          watch: week.tone !== 'ok',
          href: week.link.href,
          link: week.link.text,
        }
      : null;

  const drivers: OverviewDriver[] = [];
  const seenDrivers = new Set<string>();
  const pushDriver = (d: OverviewDriver) => {
    const key = d.message.trim().toLowerCase();
    if (!key || seenDrivers.has(key) || drivers.length >= 3) return;
    seenDrivers.add(key);
    drivers.push(d);
  };

  for (const r of status?.reasons ?? []) {
    const msg = r.message?.trim();
    if (!msg) continue;
    const isCrash = r.code === 'unreviewed_crashes';
    pushDriver({
      id: `grade:${r.code}`,
      message: msg,
      detail: isCrash && meta?.crash_tldr?.label ? meta.crash_tldr.label : undefined,
      href: driverHref(r.tab),
    });
  }
  if (meta?.crash_tldr?.label && !drivers.some((d) => d.id === 'grade:unreviewed_crashes')) {
    pushDriver({
      id: 'tldr:crash',
      message: meta.crash_tldr.label,
      detail: meta.crash_tldr.at ? formatAgo(meta.crash_tldr.at, now) : undefined,
      href: hrefFor('crashes'),
    });
  }
  if (meta?.lag_tldr?.label) {
    pushDriver({ id: 'tldr:lag', message: meta.lag_tldr.label, href: hrefFor('issues') });
  }
  const sparkTldr = meta?.spark_tldr;
  if (typeof sparkTldr?.label === 'string' && sparkTldr.label.trim()) {
    pushDriver({ id: 'tldr:spark', message: sparkTldr.label.trim(), href: hrefFor('spark') });
  }
  if (meta?.log_stale_tldr?.active) {
    const gap = typeof meta.log_stale_tldr.gap_minutes === 'number' && Number.isFinite(meta.log_stale_tldr.gap_minutes)
      ? Math.round(meta.log_stale_tldr.gap_minutes)
      : null;
    pushDriver({
      id: 'tldr:log-stale',
      message: gap !== null ? `Log output stale (${gap} min)` : 'Log output stale',
      href: hrefFor('issues'),
    });
  }

  const serverName = live?.hostname?.trim() || input.hostname?.trim() || 'Server';

  return {
    serverName,
    plate: {
      tone,
      word,
      headline,
      detail,
      checkedAt,
      uptime,
      restart,
      showFix,
      fixHref,
    },
    vitals,
    needs: { cards: needsCards, total: allNeeds.length },
    cards: { storage, pregen, backups, lastStart, thisWeek },
    drivers,
  };
}
