import type { WireIssuesPeek, WireLive, WireOpsCache, WireRulebookLimits, WireSamples } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { CHANNEL, budgetAria, type Channel } from '../../kit/charts/theme';
import type { Tone } from '../../kit/Tag';
import { NOT_REPORTED } from '../../kit/vitalFormat';
import { bannerFor, type BannerLive } from '../../storage/banner';
import { formatJobEta } from './eta';
import { readPoint, type TimeAxis } from './timeAxis';

export type LiveWindowId = '5m' | '15m' | '1h' | '6h' | '24h' | '7d' | '30d';

export type LiveWindowSpec = {
  id: LiveWindowId;
  label: string;
  minutes: number;
  canLive: boolean;
  maxPoints: number;
};

export const LIVE_WINDOWS: readonly LiveWindowSpec[] = [
  { id: '5m', label: '5m', minutes: 5, canLive: true, maxPoints: 420 },
  { id: '15m', label: '15m', minutes: 15, canLive: true, maxPoints: 420 },
  { id: '1h', label: '1h', minutes: 60, canLive: true, maxPoints: 420 },
  { id: '6h', label: '6h', minutes: 360, canLive: false, maxPoints: 200 },
  { id: '24h', label: '24h', minutes: 1440, canLive: false, maxPoints: 180 },
  { id: '7d', label: '7d', minutes: 10080, canLive: false, maxPoints: 160 },
  { id: '30d', label: '30d', minutes: 43200, canLive: false, maxPoints: 160 },
];

export const LIVE_SLIDE_LEAD_MS = 12_000;

export type CustomRange = { startMs: number; endMs: number } | null;

export type LiveHeadline = {
  title: string;
  subtitle: string;
  tone: 'good' | 'needs' | 'serious';
  flagLabel: string;
  climbingSince?: string;
};

export type LiveSeriesDef = {
  key: string;
  label: string;
  color: string;
  dotted?: boolean;
};

export type CardAxis = { lo: number; hi: number };

export type LiveChartCard = {
  id: string;
  label: string;
  channel: Channel;
  nowText: string;
  statsText: string;
  rangeText: string;
  unit: string;
  warn: boolean;
  /** Past the rulebook's danger line (the tile goes red, not amber). Only the temperature tile sets it. */
  danger?: boolean;
  flag?: string;
  budget?: { value: number; label: string };
  floor?: number;
  series: LiveSeriesDef[];
  rows: Array<Record<string, string | number>>;
  keyNote?: string;
  unavailableReason?: string;
  ariaLabel: string;
  axis: CardAxis;
  xLabels: [string, string, string];
  /** True when rows carry a peak per bucket (`<key>_max`) for the faint band. */
  hasPeaks?: boolean;
};

type CardBase = Omit<LiveChartCard, 'axis' | 'xLabels'>;

function finishCard(card: CardBase, kind: 'tps' | 'percent' | 'zero' | 'free'): LiveChartCard {
  const values = card.series.flatMap((s) => seriesOf(card.rows, s.key));
  const key0 = card.series[0]?.key;
  const hasPeaks = key0 !== undefined && card.rows.some((r) => typeof r[`${key0}_max`] === 'number');
  return { ...card, axis: cardAxis(kind, values, card.budget?.value), xLabels: labelsOf(card.rows), ...(hasPeaks ? { hasPeaks } : {}) };
}

export type WorldJobCard = {
  id: 'chunky' | 'dh';
  name: string;
  where: string;
  active: boolean;
  paused: boolean;
  pct: number;
  etaText: string;
  cellsTotal: number;
  cellsDone: number;
};

export type LiveTakeaway = {
  id: string;
  title: string;
  detail: string;
  tone: Tone;
  href: string;
};

export type LiveStorageBanner = { text: string; href: string } | null;

export type LiveInput = {
  live?: WireLive;
  samples?: WireSamples;
  ops?: WireOpsCache;
  limits?: WireRulebookLimits;
  peek?: WireIssuesPeek;
  windowId: LiveWindowId;
  customRange: CustomRange;
  /** Test seam only. The page leaves it out so the view never depends on the clock; the charts follow it themselves. */
  clockMs?: number;
};

export type LiveView = {
  serverName: string;
  windowLabel: string;
  canLive: boolean;
  headline: LiveHeadline;
  openIssueCount: number;
  issuesHref: string;
  mainRows: Array<Record<string, string | number>>;
  mainXLabels: [string, string, string];
  tickMax: number;
  playersMax: number;
  readings: Reading[];
  msptNowText: string;
  msptStatsText: string;
  msptBudget: { value: number; label: string };
  msptWarn: boolean;
  msptAria: string;
  playersNowText: string;
  playersStatsText: string;
  playersAria: string;
  serverCards: LiveChartCard[];
  hostCards: LiveChartCard[];
  worldJobs: WorldJobCard[];
  takeaways: LiveTakeaway[];
  storageBanner: LiveStorageBanner;
  dataMinMs: number | null;
  dataMaxMs: number | null;
  /** Set when the data starts after the window start. */
  windowNote: string | null;
  /** What the charts need to draw their time axis. The clock is applied by the charts, not here. */
  timeAxis: TimeAxis;
};

const DEFAULT_LIMITS: Readonly<Record<string, number>> = {
  'limit.band.tps.warn': 18,
  'limit.band.tps.danger': 16,
  'limit.band.mspt.warn': 40,
  'limit.band.mspt.danger': 50,
  'limit.band.heap_pct.warn': 85,
  'limit.band.heap_pct.danger': 90,
  'limit.band.disk_pct.warn': 75,
  'limit.band.disk_pct.danger': 85,
  'limit.band.thermal_c.warn': 85,
  'limit.band.thermal_c.danger': 95,
};

function resolveLimits(raw?: WireRulebookLimits): Record<string, number> {
  const out: Record<string, number> = { ...DEFAULT_LIMITS };
  if (!raw || !Array.isArray(raw.limits)) return out;
  for (const item of raw.limits) {
    if (typeof item?.name === 'string' && typeof item.value === 'number' && Number.isFinite(item.value)) {
      out[item.name] = item.value;
    }
  }
  return out;
}

function finite(v: unknown): number | null {
  return typeof v === 'number' && Number.isFinite(v) ? v : null;
}

function formatZoned(ms: number, timeZone: string | undefined, opts: Intl.DateTimeFormatOptions): string {
  try {
    return new Intl.DateTimeFormat('en-GB', { ...opts, timeZone }).format(ms).replace(',', '');
  } catch {
    return new Intl.DateTimeFormat('en-GB', opts).format(ms).replace(',', '');
  }
}

function formatClock(ms: number, timeZone?: string): string {
  return formatZoned(ms, timeZone, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
}

/** Label for an x-axis tick, shaped by how long the window is. */
export function formatAxisLabel(ms: number, spanMs: number, timeZone?: string): string {
  return formatTickLabel(ms, spanMs, timeZone);
}

function formatTickLabel(ms: number, spanMs: number, timeZone?: string): string {
  if (spanMs <= 360 * 60_000) return formatClock(ms, timeZone);
  if (spanMs <= 1440 * 60_000) {
    return formatZoned(ms, timeZone, { weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
  }
  return formatZoned(ms, timeZone, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
}

/** Formats epoch ms as YYYY-MM-DDTHH:mm in the dashboard timezone for datetime-local inputs. */
export function toZonedInputValue(ms: number, timeZone?: string): string {
  if (!Number.isFinite(ms)) return '';
  try {
    const parts = new Intl.DateTimeFormat('en-CA', {
      timeZone,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    }).formatToParts(ms);
    const get = (t: string) => parts.find((p) => p.type === t)?.value ?? '';
    return `${get('year')}-${get('month')}-${get('day')}T${get('hour')}:${get('minute')}`;
  } catch {
    const d = new Date(ms);
    const pad = (n: number) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
  }
}

/** Parses YYYY-MM-DDTHH:mm from a datetime-local input in the dashboard timezone into epoch ms. */
export function fromZonedInputValue(value: string, timeZone?: string): number | null {
  const m = value.trim().match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/);
  if (!m) return null;
  const guess = Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]));
  if (!timeZone) {
    const local = new Date(value).getTime();
    return Number.isNaN(local) ? null : local;
  }
  try {
    const wallAt = (utcMs: number) => {
      const parts = new Intl.DateTimeFormat('en-CA', {
        timeZone,
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        hourCycle: 'h23',
      }).formatToParts(utcMs);
      const get = (t: string) => Number(parts.find((p) => p.type === t)?.value ?? 0);
      return Date.UTC(get('year'), get('month') - 1, get('day'), get('hour'), get('minute'));
    };
    const pass1 = guess - (wallAt(guess) - guess);
    return pass1 - (wallAt(pass1) - guess);
  } catch {
    const local = new Date(value).getTime();
    return Number.isNaN(local) ? null : local;
  }
}

function maxPointsForSpan(spanMs: number): number {
  if (!(spanMs > 0) || spanMs <= 60 * 60_000) return 420;
  if (spanMs <= 360 * 60_000) return 200;
  if (spanMs <= 1440 * 60_000) return 180;
  return 160;
}

export type MergedSample = {
  ms: number;
  tps?: number;
  mspt?: number;
  players?: number;
  heap_gb?: number;
  host_cpu?: number;
  mem_used_gb?: number;
  disk_use_pct?: number;
  disk_read_mb_s?: number;
  disk_write_mb_s?: number;
  net_rx_mbps?: number;
  net_tx_mbps?: number;
  thermal_package?: number;
  thermal_ambient?: number;
  /** Peak per bucket, when the server sends buckets with `max`. */
  max?: Partial<Record<keyof Omit<MergedSample, 'ms' | 'max'>, number>>;
};

type SampleField = Exclude<keyof MergedSample, 'ms' | 'max'>;

function mergeSamples(samples?: WireSamples): MergedSample[] {
  if (!samples || typeof samples !== 'object') return [];
  const byMs = new Map<number, MergedSample>();

  const ingest = (list: unknown, field: SampleField, scale = 1, decimals = 2) => {
    if (!Array.isArray(list)) return;
    for (const pt of list) {
      const read = readPoint(pt);
      if (!read) continue;
      const { ms, value: rawV } = read;
      let row = byMs.get(ms);
      if (!row) {
        row = { ms };
        byMs.set(ms, row);
      }
      const val = scale === 1 ? rawV : Number((rawV * scale).toFixed(decimals));
      row[field] = val;
      if (read.max !== undefined) {
        row.max = row.max ?? {};
        row.max[field] = scale === 1 ? read.max : Number((read.max * scale).toFixed(decimals));
      }
    }
  };

  ingest(samples.tps, 'tps');
  ingest(samples.mspt, 'mspt');
  ingest(samples.players, 'players');
  ingest(samples.heap_mb, 'heap_gb', 1 / 1024, 2);
  ingest(samples.host_cpu, 'host_cpu');
  ingest(samples.mem_used_gb, 'mem_used_gb');
  ingest(samples.disk_use_pct, 'disk_use_pct');
  ingest(samples.disk_read_mb_s, 'disk_read_mb_s');
  ingest(samples.disk_write_mb_s, 'disk_write_mb_s');
  ingest(samples.net_rx_mbps, 'net_rx_mbps');
  ingest(samples.net_tx_mbps, 'net_tx_mbps');
  ingest(samples.thermal_package, 'thermal_package');
  ingest(samples.thermal_ambient, 'thermal_ambient');

  return [...byMs.values()].sort((a, b) => a.ms - b.ms);
}

function downsampleRows<T>(rows: T[], maxPoints: number): T[] {
  if (rows.length <= maxPoints || maxPoints < 2) return rows;
  const out: T[] = [rows[0]!];
  const interiorCount = maxPoints - 2;
  const step = (rows.length - 2) / interiorCount;
  for (let i = 1; i <= interiorCount; i++) {
    const idx = Math.min(rows.length - 2, Math.max(1, Math.round(i * step)));
    out.push(rows[idx]!);
  }
  out.push(rows[rows.length - 1]!);
  return out;
}

function deriveClimbingSince(
  samples: WireSamples | undefined,
  currentMspt: number | null,
  msptWarn: number,
  timeZone?: string,
): string | undefined {
  if (currentMspt === null || currentMspt <= msptWarn) return undefined;
  const raw = samples?.mspt;
  if (!Array.isArray(raw) || raw.length < 2) return undefined;
  const pts: Array<{ ms: number; v: number }> = [];
  for (const p of raw) {
    if (!p || typeof p.t !== 'string' || typeof p.v !== 'number' || !Number.isFinite(p.v)) continue;
    const ms = Date.parse(p.t);
    if (!Number.isNaN(ms)) pts.push({ ms, v: p.v });
  }
  if (pts.length < 2) return undefined;
  pts.sort((a, b) => a.ms - b.ms);

  if (pts[pts.length - 1]!.v <= msptWarn) return undefined;
  let startIdx = pts.length - 1;
  while (startIdx > 0 && pts[startIdx - 1]!.v > msptWarn) {
    startIdx--;
  }
  // Never fabricate a climbing start time when samples never crossed msptWarn in the window.
  if (startIdx === 0) return undefined;
  return formatClock(pts[startIdx]!.ms, timeZone);
}

function unitSuffix(unit: string): string {
  if (!unit) return '';
  return unit === '%' ? '%' : ` ${unit}`;
}

function buildStats(
  values: number[],
  fmt: (n: number) => string,
  unit: string,
  windowLabel: string,
): { statsText: string; rangeText: string } {
  const valid = values.filter((v) => Number.isFinite(v));
  if (valid.length === 0) {
    return { statsText: 'No samples in this window', rangeText: '' };
  }
  const suffix = unitSuffix(unit);
  const peak = Math.max(...valid);
  const avg = valid.reduce((sum, v) => sum + v, 0) / valid.length;
  const statsText = `peak ${fmt(peak)}${suffix} \u00b7 avg ${fmt(avg)}${suffix}`;
  if (valid.length < 2) {
    return { statsText, rangeText: '' };
  }
  const diff = valid[valid.length - 1]! - valid[0]!;
  const absText = fmt(Math.abs(diff));
  if (Number(absText) === 0) {
    return { statsText, rangeText: `same as ${windowLabel} ago` };
  }
  return {
    statsText,
    rangeText: `${diff > 0 ? 'up' : 'down'} ${absText}${suffix} from ${windowLabel} ago`,
  };
}

export type Reading = { t: string; tick: string; pl: string };

/** First, middle and last label for the x axis under a chart (the boards draw three). */
export function pickThree(labels: string[]): [string, string, string] {
  if (labels.length === 0) return ['', '', ''];
  if (labels.length === 1) return [labels[0]!, '', ''];
  if (labels.length === 2) return [labels[0]!, '', labels[1]!];
  return [labels[0]!, labels[Math.floor((labels.length - 1) / 2)]!, labels[labels.length - 1]!];
}

/** Seven evenly spaced readings for the "Show as table" fold. The last one reads "now". */
export function readingsFor(rows: Array<Record<string, string | number>>): Reading[] {
  const n = rows.length;
  const idx = n <= 7 ? rows.map((_, i) => i) : Array.from({ length: 7 }, (_, k) => Math.round((k * (n - 1)) / 6));
  return idx.map((i, k) => {
    const r = rows[i]!;
    return {
      t: k === idx.length - 1 ? 'now' : String(r.t),
      tick: typeof r.mspt === 'number' ? `${Math.round(r.mspt)} ms` : NOT_REPORTED,
      pl: typeof r.players === 'number' ? String(Math.round(r.players)) : NOT_REPORTED,
    };
  });
}

function niceCeil(v: number): number {
  if (!(v > 0)) return 1;
  const mag = Math.pow(10, Math.floor(Math.log10(v)));
  for (const step of [1, 2, 2.5, 5, 10]) if (v <= step * mag + 1e-9) return step * mag;
  return 10 * mag;
}

/** Y range for a card chart, as the board draws it: TPS 15 to 21, percent 0 to 100, free space in steps of ten, the rest from zero. */
export function cardAxis(kind: 'tps' | 'percent' | 'zero' | 'free', values: number[], ref?: number): CardAxis {
  const v = values.filter((x) => Number.isFinite(x));
  if (kind === 'percent') return { lo: 0, hi: 100 };
  if (kind === 'tps') return { lo: Math.min(15, v.length ? Math.floor(Math.min(...v)) : 15), hi: 21 };
  if (v.length === 0) return { lo: 0, hi: ref && ref > 0 ? ref : 1 };
  const peak = Math.max(...v);
  if (kind === 'free') {
    return { lo: Math.floor((Math.min(...v) - 1) / 10) * 10, hi: Math.ceil((peak + 1) / 10) * 10 };
  }
  if (ref !== undefined && ref > 0 && peak <= ref) return { lo: 0, hi: ref };
  return { lo: 0, hi: niceCeil(Math.max(peak, ref ?? 0)) };
}

function seriesOf(rows: Array<Record<string, string | number>>, key: string): number[] {
  return rows.map((r) => r[key]).filter((x): x is number => typeof x === 'number' && Number.isFinite(x));
}

function labelsOf(rows: Array<Record<string, string | number>>): [string, string, string] {
  return pickThree(rows.map((r) => String(r.t)));
}

/** Start of the open lag incident: the issues peek entry's time (LagIssueBuilder.java:45, the incident pinned_at). */
function lagStartText(peek: WireIssuesPeek | undefined, timeZone?: string): string | undefined {
  const entry = peek?.lag_issues?.find((e) => e && e.resolved !== true && Number.isFinite(Date.parse(e.time)));
  return entry ? formatClock(Date.parse(entry.time), timeZone) : undefined;
}

function fmt0(n: number): string {
  return String(Math.round(n));
}

function fmt1(n: number): string {
  return (Math.round(n * 10) / 10).toFixed(1);
}

function humanDim(id?: string): string {
  if (!id || !id.trim()) return 'World';
  const clean = id.trim().replace(/^minecraft:/, '').replace(/^the_/, '');
  if (clean === 'overworld') return 'Overworld';
  if (clean === 'nether') return 'Nether';
  if (clean === 'end') return 'End';
  return clean.replace(/_/g, ' ');
}

function parseWorldJobs(live?: WireLive): WorldJobCard[] {
  const jobs: WorldJobCard[] = [];
  const entries: Array<{ id: 'chunky' | 'dh'; name: string; raw: WireLive['chunky_pregen'] | WireLive['dh_pregen'] }> = [
    { id: 'chunky', name: 'Chunky', raw: live?.chunky_pregen },
    { id: 'dh', name: 'Distant Horizons', raw: live?.dh_pregen },
  ];
  for (const item of entries) {
    const raw = item.raw;
    if (!raw || typeof raw !== 'object') continue;
    const active = raw.pregen_active === true;
    const paused = raw.pregen_paused === true;
    const pctVal = finite(raw.last?.pct);
    const hasProgress = pctVal !== null && pctVal > 0 && pctVal < 100;
    if (!active && !paused && !hasProgress) continue;
    const pct = pctVal !== null ? Math.min(100, Math.max(0, Number(pctVal.toFixed(1)))) : 0;
    const rawDim = raw.last && 'dimension' in raw.last ? raw.last.dimension : undefined;
    const where = item.id === 'dh' ? 'LODs' : humanDim(typeof rawDim === 'string' ? rawDim : undefined);
    const cellsTotal = 240;
    jobs.push({
      id: item.id,
      name: item.name,
      where,
      active,
      paused,
      pct,
      etaText: formatJobEta(raw.last?.eta, paused),
      cellsTotal,
      cellsDone: Math.round((pct / 100) * cellsTotal),
    });
  }
  return jobs;
}

function signalTone(severity?: string): Tone {
  const s = (severity ?? '').toLowerCase();
  if (s === 'critical' || s === 'danger' || s === 'error') return 'serious';
  if (s === 'warning' || s === 'warn') return 'needs';
  if (s === 'ok' || s === 'good') return 'good';
  return 'neutral';
}

function parseTakeaways(ops?: WireOpsCache): LiveTakeaway[] {
  const signals = ops?.right_now?.signals;
  if (!Array.isArray(signals)) return [];
  const href = hrefFor('issues');
  return signals.map((sig, i) => ({
    id: `sig-${i}-${sig.type || 'item'}`,
    title: sig.label?.trim() || 'Signal',
    detail: sig.detail?.trim() || '',
    tone: signalTone(sig.severity),
    href,
  }));
}

function thermalUnavailableMessage(thermal: WireLive['thermal']): string {
  if (thermal?.reason_detail && thermal.reason_detail.trim()) return thermal.reason_detail.trim();
  if (thermal?.reason === 'no_sensors') return 'No temperature sensors reported on this host.';
  return 'Temperature sensors are unavailable on this host.';
}

export function buildRowsForSeries(
  points: MergedSample[],
  maxPoints: number,
  spanMs: number,
  timeZone: string | undefined,
  pick: (pt: MergedSample) => Record<string, number | undefined>,
  /** Row key to sample field, for the keys whose bucket peak should travel as `<key>_max`. */
  peaks?: Record<string, SampleField>,
): Array<Record<string, string | number>> {
  const out: Array<Record<string, string | number>> = [];
  for (const pt of points) {
    const values = pick(pt);
    const entry: Record<string, string | number> = { t: formatTickLabel(pt.ms, spanMs, timeZone), ms: pt.ms };
    let hasFinite = false;
    for (const [k, v] of Object.entries(values)) {
      if (typeof v === 'number' && Number.isFinite(v)) {
        entry[k] = v;
        hasFinite = true;
        const peak = peaks?.[k] ? pt.max?.[peaks[k]!] : undefined;
        if (typeof peak === 'number' && Number.isFinite(peak)) entry[`${k}_max`] = peak;
      }
    }
    if (hasFinite) out.push(entry);
  }
  return downsampleRows(out, maxPoints);
}

/** 'h m' style length, e.g. 2 h 10 m, 45 m, 1 d 3 h. */
export function formatSpan(ms: number): string {
  const mins = Math.max(1, Math.round(ms / 60_000));
  if (mins < 60) return `${mins} m`;
  if (mins < 1440) {
    const h = Math.floor(mins / 60);
    const m = mins % 60;
    return m === 0 ? `${h} h` : `${h} h ${m} m`;
  }
  const d = Math.floor(mins / 1440);
  const h = Math.floor((mins % 1440) / 60);
  return h === 0 ? `${d} d` : `${d} d ${h} h`;
}

/**
 * When the history starts after the window start, say how far back it really goes.
 * Returns null when the window is fully covered.
 */
export function windowCoverageNote(
  dataMinMs: number | null,
  startMs: number,
  endMs: number,
  timeZone?: string,
): string | null {
  if (dataMinMs === null || !(dataMinMs > startMs)) return null;
  const shown = Math.max(0, endMs - dataMinMs);
  const since =
    endMs - dataMinMs > 20 * 3600_000
      ? formatZoned(dataMinMs, timeZone, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
      : formatClock(dataMinMs, timeZone);
  return `Showing ${formatSpan(shown)}, all the history so far (since ${since})`;
}

const NOT_ON_HOST = 'Not reported on this host';

export function buildLiveView(input: LiveInput, timeZone?: string): LiveView {
  const { live, samples, ops, windowId, customRange, clockMs } = input;
  const limits = resolveLimits(input.limits);
  const tpsWarn = limits['limit.band.tps.warn'] ?? 18;
  const tpsDanger = limits['limit.band.tps.danger'] ?? 16;
  const msptWarn = limits['limit.band.mspt.warn'] ?? 40;
  const msptDanger = limits['limit.band.mspt.danger'] ?? 50;
  const heapWarn = limits['limit.band.heap_pct.warn'] ?? 85;
  const diskWarn = limits['limit.band.disk_pct.warn'] ?? 75;
  const diskDanger = limits['limit.band.disk_pct.danger'] ?? 85;

  const winSpec = LIVE_WINDOWS.find((w) => w.id === windowId) ?? LIVE_WINDOWS[2]!;
  const allPoints = mergeSamples(samples);
  const dataMinMs = allPoints.length > 0 ? allPoints[0]!.ms : null;
  const dataMaxMs = allPoints.length > 0 ? allPoints[allPoints.length - 1]!.ms : null;

  let startMs: number;
  let endMs: number;
  let spanMs: number;
  let maxPoints: number;
  let windowLabel: string;

  if (customRange !== null) {
    startMs = Math.min(customRange.startMs, customRange.endMs);
    endMs = Math.max(customRange.startMs, customRange.endMs);
    spanMs = Math.max(60_000, endMs - startMs);
    maxPoints = maxPointsForSpan(spanMs);
    windowLabel = 'range start';
  } else {
    const dataEnd = dataMaxMs ?? clockMs ?? 0;
    endMs =
      winSpec.canLive && clockMs !== undefined ? Math.min(Math.max(clockMs, dataEnd), dataEnd + LIVE_SLIDE_LEAD_MS) : dataEnd;
    spanMs = winSpec.minutes * 60_000;
    startMs = endMs - spanMs;
    maxPoints = winSpec.maxPoints;
    windowLabel = winSpec.label;
  }

  const slicedRaw = allPoints.filter((pt) => pt.ms >= startMs && pt.ms <= endMs);

  const latest = live?.latest;
  const msptNow = finite(latest?.mspt);
  const tpsNow = finite(latest?.tps);
  const playersNow = finite(latest?.players_online);
  const maxPlayers = finite(latest?.max_players);

  const climbingSince =
    msptNow !== null && msptNow > msptWarn
      ? (lagStartText(input.peek, timeZone) ?? deriveClimbingSince(samples, msptNow, msptWarn, timeZone))
      : undefined;

  let headlineTitle = 'Tick time is not reported yet.';
  let headlineTone: LiveHeadline['tone'] = 'needs';
  let flagLabel = 'Waiting';
  if (msptNow !== null) {
    const msptRounded = Math.round(msptNow);
    if (msptNow > msptDanger) {
      headlineTitle = `Tick time is ${msptRounded} ms, over the ${msptDanger} ms budget.`;
      headlineTone = 'serious';
      flagLabel = 'Over budget';
    } else if (msptNow > msptWarn) {
      headlineTitle = `Tick time is ${msptRounded} ms, near the ${msptDanger} ms budget.`;
      headlineTone = 'needs';
      flagLabel = 'Elevated';
    } else if (tpsNow !== null && tpsNow < tpsWarn) {
      headlineTitle = `TPS is ${fmt1(tpsNow)}, under the 20 target.`;
      headlineTone = tpsNow < tpsDanger ? 'serious' : 'needs';
      flagLabel = tpsNow < tpsDanger ? 'Low TPS' : 'TPS dipping';
    } else {
      headlineTitle = `Tick time is ${msptRounded} ms, within the ${msptDanger} ms budget.`;
      headlineTone = 'good';
      flagLabel = 'Healthy';
    }
  } else if (tpsNow !== null) {
    if (tpsNow < tpsWarn) {
      headlineTitle = `TPS is ${fmt1(tpsNow)}, under the 20 target.`;
      headlineTone = tpsNow < tpsDanger ? 'serious' : 'needs';
      flagLabel = 'Low TPS';
    } else {
      headlineTitle = `TPS is ${fmt1(tpsNow)}.`;
      headlineTone = 'good';
      flagLabel = 'Healthy';
    }
  }

  const subParts: string[] = [];
  if (climbingSince) subParts.push(`It started climbing at ${climbingSince}.`);
  const tpsClause =
    tpsNow !== null
      ? tpsNow < tpsWarn
        ? `TPS is ${fmt1(tpsNow)}, under the 20 target`
        : `TPS is ${fmt1(tpsNow)}`
      : null;
  const playersClause =
    playersNow !== null
      ? maxPlayers !== null
        ? `with ${Math.round(playersNow)} of ${Math.round(maxPlayers)} players on`
        : `with ${Math.round(playersNow)} players on`
      : null;
  if (tpsClause && playersClause) subParts.push(`${tpsClause}, ${playersClause}.`);
  else if (tpsClause) subParts.push(`${tpsClause}.`);
  else if (playersClause) subParts.push(`Currently ${playersClause}.`);

  const headline: LiveHeadline = {
    title: headlineTitle,
    subtitle: subParts.length > 0 ? subParts.join(' ') : 'Waiting for live server readings.',
    tone: headlineTone,
    flagLabel,
    ...(climbingSince ? { climbingSince } : {}),
  };

  const mainRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({
    mspt: pt.mspt,
    players: pt.players,
  }), { mspt: 'mspt' });
  const msptValues = mainRows.map((r) => Number(r.mspt)).filter(Number.isFinite);
  const playerValues = mainRows.map((r) => Number(r.players)).filter(Number.isFinite);
  const msptStats = buildStats(msptValues, fmt0, 'ms', windowLabel);
  const playersStats = buildStats(playerValues, fmt0, '', windowLabel);
  const msptNowText = msptNow !== null ? `${fmt0(msptNow)} ms` : NOT_REPORTED;
  const playersNowText =
    playersNow !== null
      ? maxPlayers !== null
        ? `${fmt0(playersNow)} of ${fmt0(maxPlayers)}`
        : fmt0(playersNow)
      : NOT_REPORTED;
  const msptBudget = { value: msptDanger, label: `${msptDanger} ms budget` };

  const openIssueCount =
    finite(ops?.status?.needs_you_count) ??
    finite(ops?.status?.open_issue_count) ??
    (Array.isArray(ops?.issues_list) ? ops.issues_list.filter((i) => i.in_queue).length : 0);

  // Server 2x2 cards
  const tpsRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({ tps: pt.tps }));
  const tpsStat = buildStats(
    tpsRows.map((r) => Number(r.tps)),
    fmt1,
    '',
    windowLabel,
  );
  const tpsCard: CardBase = {
    id: 'tps',
    label: 'TPS',
    channel: 'tps',
    nowText: tpsNow !== null ? fmt1(tpsNow) : NOT_REPORTED,
    statsText: tpsStat.statsText,
    rangeText: tpsStat.rangeText,
    unit: 'TPS',
    warn: tpsNow !== null && tpsNow < tpsWarn,
    flag: tpsNow !== null && tpsNow < tpsWarn ? `Under ${tpsWarn}` : undefined,
    budget: { value: 20, label: '20 target' },
    series: [{ key: 'tps', label: 'TPS', color: 'var(--ink)' }],
    rows: tpsRows,
    ariaLabel: budgetAria(`TPS over the last ${windowLabel}, now ${tpsNow !== null ? fmt1(tpsNow) : NOT_REPORTED}`, {
      label: '20 target',
    }),
  };

  const heapUsedMb = finite(latest?.heap_mb?.used);
  const heapMaxMb = finite(latest?.heap_mb?.max);
  const heapUsedGb = heapUsedMb !== null ? heapUsedMb / 1024 : null;
  const heapMaxGb = heapMaxMb !== null ? heapMaxMb / 1024 : null;
  const heapPct =
    finite(latest?.heap_mb?.pressure_pct) ??
    (heapUsedMb !== null && heapMaxMb !== null && heapMaxMb > 0 ? Math.round((heapUsedMb / heapMaxMb) * 100) : null);
  const heapRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({ heap_gb: pt.heap_gb }), { heap_gb: 'heap_gb' });
  const heapStat = buildStats(
    heapRows.map((r) => Number(r.heap_gb)),
    fmt1,
    'GB',
    windowLabel,
  );
  const heapLimitVal = heapMaxGb !== null ? Math.round(heapMaxGb * 10) / 10 : undefined;
  const heapBudget = heapLimitVal ? { value: heapLimitVal, label: `${fmt0(heapLimitVal)} GB limit` } : undefined;
  const heapCard: CardBase = {
    id: 'heap',
    label: 'Heap',
    channel: 'heap',
    nowText: heapUsedGb !== null ? `${fmt1(heapUsedGb)} GB` : NOT_REPORTED,
    statsText: heapStat.statsText,
    rangeText: heapStat.rangeText,
    unit: 'GB',
    warn: heapPct !== null && heapPct >= heapWarn,
    flag: heapPct !== null ? `${fmt0(heapPct)}%` : undefined,
    budget: heapBudget,
    floor: 0,
    series: [{ key: 'heap_gb', label: 'Heap (GB)', color: CHANNEL.heap }],
    rows: heapRows,
    ariaLabel: budgetAria(`Heap over the last ${windowLabel}, now ${heapUsedGb !== null ? `${fmt1(heapUsedGb)} GB` : NOT_REPORTED}`, heapBudget),
  };

  const cpuNow = finite(latest?.host_cpu_pct);
  const cores = finite(latest?.cpu_limit_cores) ?? finite(latest?.cpu_count) ?? finite(live?.cpu_count);
  const cpuRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({ cpu: pt.host_cpu }), { cpu: 'host_cpu' });
  const cpuStat = buildStats(
    cpuRows.map((r) => Number(r.cpu)),
    fmt0,
    '%',
    windowLabel,
  );
  const cpuCard: CardBase = {
    id: 'cpu',
    label: 'CPU',
    channel: 'cpu',
    nowText: cpuNow !== null ? `${fmt0(cpuNow)}%` : NOT_REPORTED,
    statsText: cpuStat.statsText,
    rangeText: cpuStat.rangeText,
    unit: '%',
    warn: cpuNow !== null && cpuNow >= 90,
    floor: 0,
    series: [{ key: 'cpu', label: 'CPU (%)', color: CHANNEL.cpu }],
    rows: cpuRows,
    keyNote: cores !== null ? `${fmt0(cores)} cores` : undefined,
    ariaLabel: `CPU over the last ${windowLabel}, now ${cpuNow !== null ? `${fmt0(cpuNow)}%` : NOT_REPORTED}.`,
  };

  const memUsedNow = finite(latest?.mem_used_gb);
  const memTotalNow = finite(latest?.mem_total_gb);
  const javaRssNow = finite(latest?.java_rss_gb) ?? finite(live?.java_rss_gb);
  const memRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({ mem_used_gb: pt.mem_used_gb }));
  const memStat = buildStats(
    memRows.map((r) => Number(r.mem_used_gb)),
    fmt1,
    'GB',
    windowLabel,
  );
  const memBudget = memTotalNow !== null ? { value: memTotalNow, label: `${fmt0(memTotalNow)} GB total` } : undefined;
  const memKeyNote =
    memTotalNow !== null && javaRssNow !== null
      ? `${fmt0(memTotalNow)} GB total (dashed line). Java is ${fmt1(javaRssNow)} GB of it.`
      : memTotalNow !== null
        ? `${fmt0(memTotalNow)} GB total (dashed line).`
        : javaRssNow !== null
          ? `Java is ${fmt1(javaRssNow)} GB.`
          : undefined;
  const memoryCard: CardBase = {
    id: 'memory',
    label: 'Host memory',
    channel: 'heap',
    nowText: memUsedNow !== null ? `${fmt1(memUsedNow)} GB` : NOT_REPORTED,
    statsText: memStat.statsText,
    rangeText: memStat.rangeText,
    unit: 'GB',
    warn: false,
    budget: memBudget,
    floor: 0,
    series: [{ key: 'mem_used_gb', label: 'Host memory (GB)', color: 'var(--ink)' }],
    rows: memRows,
    keyNote: memKeyNote,
    ariaLabel: budgetAria(
      `Host memory over the last ${windowLabel}, now ${memUsedNow !== null ? `${fmt1(memUsedNow)} GB` : NOT_REPORTED}`,
      memBudget,
    ),
  };

  // Host 2x2 cards
  // Write latency: lane 1 sends `disk_write_latency_ms` on /api/live. Older servers only had it inside disk_io.

  const writeLatencyMs =
    finite(live?.disk_write_latency_ms) ?? finite(live?.disk_io?.write_await_ms);
  const latencyNote = writeLatencyMs !== null ? `writes take ${fmt1(writeLatencyMs)} ms` : undefined;
  const diskWriteNow = finite(live?.disk_io?.write_mb_s);
  const diskReadNow = finite(live?.disk_io?.read_mb_s);
  const diskIoRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({
    write: pt.disk_write_mb_s,
    read: pt.disk_read_mb_s,
  }), { write: 'disk_write_mb_s' });
  const diskIoStat = buildStats(
    diskIoRows.map((r) => Number(r.write)),
    fmt1,
    'MB/s',
    windowLabel,
  );
  const diskIoNowText =
    diskWriteNow !== null && diskReadNow !== null
      ? `write ${fmt1(diskWriteNow)} MB/s, read ${fmt1(diskReadNow)} MB/s`
      : diskWriteNow !== null
        ? `write ${fmt1(diskWriteNow)} MB/s`
        : NOT_REPORTED;
  const diskIoCard: CardBase = {
    id: 'disk_io',
    label: 'Disk',
    channel: 'disk',
    nowText: diskIoNowText,
    statsText: diskIoStat.statsText,
    rangeText: diskIoStat.rangeText,
    unit: 'MB/s',
    warn: false,
    floor: 0,
    series: [
      { key: 'write', label: 'Writes (MB/s)', color: CHANNEL.disk },
      { key: 'read', label: 'Reads (MB/s)', color: 'var(--faint)', dotted: true },
    ],
    rows: diskIoRows,
    keyNote: latencyNote,
    ariaLabel: `Disk activity over the last ${windowLabel}, ${diskIoNowText}.`,
  };

  const txNow = finite(live?.bandwidth?.tx_mbps);
  const rxNow = finite(live?.bandwidth?.rx_mbps);
  const netRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({
    tx: pt.net_tx_mbps,
    rx: pt.net_rx_mbps,
  }), { tx: 'net_tx_mbps' });
  const netStat = buildStats(
    netRows.map((r) => Number(r.tx)),
    fmt1,
    'Mbps',
    windowLabel,
  );
  const netNowText =
    txNow !== null && rxNow !== null
      ? `out ${fmt1(txNow)} Mbps, in ${fmt1(rxNow)} Mbps`
      : txNow !== null
        ? `out ${fmt1(txNow)} Mbps`
        : NOT_REPORTED;
  const networkCard: CardBase = {
    id: 'network',
    label: 'Network',
    channel: 'players',
    nowText: netNowText,
    statsText: netStat.statsText,
    rangeText: netStat.rangeText,
    unit: 'Mbps',
    warn: false,
    floor: 0,
    series: [
      { key: 'tx', label: 'Out (Mbps)', color: 'var(--ink)' },
      { key: 'rx', label: 'In (Mbps)', color: 'var(--faint)', dotted: true },
    ],
    rows: netRows,
    ariaLabel: `Network traffic over the last ${windowLabel}, ${netNowText}.`,
  };

  const thermal = live?.thermal;
  const pkgC = finite(thermal?.package_c);
  const ambC = finite(thermal?.ambient_c);
  const tempThreshold = finite(thermal?.warn_threshold_c) ?? limits['limit.band.thermal_c.warn'] ?? 85;
  const tempDanger = finite(thermal?.danger_threshold_c) ?? limits['limit.band.thermal_c.danger'] ?? 95;
  const tempRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({
    cpu_c: pt.thermal_package,
    ambient_c: pt.thermal_ambient,
  }));
  const thermalUnavailable = thermal?.available === false || (pkgC === null && ambC === null && tempRows.length === 0);
  const tempStat = buildStats(
    tempRows.map((r) => Number(r.cpu_c)),
    fmt0,
    '\u00b0C',
    windowLabel,
  );
  const tempNowText = thermalUnavailable
    ? thermal?.available === false
      ? 'Unavailable'
      : NOT_REPORTED
    : pkgC !== null && ambC !== null
      ? `${fmt0(pkgC)} / ${fmt0(ambC)} \u00b0C`
      : pkgC !== null
        ? `${fmt0(pkgC)} \u00b0C`
        : NOT_REPORTED;
  const tempBudget = { value: tempThreshold, label: `slows at ${fmt0(tempThreshold)}` };
  const hasAmbientSeries = tempRows.some((r) => typeof r.ambient_c === 'number');
  const tempSeries: LiveSeriesDef[] = [{ key: 'cpu_c', label: 'CPU (\u00b0C)', color: 'var(--ink)' }];
  if (hasAmbientSeries) {
    tempSeries.push({ key: 'ambient_c', label: 'Room (\u00b0C)', color: 'var(--faint)', dotted: true });
  }
  const temperatureCard: CardBase = {
    id: 'temperature',
    label: 'Temperature',
    channel: 'cpu',
    nowText: tempNowText,
    statsText: thermalUnavailable ? 'Sensors unavailable' : tempStat.statsText,
    rangeText: thermalUnavailable ? '' : tempStat.rangeText,
    unit: '\u00b0C',
    warn: !thermalUnavailable && pkgC !== null && pkgC >= tempThreshold,
    danger: !thermalUnavailable && pkgC !== null && pkgC >= tempDanger,
    budget: thermalUnavailable ? undefined : tempBudget,
    floor: 0,
    series: tempSeries,
    rows: thermalUnavailable ? [] : tempRows,
    unavailableReason: thermalUnavailable ? thermalUnavailableMessage(thermal) : undefined,
    ariaLabel: thermalUnavailable
      ? `Temperature sensors unavailable.`
      : budgetAria(`Temperature over the last ${windowLabel}, now ${tempNowText}`, tempBudget),
  };

  // Disk free: derived from disk_total_gb * (1 - disk_use_pct / 100), else fall back to Disk use %.
  const diskTotalGb = finite(latest?.disk_total_gb);
  const diskFreeGb = finite(latest?.disk_free_gb);
  const diskUsePct = finite(latest?.disk_use_pct);
  const hasDiskTotal = diskTotalGb !== null && diskTotalGb > 0;

  let diskFreeCard: CardBase;
  if (hasDiskTotal) {
    const nowFree =
      diskFreeGb !== null
        ? diskFreeGb
        : diskUsePct !== null
          ? diskTotalGb * (1 - diskUsePct / 100)
          : null;
    const freeRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({
      disk_free_gb:
        pt.disk_use_pct !== undefined
          ? Number(Math.max(0, diskTotalGb * (1 - pt.disk_use_pct / 100)).toFixed(1))
          : undefined,
    }));
    const freeStat = buildStats(
      freeRows.map((r) => Number(r.disk_free_gb)),
      fmt0,
      'GB',
      windowLabel,
    );
    const nowText = nowFree !== null ? `${fmt0(nowFree)} GB` : NOT_REPORTED;
    diskFreeCard = {
      id: 'disk_free',
      label: 'Disk free',
      channel: 'disk',
      nowText,
      statsText: freeStat.statsText,
      rangeText: freeStat.rangeText,
      unit: 'GB',
      warn: diskUsePct !== null && diskUsePct >= diskWarn,
      series: [{ key: 'disk_free_gb', label: 'Disk free (GB)', color: CHANNEL.disk }],
      rows: freeRows,
      keyNote: `${fmt0(diskTotalGb)} GB total`,
      ariaLabel: `Disk free over the last ${windowLabel}, now ${nowText}.`,
    };
  } else {
    const pctRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({
      disk_use_pct: pt.disk_use_pct,
    }));
    const pctStat = buildStats(
      pctRows.map((r) => Number(r.disk_use_pct)),
      fmt0,
      '%',
      windowLabel,
    );
    const nowText = diskUsePct !== null ? `${fmt0(diskUsePct)}%` : NOT_REPORTED;
    const diskBudget = { value: diskDanger, label: `${fmt0(diskDanger)}% limit` };
    diskFreeCard = {
      id: 'disk_free',
      label: 'Disk use %',
      channel: 'disk',
      nowText,
      statsText: pctStat.statsText,
      rangeText: pctStat.rangeText,
      unit: '%',
      warn: diskUsePct !== null && diskUsePct >= diskWarn,
      budget: diskBudget,
      floor: 0,
      series: [{ key: 'disk_use_pct', label: 'Disk use (%)', color: CHANNEL.disk }],
      rows: pctRows,
      keyNote: 'Total disk size not reported',
      ariaLabel: budgetAria(`Disk use over the last ${windowLabel}, now ${nowText}`, diskBudget),
    };
  }

  const reported = (f: SampleField) => allPoints.some((p) => p[f] !== undefined);
  const markMissing = (card: CardBase, fields: SampleField[]): CardBase =>
    card.unavailableReason || fields.some(reported) ? card : { ...card, unavailableReason: NOT_ON_HOST };
  diskFreeCard = markMissing(diskFreeCard, ['disk_use_pct']);

  // The Disk slot shows activity when the host reports it, and disk space (like v2) when it does not.
  const hasActivity = reported('disk_read_mb_s') || reported('disk_write_mb_s') || diskWriteNow !== null || diskReadNow !== null;
  const spacePctRows = buildRowsForSeries(slicedRaw, maxPoints, spanMs, timeZone, (pt) => ({ disk_use_pct: pt.disk_use_pct }));
  const spaceStat = buildStats(
    spacePctRows.map((r) => Number(r.disk_use_pct)),
    fmt0,
    '%',
    windowLabel,
  );
  const spaceFree =
    diskFreeGb ?? (hasDiskTotal && diskUsePct !== null ? diskTotalGb * (1 - diskUsePct / 100) : null);
  const spaceNow = diskUsePct !== null ? `${fmt0(diskUsePct)}% used` : NOT_REPORTED;
  const spaceBudget = { value: diskDanger, label: `${fmt0(diskDanger)}% limit` };
  const spaceFact =
    spaceFree !== null && hasDiskTotal
      ? `${fmt1(spaceFree)} GB free of ${fmt1(diskTotalGb)} GB`
      : spaceFree !== null
        ? `${fmt1(spaceFree)} GB free`
        : undefined;
  const diskSpaceCard: CardBase = markMissing(
    {
      id: 'disk_space',
      label: 'Disk space',
      channel: 'disk',
      nowText: spaceNow,
      statsText: spaceStat.statsText,
      rangeText: spaceStat.rangeText,
      unit: '%',
      warn: diskUsePct !== null && diskUsePct >= diskWarn,
      danger: diskUsePct !== null && diskUsePct >= diskDanger,
      flag: diskUsePct !== null && diskUsePct >= diskWarn ? (diskUsePct >= diskDanger ? 'Almost full' : `Over ${fmt0(diskWarn)}%`) : undefined,
      budget: spaceBudget,
      floor: 0,
      series: [{ key: 'disk_use_pct', label: 'Disk used (%)', color: CHANNEL.disk }],
      rows: spacePctRows,
      keyNote: [spaceFact, latencyNote].filter(Boolean).join(' \u00b7 ') || undefined,
      ariaLabel: budgetAria(`Disk space used over the last ${windowLabel}, now ${spaceNow}`, spaceBudget),
    },
    ['disk_use_pct'],
  );
  const diskSlot: CardBase = hasActivity ? markMissing(diskIoCard, ['disk_read_mb_s', 'disk_write_mb_s']) : diskSpaceCard;

  return {
    serverName: live?.hostname || 'Server',
    windowLabel: customRange ? 'custom range' : winSpec.label,
    canLive: customRange === null && winSpec.canLive,
    headline,
    openIssueCount,
    issuesHref: hrefFor('issues'),
    mainRows,
    mainXLabels: labelsOf(mainRows),
    tickMax: Math.max(60, Math.ceil(Math.max(...msptValues, msptDanger) / 10) * 10),
    playersMax: Math.max(maxPlayers ?? 0, ...playerValues, 1),
    readings: readingsFor(mainRows),
    msptNowText,
    msptStatsText: msptStats.statsText,
    msptBudget,
    msptWarn: msptNow !== null && msptNow > msptWarn,
    msptAria: budgetAria(
      `Tick time over the last ${customRange ? 'custom range' : winSpec.label}, now ${msptNowText}`,
      msptBudget,
    ),
    playersNowText,
    playersStatsText: playersStats.statsText,
    playersAria: `Players online over the last ${customRange ? 'custom range' : winSpec.label}, now ${playersNowText}.`,
    serverCards: [
      finishCard(tpsCard, 'tps'),
      finishCard(heapCard, 'zero'),
      finishCard(cpuCard, 'percent'),
      finishCard(markMissing(memoryCard, ['mem_used_gb']), 'zero'),
    ],
    hostCards: [
      finishCard(diskSlot, hasActivity ? 'zero' : 'percent'),
      finishCard(markMissing(networkCard, ['net_rx_mbps', 'net_tx_mbps']), 'zero'),
      finishCard(temperatureCard, 'percent'),
      // With no activity the Disk slot already shows space, so a second space card would repeat it.
      ...(hasActivity ? [finishCard(diskFreeCard, hasDiskTotal ? 'free' : 'percent')] : []),
    ],
    worldJobs: parseWorldJobs(live),
    takeaways: parseTakeaways(ops),
    storageBanner: bannerFor(live as BannerLive | undefined, timeZone),
    dataMinMs,
    dataMaxMs,
    windowNote: windowCoverageNote(dataMinMs, startMs, endMs, timeZone),
    timeAxis:
      customRange !== null
        ? { spanMs, live: false, fixed: [startMs, endMs], dataEndMs: dataMaxMs }
        : { spanMs, live: winSpec.canLive, fixed: null, dataEndMs: dataMaxMs },
  };
}
