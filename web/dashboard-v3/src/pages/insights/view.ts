import type {
  WireConfigAudit,
  WireLive,
  WireOpsCache,
  WirePerformanceDashboard,
  WirePerformanceRollups,
  WireRulebookLimits,
  WireWeeklyDigest,
} from '../../api/wire.gen';
import { hrefFor, type InsightsView, type PageId } from '../../app/pages';
import { crashEventsIn } from './boardView';

export const OMIT_HEAP_STORAGE_KEY = 'wt.insights.omitHeapFlags';

export type CompareWait = 'learning' | 'no-history';

export const COMPARE_WAIT_TEXT: Record<CompareWait, string> = {
  learning: "Still learning this server's quiet hours. The comparison shows once that is done.",
  'no-history': 'Normal-day entity comparison is not ready yet.',
};

export type Tone = 'good' | 'needs' | 'serious' | 'neutral';

export type KpiItem = {
  label: string;
  value: string;
  note: string;
  tone?: Tone;
};

export type DailyChartSpec = {
  id: 'mspt_p95' | 'tps_avg' | 'heap_avg' | 'cpu_avg';
  title: string;
  caption: string;
  unit: string;
  channel: 'tps' | 'heap' | 'cpu';
  budget?: { value: number; label: string };
  floor?: number;
  isOverBudget: (value: number) => boolean;
  rows: Array<{ day: string; date: string; value: number }>;
};

export type TakeawayItem = {
  id: string;
  title: string;
  summary: string;
  detail: string;
  tone: Tone;
  href?: string;
  linkLabel?: string;
};

export type BaselineRow = {
  label: string;
  baselineText: string;
  currentText: string;
  deltaText: string;
  worse: boolean;
  baselinePct: number;
  currentPct: number;
};

export type BaselineView = {
  hasBaseline: boolean;
  active: boolean;
  canSetBaseline: boolean;
  thinBaseline: boolean;
  tone: Tone;
  tagWord: string;
  label: string;
  detail: string;
  capturedAtLabel: string;
  sinceLabel: string;
  thresholdPct: number;
  rows: BaselineRow[];
  modCorrelation?: {
    likely: boolean;
    note: string;
    changeAtLabel: string;
    jars: string[];
  };
};

/** Plain words for the codes PerformanceInsightEngine.java:353 writes into outlier_minutes[].reason. */
export function outlierReasonText(code: string): string {
  if (code === 'high_mspt_idle') return 'Slow with nobody on the server.';
  if (code === 'high_mspt_vs_hour_median') return 'Far slower than this hour usually is.';
  return 'Slower than expected for the number of players.';
}

export type StickyLagView = {
  startedAt: string;
  whenLabel: string;
  endedAt: string;
  durationMin?: number;
  peakMspt?: number;
  durationText: string;
  peakMsptText: string;
  narrative: string;
};

export type OutlierMinuteView = {
  ts: string;
  whenLabel: string;
  playersText: string;
  msptText: string;
  memText: string;
  reason: string;
};

export type RelatedEventView = {
  ts: string;
  whenLabel: string;
  type: string;
  title: string;
  detail: string;
  href?: string;
  linkLabel?: string;
};

export type PlayerBinView = {
  band: string;
  bandLabel: string;
  minutes: number;
  timeText: string;
  sharePct: number;
  shareText: string;
  msptAvg?: number;
  msptText: string;
  tpsAvg?: number;
  tpsText: string;
  overBudget: boolean;
};

export type CorrelationView = {
  id: string;
  title: string;
  detail: string;
  tone: Tone;
};

export type RankedHourView = {
  rank: number;
  hourLabel: string;
  avgPlayers: number;
  playersText: string;
  avgMspt: number;
  msptText: string;
  barPct: number;
  overBudget: boolean;
};

export type TypicalHourView = {
  hour: number;
  label: string;
  avgPlayers: number;
  avgMspt: number;
  overBudget: boolean;
};

export type HeatmapCellView = {
  dow: number;
  hour: number;
  dayLabel: string;
  hourLabel: string;
  avgPlayers?: number;
  avgMspt?: number;
  avgTps?: number;
  sampleMinutes: number;
};

export type WorldDimView = {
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
  unattended: boolean;
  entitiesBaselineP50?: number;
  entitiesBaselineP95?: number;
  topTypes: Array<{ type: string; name: string; count: number; sharePct: number }>;
};

export type WorldClassifierView = {
  kind: string;
  dimension: string;
  headline: string;
  detail: string;
  sustainedScans: number;
  nextSteps: string[];
  href: string;
  linkLabel: string;
};

export type WorldCompareRow = {
  id: string;
  label: string;
  sub: string;
  value: number;
  valueText: string;
  barPct: number;
  /** Share of the scale taken by dropped items. Only on the Now row, from the live per-dimension item counts. */
  itemsPct?: number;
  isNow?: boolean;
};

export type DailyFreeSpacePoint = {
  date: string;
  label: string;
  freeGb: number;
  isLatest: boolean;
};

export type ConfigPropView = {
  key: string;
  title: string;
  valueText: string;
  recommended: string;
  verdict: string;
  bucket: 'consider' | 'fine' | 'other';
  detail: string;
};

export type DigestLineView = {
  area: string;
  label: string;
  text: string;
  number?: number;
};

export type DigestCardView = {
  id: string;
  generatedAt: string;
  periodLabel: string;
  trigger: string;
  gradeWord: string;
  gradeTone: Tone;
  /** The one-sentence headline. */
  summary: string;
  /** One short line per area, as the server wrote them. Empty for a digest made before lines existed. */
  lines: DigestLineView[];
  /** Counts: the tiles under the headline. */
  kpis: KpiItem[];
  /** Which build made this entry, in words. Absent when it is the current build. */
  madeNote?: string;
  /** Days with a recorded tick time in the week. Absent when the entry does not say. */
  historyDays?: number;
  topAction: {
    message: string;
    tone: Tone;
    href?: string;
    linkLabel?: string;
  } | null;
};

export type InsightsViewModel = {
  windowRange: '7d' | '30d';
  timeZone: string;
  msptBudget: number;
  tpsTarget: number;
  enabled: boolean;
  sufficientData: boolean;
  overview: {
    headline: string;
    subline: string;
    tone: Tone;
    tagWord: string;
    kpis: KpiItem[];
    dailyCharts: DailyChartSpec[];
    takeaways: TakeawayItem[];
    baseline: BaselineView;
  };
  incidents: {
    kpis: KpiItem[];
    stickyLag: StickyLagView[];
    outliers: OutlierMinuteView[];
    relatedEvents: RelatedEventView[];
  };
  load: {
    loadKpis: KpiItem[];
    playerBins: PlayerBinView[];
    correlations: CorrelationView[];
    scheduleKpis: KpiItem[];
    quietHours: RankedHourView[];
    busyHours: RankedHourView[];
    typicalDay: TypicalHourView[];
    heatmap: {
      hasData: boolean;
      hours: string[];
      rows: Array<{ dow: number; day: string; cells: HeatmapCellView[] }>;
    };
  };
  world: {
    dimensions: WorldDimView[];
    selectedDim?: WorldDimView;
    classifiers: WorldClassifierView[];
    worldKpis: KpiItem[];
    compare: {
      ready: boolean;
      waitText?: string;
      headline: string;
      scaleMax: number;
      rows: WorldCompareRow[];
    };
    chunkTickets: {
      hasData: boolean;
      loaded: number;
      spawn: number;
      forced: number;
      modForced: number;
      dynamic: number;
      tickets: number;
      keptPct: number;
      note: string;
    };
    entityTypes: Array<{ type: string; name: string; count: number; sharePct: number }>;
    censusAtLabel: string;
  };
  configs: {
    summaryCards: Array<{ label: string; value: string; note: string; pct?: number; tagWord?: string; tagTone?: Tone }>;
    status: string;
    source: string;
    counts: { all: number; consider: number; fine: number };
    properties: ConfigPropView[];
    javaFlags: {
      hasData: boolean;
      baselineName: string;
      javaVersion: string;
      advice: string;
      recommendAction: string;
      matched: number;
      expected: number;
      current: string;
      missing: string;
      recommended: string;
      zgc: string;
    };
    modIssues: {
      activeCount: number;
      updatedAtLabel: string;
      entries: Array<{ id: string; modId: string; title: string; summary: string; line: string; href: string; tone: Tone }>;
      modsHref: string;
    };
    sparkHref: string;
  };
  digest: {
    latest: DigestCardView | null;
    earlier: DigestCardView[];
  };
};

export type InsightsInput = {
  dash?: WirePerformanceDashboard;
  rollups?: WirePerformanceRollups;
  ops?: WireOpsCache;
  digest?: WireWeeklyDigest;
  live?: WireLive;
  configAudit?: WireConfigAudit;
  limits?: WireRulebookLimits;
  windowRange: '7d' | '30d';
  selectedDimId?: string;
  omitHeapFlags: boolean;
  configFilter: 'all' | 'consider' | 'fine';
  configQuery: string;
  worldQuery: string;
};

const HEATMAP_DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'] as const;

function num(v: unknown): number | undefined {
  return typeof v === 'number' && Number.isFinite(v) ? v : undefined;
}

function fmtNum(v: number | undefined, digits = 0, suffix = ''): string {
  if (v === undefined) return '-';
  const rounded = digits === 0 ? Math.round(v) : Number(v.toFixed(digits));
  const clean = rounded === 0 ? 0 : rounded;
  const text = digits === 0 ? clean.toLocaleString('en-US') : clean.toFixed(digits);
  return suffix ? `${text}${suffix}` : text;
}

/** A readable name for a registry id when the digest only carries the id: cold_sweat becomes Cold Sweat. */
function modNameFromId(id: string): string {
  return id
    .split(/[-_]+/)
    .filter(Boolean)
    .map((w) => w.charAt(0).toUpperCase() + w.slice(1))
    .join(' ');
}

function resolveZone(timeZone?: string): string {
  if (!timeZone) return 'UTC';
  try {
    new Intl.DateTimeFormat('en-GB', { timeZone }).format(0);
    return timeZone;
  } catch {
    return 'UTC';
  }
}

function formatZoned(iso: string | undefined, timeZone: string, opts: Intl.DateTimeFormatOptions): string {
  if (!iso) return 'Not reported';
  const ms = Date.parse(iso);
  if (!Number.isFinite(ms)) return 'Not reported';
  try {
    return new Intl.DateTimeFormat('en-GB', { ...opts, timeZone }).format(ms);
  } catch {
    return new Intl.DateTimeFormat('en-GB', { ...opts, timeZone: 'UTC' }).format(ms);
  }
}

function formatShortWhen(iso: string | undefined, timeZone: string): string {
  return formatZoned(iso, timeZone, { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
}

function formatShortDate(iso: string | undefined, timeZone: string): string {
  return formatZoned(iso, timeZone, { day: 'numeric', month: 'short' });
}

function formatClockOnly(iso: string | undefined, timeZone: string): string {
  return formatZoned(iso, timeZone, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
}

function getOffsetMinutes(timeZone: string, at: Date): number {
  try {
    const parts = new Intl.DateTimeFormat('en-US', {
      timeZone,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hourCycle: 'h23',
    }).formatToParts(at);
    const get = (type: string) => Number(parts.find((p) => p.type === type)?.value ?? 0);
    const asUtc = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour'), get('minute'), get('second'));
    return Math.round((asUtc - at.getTime()) / 60000);
  } catch {
    return 0;
  }
}

function utcCellToLocal(dowUtc: number, hourUtc: number, timeZone: string, refDate: Date): { dow: number; hour: number } {
  const offsetMin = getOffsetMinutes(timeZone, refDate);
  const week = 7 * 1440;
  const localMinutes = (((dowUtc * 1440 + hourUtc * 60 + offsetMin) % week) + week) % week;
  return {
    dow: Math.floor(localMinutes / 1440),
    hour: Math.floor((localMinutes % 1440) / 60),
  };
}

function limitVal(limits: WireRulebookLimits | undefined, name: string): number | undefined {
  const row = limits?.limits?.find((l) => l.name === name);
  return num(row?.value);
}

const TAB_LINK_MAP: Record<string, { page: PageId; label: string; extra?: Record<string, string> }> = {
  live: { page: 'live', label: 'Open Live' },
  performance: { page: 'live', label: 'Open Live' },
  issues: { page: 'issues', label: 'Open Issues' },
  crashes: { page: 'crashes', label: 'Open Crashes' },
  mods: { page: 'mods', label: 'Open Mods' },
  spark: { page: 'spark', label: 'Open Spark' },
  logs: { page: 'logs', label: 'Open Logs' },
  startup: { page: 'startup', label: 'Open Startup' },
  backups: { page: 'backups', label: 'Open Backups' },
  activity: { page: 'activity', label: 'Open Activity' },
  players: { page: 'players', label: 'Open Players' },
  session: { page: 'players', label: 'Open Players' },
};

function mapTabLink(tab: string | undefined, hintText = ''): { href?: string; linkLabel?: string } {
  if (!tab) return {};
  const key = tab.trim().toLowerCase();
  if (key === 'insights') {
    const lower = hintText.toLowerCase();
    if (lower.includes('disk') || lower.includes('backup') || lower.includes('storage') || lower.includes('space')) {
      return { href: hrefFor('storage'), linkLabel: 'Open Storage' };
    }
    if (lower.includes('world') || lower.includes('entity') || lower.includes('chunk')) {
      return { href: hrefFor('insights', { view: 'world' }), linkLabel: 'Open World' };
    }
    if (lower.includes('heap') || lower.includes('flag') || lower.includes('java') || lower.includes('ram')) {
      return { href: hrefFor('insights', { view: 'configs' }), linkLabel: 'Open Settings and Java flags' };
    }
    return {};
  }
  const target = TAB_LINK_MAP[key];
  if (!target) return {};
  return { href: hrefFor(target.page, target.extra), linkLabel: target.label };
}

function severityTone(sev: string | undefined): Tone {
  const s = (sev || '').toLowerCase();
  if (s === 'critical' || s === 'danger' || s === 'error') return 'serious';
  if (s === 'warning' || s === 'warn' || s === 'consider' || s === 'degraded') return 'needs';
  if (s === 'ok' || s === 'good' || s === 'fine') return 'good';
  return 'neutral';
}

/** Short owner wording for the advisor action word the server sends; an unknown word is shown as it came. */
const RECOMMEND_ACTION_LABELS: Record<string, string> = {
  fix_java_first: 'Fix the Java version first',
  adopt_baseline: 'Adopt the baseline flags',
  complete_baseline: 'Add the missing baseline flags',
  apply_large_overrides: 'Apply the large-heap overrides',
  keep: 'Keep your flags',
  keep_advanced: 'Keep your flags',
  optional_zgc: 'ZGC is optional',
  defaults_ok: 'Default settings are fine',
};

function recommendActionLabel(word: string | null | undefined): string {
  if (!word) return '';
  return RECOMMEND_ACTION_LABELS[word] ?? word;
}

export function stripHeapFlags(flagsText: string): string {
  return flagsText
    .split(/\s+/)
    .filter((tok) => tok && !/^-Xm[sx]/i.test(tok))
    .join(' ')
    .trim();
}

/** The ask: 'WatchTower has 9 hours of history. Insights get useful after about 3 days.' */
export const HISTORY_NEEDED_HOURS = 72;

export function historyBanner(oldestIso: string | undefined, enabled: boolean, nowMs: number): string | null {
  if (!enabled) return null;
  const oldest = oldestIso ? Date.parse(oldestIso) : NaN;
  const hours = Number.isFinite(oldest) ? Math.max(0, (nowMs - oldest) / 3_600_000) : 0;
  if (hours >= HISTORY_NEEDED_HOURS) return null;
  const have =
    hours < 1
      ? 'less than an hour'
      : hours < 24
        ? `${Math.floor(hours)} ${Math.floor(hours) === 1 ? 'hour' : 'hours'}`
        : `${Math.floor(hours / 24)} ${Math.floor(hours / 24) === 1 ? 'day' : 'days'}`;
  return `WatchTower has ${have} of history. Insights get useful after about 3 days.`;
}

const DATA_FILE_CATEGORIES = new Set(['recipe_missing_item', 'recipe_compat', 'recipe_format', 'loot_parse']);
const MOD_LOG_PHRASES: Record<string, string> = {
  registry_missing: 'items or blocks are missing',
  mod_corrupt: 'the mod file looks damaged',
  mod_version_mismatch: 'it needs a different version of another mod',
  mod_load_failed: 'the mod did not load',
  kubejs_script: 'script errors',
  server_config_corrupt: 'a config file is broken',
  engine_packaging: 'the mod is packaged wrongly',
  create_contraption: 'contraption errors',
};

/** One short line for a mod with log errors, no raw resource names. */
export function modLogLine(m: { mod_id: string; title?: string; top_category?: string }): string {
  const count = /(\d[\d,]*)\s+log error/i.exec(m.title ?? '')?.[1]?.replace(/,/g, '');
  const cat = m.top_category ?? '';
  const n = count ? Number(count) : null;
  if (DATA_FILE_CATEGORIES.has(cat)) {
    return n !== null ? `${m.mod_id}: ${n} data ${n === 1 ? 'file' : 'files'} failed to load` : `${m.mod_id}: data files failed to load`;
  }
  const why = MOD_LOG_PHRASES[cat];
  if (n !== null) return `${m.mod_id}: ${n} log ${n === 1 ? 'error' : 'errors'}${why ? `, ${why}` : ''}`;
  return `${m.mod_id}: ${why ?? 'errors in the log'}`;
}

export function aggregateDailyFreeSpace(
  rollups?: WirePerformanceRollups,
  timeZone?: string,
): DailyFreeSpacePoint[] {
  const rows = rollups?.rows;
  if (!Array.isArray(rows) || rows.length === 0) return [];
  const zone = resolveZone(timeZone);

  const buckets = new Map<string, { sum: number; count: number; ms: number }>();
  for (const row of rows) {
    const free = num(row.disk_free_gb_avg);
    const ms = Date.parse(row.ts);
    if (free === undefined || !Number.isFinite(ms)) continue;
    let dateKey: string;
    try {
      dateKey = new Intl.DateTimeFormat('en-CA', {
        timeZone: zone,
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
      }).format(ms);
    } catch {
      dateKey = new Intl.DateTimeFormat('en-CA', {
        timeZone: 'UTC',
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
      }).format(ms);
    }
    const existing = buckets.get(dateKey);
    if (existing) {
      existing.sum += free;
      existing.count += 1;
    } else {
      buckets.set(dateKey, { sum: free, count: 1, ms });
    }
  }

  const sorted = [...buckets.entries()].sort((a, b) => a[0].localeCompare(b[0])).slice(-14);
  return sorted.map(([date, b], i) => {
    const ymd = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date);
    const labelDate = ymd ? new Date(Date.UTC(Number(ymd[1]), Number(ymd[2]) - 1, Number(ymd[3]))) : new Date(b.ms);
    let label: string;
    try {
      label = new Intl.DateTimeFormat('en-GB', {
        timeZone: ymd ? 'UTC' : zone,
        day: 'numeric',
        month: 'short',
      }).format(labelDate);
    } catch {
      label = date;
    }
    return {
      date,
      label,
      freeGb: Math.round((b.sum / b.count) * 10) / 10,
      isLatest: i === sorted.length - 1,
    };
  });
}

function csvCell(v: string | number | undefined): string {
  const raw = v === undefined ? '' : String(v);
  return /[",\n\r]/.test(raw) ? `"${raw.replace(/"/g, '""')}"` : raw;
}

export function buildLoadCsv(
  bins: Array<{ band: string; minutes: number; sharePct: number; msptAvg?: number; tpsAvg?: number }>,
): string {
  const lines = ['players_band,minutes,share_pct,mspt_avg,tps_avg'];
  for (const b of bins) {
    lines.push(
      [
        csvCell(b.band),
        csvCell(Number.isFinite(b.minutes) ? b.minutes : 0),
        csvCell(Number.isFinite(b.sharePct) ? b.sharePct.toFixed(1) : '0.0'),
        csvCell(b.msptAvg !== undefined && Number.isFinite(b.msptAvg) ? b.msptAvg.toFixed(1) : ''),
        csvCell(b.tpsAvg !== undefined && Number.isFinite(b.tpsAvg) ? b.tpsAvg.toFixed(2) : ''),
      ].join(','),
    );
  }
  return `${lines.join('\n')}\n`;
}

/** The copy for Discord: the headline, the same lines as the page, and the one "Do this". */
/** The words that identify an action: its first 40 characters, lower case, one space between words. */
function actionKey(message: string): string {
  return message.toLowerCase().replace(/\s+/g, ' ').trim().slice(0, 40);
}

const squash = (s: string) => s.toLowerCase().replace(/\s+/g, ' ');

/**
 * What the digest card shows, in order: headline, tiles, one line per area, one "Do this", notes.
 * The action is said once. Older digests wrote it into the headline and a line as well, so those copies go.
 */
export function digestLayout(entry: DigestCardView): {
  headline: string;
  tiles: KpiItem[];
  lines: DigestLineView[];
  action: DigestCardView['topAction'];
  notes: string[];
} {
  const key = entry.topAction ? actionKey(entry.topAction.message) : '';
  let headline = entry.summary;
  let lines = entry.lines;
  let action = entry.topAction;
  if (action && key) {
    const sentences = headline.split(/(?<=[.!?])\s+/);
    const kept = sentences.filter((s) => !squash(s).includes(key));
    if (kept.length === 0) {
      // The headline is the action. Say it there and leave the box out.
      action = null;
    } else if (kept.length < sentences.length) {
      headline = kept.join(' ');
    }
    if (action) lines = lines.filter((l) => !squash(l.text).includes(key));
  }
  const notes: string[] = [];
  if (entry.madeNote) notes.push(entry.madeNote);
  if (entry.trigger !== 'schedule' && entry.historyDays !== undefined && entry.historyDays < 3) {
    notes.push(
      entry.historyDays === 0
        ? 'No days of history yet, so this week is thin.'
        : `Only ${entry.historyDays} ${entry.historyDays === 1 ? 'day' : 'days'} of history so far, so this week is thin.`,
    );
  }
  return { headline, tiles: entry.kpis, lines, action, notes };
}

export function buildDigestMarkdown(digest: DigestCardView): string {
  const layout = digestLayout(digest);
  const out: string[] = [`# Weekly digest (${digest.periodLabel})`, ''];
  // The headline names the grade when it is not Healthy. Say it here only when the headline did not.
  if (!layout.headline.includes(digest.gradeWord)) {
    out.push(`Grade: ${digest.gradeWord}`, '');
  }
  out.push(layout.headline, '');
  if (layout.lines.length > 0) {
    for (const l of layout.lines) {
      out.push(`- ${l.label}: ${l.text}`);
    }
  } else {
    for (const k of layout.tiles) {
      out.push(`- ${k.label}: ${k.value}${k.note && k.note !== '-' ? ` (${k.note})` : ''}`);
    }
  }
  if (layout.action) {
    out.push('', `Do this: ${layout.action.message}`);
  }
  return out.join('\n');
}

const DIGEST_AREA_LABELS: Record<string, string> = {
  crashes: 'Crashes',
  startup: 'Startup',
  mod_errors: 'Mod errors',
  performance: 'Performance',
  disk: 'Disk',
  mods: 'Mods',
};

function formatDurationMinutes(minutes: number | undefined): string {
  if (minutes === undefined) return '-';
  const rounded = Math.round(minutes);
  if (rounded < 60) return `${rounded} min`;
  const h = Math.floor(rounded / 60);
  const m = rounded % 60;
  return m > 0 ? `${h} h ${m} min` : `${h} h`;
}

function formatBandLabel(band: string): string {
  if (band === '0') return 'Nobody on';
  return `${band} players`;
}

function formatEntityName(type: string): string {
  const bare = type.includes(':') ? type.slice(type.indexOf(':') + 1) : type;
  const spaced = bare.replace(/_/g, ' ').trim();
  if (!spaced) return type;
  return spaced.charAt(0).toUpperCase() + spaced.slice(1);
}

function formatDurationSec(sec: number | undefined): string {
  if (sec === undefined) return 'Not reported';
  const min = Math.round(sec / 60);
  return formatDurationMinutes(min);
}

export function buildInsightsView(input: InsightsInput, timeZone?: string): InsightsViewModel {
  const zone = resolveZone(timeZone);
  const dash = input.dash;
  const ops = input.ops;
  const live = input.live;
  const configAudit = input.configAudit;

  const msptBudget = num(dash?.mspt_warn) ?? limitVal(input.limits, 'limit.band.mspt.danger') ?? 50;
  const tpsTarget = num(dash?.tps_warn) ?? limitVal(input.limits, 'limit.band.tps.warn') ?? 18;
  const enabled = dash?.enabled !== false;
  const sufficientData = dash?.sufficient_data !== false;
  const refDate = dash?.generated_at && Number.isFinite(Date.parse(dash.generated_at))
    ? new Date(dash.generated_at)
    : new Date();

  // --- OVERVIEW ---
  const ext = dash?.summary_extended;
  const deltas = dash?.period_compare?.deltas;
  const msptAvg = num(ext?.mspt_avg);
  const msptP95 = num(ext?.mspt_p95);
  const tpsAvg = num(ext?.tps_avg);
  const lowTpsMin = num(ext?.low_tps_minutes);
  const playersPeak = num(ext?.players_peak);
  const heapAvg = num(ext?.heap_used_gb_avg);
  const heapPressureAvg = num(ext?.heap_pressure_pct_avg);
  const cpuAvg = num(ext?.cpu_pct_avg);
  const gcAvg = num(ext?.gc_pause_pct_avg);
  const stickyCount = num(ext?.sticky_episode_count) ?? dash?.sticky_lag?.length ?? 0;

  const spanText = input.windowRange === '30d' ? 'last 30 days' : 'last 7 days';
  let ovHeadline = `Waiting for performance history over the ${spanText}.`;
  let ovSubline = 'WatchTower builds averages once enough live samples arrive.';
  let ovTone: Tone = 'neutral';
  let ovTag = 'Waiting';

  if (!enabled) {
    ovHeadline = 'Performance rollups are turned off.';
    ovSubline = 'Turn on performance history in WatchTower settings to see trends here.';
  } else if (!sufficientData && !dash?.daily_series?.length) {
    ovHeadline = `Still collecting data for the ${spanText}.`;
    ovSubline = 'Charts and comparisons appear once enough minutes have been recorded.';
  } else if (dash) {
    const overMspt = msptP95 !== undefined && msptP95 > msptBudget;
    const hasLowTps = lowTpsMin !== undefined && lowTpsMin > 0;
    if (overMspt || hasLowTps) {
      ovTone = (msptP95 ?? 0) > msptBudget + 10 ? 'serious' : 'needs';
      ovTag = ovTone === 'serious' ? 'Slow' : 'Needs you';
      ovHeadline =
        msptP95 !== undefined
          ? `Worst 5% tick time hit ${fmtNum(msptP95, 1, ' ms')} over the ${spanText}.`
          : `${fmtNum(lowTpsMin, 0)} slow-tick minutes recorded over the ${spanText}.`;
      const parts: string[] = [];
      if (msptAvg !== undefined) parts.push(`Average tick time was ${fmtNum(msptAvg, 0, ' ms')}`);
      if (lowTpsMin !== undefined) parts.push(`${fmtNum(lowTpsMin, 0)} low-TPS minutes`);
      if (stickyCount > 0) parts.push(`${stickyCount} lag ${stickyCount === 1 ? 'stretch' : 'stretches'}`);
      ovSubline = parts.length ? `${parts.join(', ')}.` : `Measured against the ${msptBudget} ms tick budget.`;
    } else {
      ovTone = 'good';
      ovTag = 'OK';
      ovHeadline = `Ticks stayed under the ${msptBudget} ms budget over the ${spanText}.`;
      ovSubline =
        msptAvg !== undefined
          ? `Average tick time was ${fmtNum(msptAvg, 0, ' ms')} with ${fmtNum(tpsAvg, 1)} average TPS.`
          : 'Performance stayed steady.';
    }
  }

  const msptDelta = num(deltas?.mspt_avg?.delta);
  const peakDelta = num(deltas?.players_peak?.delta);
  const lowDelta = num(deltas?.low_tps_minutes?.delta);

  const overviewKpis: KpiItem[] = [
    {
      label: 'Average tick time',
      value: fmtNum(msptAvg, 0, ' ms'),
      note:
        msptDelta !== undefined
          ? `${msptDelta >= 0 ? '+' : ''}${fmtNum(msptDelta, 0, ' ms')} vs prior`
          : `Budget ${msptBudget} ms`,
      tone: msptAvg !== undefined && msptAvg > msptBudget ? 'needs' : undefined,
    },
    {
      label: 'Worst 5% tick time',
      value: fmtNum(msptP95, 1, ' ms'),
      note: msptP95 !== undefined && msptP95 > msptBudget ? `Over ${msptBudget} ms budget` : `Under ${msptBudget} ms budget`,
      tone: msptP95 !== undefined && msptP95 > msptBudget ? 'needs' : 'good',
    },
    {
      label: 'Average TPS',
      value: fmtNum(tpsAvg, 1),
      note:
        lowTpsMin !== undefined
          ? `${fmtNum(lowTpsMin, 0)} low-TPS min${lowDelta !== undefined ? ` (${lowDelta >= 0 ? '+' : ''}${fmtNum(lowDelta, 0)})` : ''}`
          : `Target ${tpsTarget}`,
      tone: tpsAvg !== undefined && tpsAvg < tpsTarget ? 'needs' : undefined,
    },
    {
      label: 'Peak players',
      value: fmtNum(playersPeak, 0),
      note: peakDelta !== undefined ? `${peakDelta >= 0 ? '+' : ''}${fmtNum(peakDelta, 0)} vs prior` : 'Online at once',
    },
    {
      label: 'Average heap',
      value: fmtNum(heapAvg, 1, ' GB'),
      note: heapPressureAvg !== undefined ? `${fmtNum(heapPressureAvg, 0, '%')} of limit` : 'JVM heap',
    },
    {
      label: 'Average CPU',
      value: fmtNum(cpuAvg, 0, '%'),
      note: gcAvg !== undefined ? `GC pauses ${fmtNum(gcAvg, 1, '%')}` : 'Host CPU',
    },
  ];

  const dailyRaw = dash?.daily_series ?? [];
  const dailyRowsMapped = dailyRaw.map((d) => {
    const ymd = /^(\d{4})-(\d{2})-(\d{2})$/.exec(d.date);
    const dt = ymd ? new Date(Date.UTC(Number(ymd[1]), Number(ymd[2]) - 1, Number(ymd[3]))) : new Date(d.date);
    const dayLabel = Number.isFinite(dt.getTime())
      ? new Intl.DateTimeFormat('en-GB', { timeZone: ymd ? 'UTC' : zone, day: 'numeric', month: 'short' }).format(dt)
      : d.date;
    return { ...d, dayLabel };
  });

  const tpsVals = dailyRowsMapped.map((d) => num(d.tps_avg)).filter((v): v is number => v !== undefined);
  const tpsFloor = tpsVals.length > 0 && Math.min(...tpsVals) >= 18 ? 18 : 0;
  const xmxGb = num(dash?.ram_sizing?.xmx_gb) ?? num(live?.latest?.jvm_health_live?.xmx_gb);

  const dailyCharts: DailyChartSpec[] = dailyRowsMapped.length
    ? [
        {
          id: 'mspt_p95',
          title: 'Tick time (worst 5%)',
          caption: 'Yellow bars passed the tick budget.',
          unit: 'ms',
          channel: 'tps',
          budget: { value: msptBudget, label: `${msptBudget} ms budget` },
          isOverBudget: (v) => v > msptBudget,
          rows: dailyRowsMapped.map((d) => ({
            day: d.dayLabel,
            date: d.date,
            value: num(d.mspt_p95) ?? 0,
          })),
        },
        {
          id: 'tps_avg',
          title: 'TPS (daily average)',
          caption: 'Target is 20.0; dips under target show yellow.',
          unit: 'TPS',
          channel: 'tps',
          budget: { value: tpsTarget, label: `${tpsTarget} target` },
          floor: tpsFloor,
          isOverBudget: (v) => v < tpsTarget,
          rows: dailyRowsMapped.map((d) => ({
            day: d.dayLabel,
            date: d.date,
            value: num(d.tps_avg) ?? 0,
          })),
        },
        {
          id: 'heap_avg',
          title: 'Average heap',
          caption: xmxGb !== undefined ? `Out of ${xmxGb} GB heap limit.` : 'Average used Java heap.',
          unit: 'GB',
          channel: 'heap',
          budget: xmxGb !== undefined ? { value: xmxGb, label: `${xmxGb} GB limit` } : undefined,
          isOverBudget: () => false,
          rows: dailyRowsMapped.map((d) => ({
            day: d.dayLabel,
            date: d.date,
            value: num(d.heap_avg) ?? 0,
          })),
        },
        {
          id: 'cpu_avg',
          title: 'Average CPU',
          caption: 'Host CPU use across each day.',
          unit: '%',
          channel: 'cpu',
          budget: { value: 85, label: '85% high' },
          isOverBudget: (v) => v > 85,
          rows: dailyRowsMapped.map((d) => ({
            day: d.dayLabel,
            date: d.date,
            value: num(d.cpu_avg) ?? 0,
          })),
        },
      ]
    : [];

  const takeaways: TakeawayItem[] = (dash?.insights ?? []).map((ins, i) => {
    const link = mapTabLink(ins.tab, `${ins.id} ${ins.title} ${ins.summary ?? ''}`);
    return {
      id: ins.id || `ins-${i}`,
      title: ins.title,
      summary: ins.summary ?? '',
      detail: ins.detail,
      tone: severityTone(ins.severity),
      ...link,
    };
  });

  const reg = dash?.baseline_regression;
  const hasBaseline = Boolean(reg?.has_baseline);
  const bm = reg?.baseline_metrics;
  const cm = reg?.current_metrics;
  const dp = reg?.deltas_pct;
  const baselineRows: BaselineRow[] = [];
  if (hasBaseline && bm && cm) {
    const addRow = (label: string, bVal: number | undefined, cVal: number | undefined, dPct: number | undefined, unit: string, digits: number, lowerIsBetter: boolean) => {
      if (bVal === undefined && cVal === undefined) return;
      const max = Math.max(bVal ?? 0, cVal ?? 0, 1);
      const worse =
        dPct !== undefined
          ? dPct > (reg?.threshold_pct ?? 15)
          : bVal !== undefined && cVal !== undefined && (lowerIsBetter ? cVal > bVal * 1.1 : cVal < bVal * 0.9);
      const deltaStr =
        dPct !== undefined ? `${dPct > 0 ? '+' : ''}${fmtNum(dPct, 1, '%')}` : '-';
      baselineRows.push({
        label,
        baselineText: fmtNum(bVal, digits, unit),
        currentText: fmtNum(cVal, digits, unit),
        deltaText: deltaStr,
        worse,
        baselinePct: Math.min(100, Math.round(((bVal ?? 0) / max) * 100)),
        currentPct: Math.min(100, Math.round(((cVal ?? 0) / max) * 100)),
      });
    };
    addRow('Tick time (worst 5%)', num(bm.mspt_p95), num(cm.mspt_p95), num(dp?.mspt_p95), ' ms', 1, true);
    addRow('Heap pressure (worst 5%)', num(bm.heap_pressure_pct_p95), num(cm.heap_pressure_pct_p95), num(dp?.heap_pressure_pct_p95), '%', 0, true);
    addRow('TPS (median)', num(bm.tps_p50), num(cm.tps_p50), num(dp?.tps_p50), '', 1, false);
  }

  const baseline: BaselineView = {
    hasBaseline,
    active: Boolean(reg?.active),
    canSetBaseline: reg?.can_set_baseline !== false,
    thinBaseline: Boolean(reg?.thin_baseline),
    tone: reg?.active ? severityTone(reg.severity ?? 'warning') : hasBaseline ? 'good' : 'neutral',
    tagWord: reg?.active ? 'Slower than baseline' : hasBaseline ? 'Near baseline' : 'No baseline',
    label: reg?.label || (hasBaseline ? 'Comparing against your saved baseline' : 'No baseline saved yet'),
    detail: reg?.detail || 'Save a baseline on a calm day to spot slow regressions later.',
    capturedAtLabel: reg?.baseline_captured_at ? formatShortWhen(reg.baseline_captured_at, zone) : 'Not saved yet',
    sinceLabel: reg?.since ? formatShortWhen(reg.since, zone) : 'Not reported',
    thresholdPct: num(reg?.threshold_pct) ?? 15,
    rows: baselineRows,
    modCorrelation: reg?.mod_correlation?.note
      ? {
          likely: Boolean(reg.mod_correlation.likely),
          note: reg.mod_correlation.note,
          changeAtLabel: formatShortWhen(reg.mod_correlation.change_at, zone),
          jars: reg.mod_correlation.jars ?? [],
        }
      : undefined,
  };

  // --- INCIDENTS ---
  const stickyLag: StickyLagView[] = (dash?.sticky_lag ?? []).map((s) => ({
    startedAt: s.started_at,
    endedAt: s.ended_at,
    durationMin: num(s.duration_min),
    peakMspt: num(s.peak_mspt),
    whenLabel: `${formatShortWhen(s.started_at, zone)} to ${formatClockOnly(s.ended_at, zone)}`,
    durationText: formatDurationMinutes(num(s.duration_min)),
    peakMsptText: `${fmtNum(num(s.peak_mspt), 1, ' ms')} peak`,
    narrative: s.narrative,
  }));

  const outliers: OutlierMinuteView[] = (dash?.outlier_minutes ?? []).map((o) => ({
    ts: o.ts,
    whenLabel: formatShortWhen(o.ts, zone),
    playersText: `${fmtNum(num(o.players_max), 0)} players`,
    msptText: fmtNum(num(o.mspt_avg), 1, ' ms'),
    memText: fmtNum(num(o.mem_used_gb_avg), 1, ' GB host RAM'),
    reason: outlierReasonText(o.reason),
  }));

  // The related list the server builds has no crashes (PerformanceContextMerger.java:45-98); crash reports
  // live in the activity list (CrashReportScanner.java:135), so they are added here.
  const crashEvents = crashEventsIn(ops, dash?.generated_at ?? refDate.toISOString(), input.windowRange === '30d' ? 30 : 7);
  const relatedRaw = [
    ...(dash?.related_events ?? []),
    ...crashEvents
      .filter((c) => !(dash?.related_events ?? []).some((e) => e.ts === c.time && e.type === c.type))
      .map((c) => ({ ts: c.time, type: c.type, title: 'Crash report', detail: c.detail, tab_link: 'crashes' })),
  ];
  const relatedEvents: RelatedEventView[] = relatedRaw
    .sort((a, b) => Date.parse(b.ts) - Date.parse(a.ts))
    .map((e) => {
      const link = mapTabLink(e.tab_link, e.title);
      return {
        ts: e.ts,
        whenLabel: formatShortWhen(e.ts, zone),
        type: e.type,
        title: e.title,
        detail: e.detail,
        ...link,
      };
    });

  const longestStretch = stickyLag.reduce<number | undefined>((max, _, i) => {
    const dur = num(dash?.sticky_lag?.[i]?.duration_min);
    if (dur === undefined) return max;
    return max === undefined || dur > max ? dur : max;
  }, undefined);

  const incidentsKpis: KpiItem[] = [
    {
      label: 'Lag stretches',
      value: String(stickyLag.length),
      note: 'Sustained slow periods',
      tone: stickyLag.length > 0 ? 'needs' : 'good',
    },
    {
      label: 'Longest stretch',
      value: formatDurationMinutes(longestStretch),
      note: 'Continuous slow ticks',
    },
    {
      label: 'Quiet-hour slow ticks',
      value: String(outliers.length),
      note: 'Slow ticks with few players',
    },
    {
      label: 'Related events',
      value: String(relatedEvents.length),
      note: 'Crashes, mods and config changes',
    },
  ];

  // --- LOAD AND SCHEDULE ---
  const rawBins = dash?.player_bins ?? [];
  const totalBinMinutes = rawBins.reduce((s, b) => s + (num(b.minutes) ?? 0), 0);
  const playerBins: PlayerBinView[] = rawBins.map((b) => {
    const minutes = num(b.minutes) ?? 0;
    const sharePct = totalBinMinutes > 0 ? Math.round((minutes / totalBinMinutes) * 1000) / 10 : 0;
    const msptA = num(b.mspt_avg);
    const tpsA = num(b.tps_avg);
    return {
      band: b.players_band,
      bandLabel: formatBandLabel(b.players_band),
      minutes,
      timeText: formatDurationMinutes(minutes),
      sharePct,
      shareText: `${sharePct.toFixed(1)}%`,
      msptAvg: msptA,
      msptText: fmtNum(msptA, 1, ' ms'),
      tpsAvg: tpsA,
      tpsText: fmtNum(tpsA, 2),
      overBudget: msptA !== undefined && msptA > msptBudget,
    };
  });

  const commonBin = playerBins.reduce<PlayerBinView | undefined>(
    (best, b) => (!best || b.minutes > best.minutes ? b : best),
    undefined,
  );
  const slowestBin = playerBins.reduce<PlayerBinView | undefined>(
    (best, b) =>
      b.msptAvg !== undefined && (!best || best.msptAvg === undefined || b.msptAvg > best.msptAvg) ? b : best,
    undefined,
  );

  const loadKpis: KpiItem[] = [
    {
      label: 'Peak players',
      value: fmtNum(playersPeak, 0),
      note: 'Highest concurrent count',
    },
    {
      label: 'Most common band',
      value: commonBin ? commonBin.bandLabel : '-',
      note: commonBin ? `${commonBin.shareText} of recorded time` : 'No bands yet',
    },
    {
      label: 'Slowest band',
      value: slowestBin ? slowestBin.bandLabel : '-',
      note: slowestBin ? `${slowestBin.msptText} average tick` : 'No bands yet',
      tone: slowestBin?.overBudget ? 'needs' : undefined,
    },
  ];

  // Strict rule: NEVER include numeric correlation r!
  const correlations: CorrelationView[] = (dash?.correlations ?? []).map((c) => ({
    id: c.id,
    title: c.title,
    detail: c.detail,
    tone: severityTone(c.severity),
  }));

  const mapRankedHours = (rows: Array<{ hour_utc: number; avg_players: number; avg_mspt: number }> | undefined): RankedHourView[] => {
    if (!rows?.length) return [];
    const maxPlayers = Math.max(...rows.map((r) => num(r.avg_players) ?? 0), 1);
    return rows.map((r, i) => {
      const local = utcCellToLocal(0, num(r.hour_utc) ?? 0, zone, refDate);
      const ap = num(r.avg_players) ?? 0;
      const am = num(r.avg_mspt) ?? 0;
      return {
        rank: i + 1,
        hourLabel: `${String(local.hour).padStart(2, '0')}:00`,
        avgPlayers: ap,
        playersText: `${fmtNum(ap, 0)} avg players`,
        avgMspt: am,
        msptText: `${fmtNum(am, 1, ' ms')} tick`,
        barPct: Math.min(100, Math.round((ap / maxPlayers) * 100)),
        overBudget: am > msptBudget,
      };
    });
  };

  const quietHours = mapRankedHours(dash?.busy_quiet?.quiet_hours);
  const busyHours = mapRankedHours(dash?.busy_quiet?.busy_hours);

  // Localize hour_of_week into 7x24 grid in dashboard timeZone
  type Bucket = {
    minutes: number;
    playersSum: number;
    playersW: number;
    msptSum: number;
    msptW: number;
    tpsSum: number;
    tpsW: number;
  };
  const cellMap = new Map<string, Bucket>();
  for (const cell of dash?.hour_of_week ?? []) {
    const dowUtc = num(cell.dow);
    const hourUtc = num(cell.hour_utc);
    if (dowUtc === undefined || hourUtc === undefined) continue;
    const local = utcCellToLocal(Math.trunc(dowUtc), Math.trunc(hourUtc), zone, refDate);
    const key = `${local.dow}:${local.hour}`;
    let b = cellMap.get(key);
    if (!b) {
      b = { minutes: 0, playersSum: 0, playersW: 0, msptSum: 0, msptW: 0, tpsSum: 0, tpsW: 0 };
      cellMap.set(key, b);
    }
    const sm = Math.max(0, num(cell.sample_minutes) ?? 0);
    const w = Math.max(1, sm);
    b.minutes += sm;
    const ap = num(cell.avg_players);
    const am = num(cell.avg_mspt);
    const at = num(cell.avg_tps);
    if (ap !== undefined) {
      b.playersSum += ap * w;
      b.playersW += w;
    }
    if (am !== undefined) {
      b.msptSum += am * w;
      b.msptW += w;
    }
    if (at !== undefined) {
      b.tpsSum += at * w;
      b.tpsW += w;
    }
  }

  const hours24 = Array.from({ length: 24 }, (_, h) => String(h).padStart(2, '0'));
  const heatmapRows = HEATMAP_DAYS.map((day, dow) => ({
    dow,
    day,
    cells: hours24.map((hh, hour) => {
      const b = cellMap.get(`${dow}:${hour}`);
      return {
        dow,
        hour,
        dayLabel: day,
        hourLabel: `${hh}:00`,
        avgPlayers: b && b.playersW > 0 ? Math.round((b.playersSum / b.playersW) * 10) / 10 : undefined,
        avgMspt: b && b.msptW > 0 ? Math.round((b.msptSum / b.msptW) * 10) / 10 : undefined,
        avgTps: b && b.tpsW > 0 ? Math.round((b.tpsSum / b.tpsW) * 100) / 100 : undefined,
        sampleMinutes: b?.minutes ?? 0,
      };
    }),
  }));

  const typicalDay: TypicalHourView[] = hours24.map((hh, hour) => {
    const pVals: number[] = [];
    const mVals: number[] = [];
    for (let dow = 0; dow < 7; dow++) {
      const c = heatmapRows[dow]!.cells[hour]!;
      if (c.avgPlayers !== undefined) pVals.push(c.avgPlayers);
      if (c.avgMspt !== undefined) mVals.push(c.avgMspt);
    }
    const avgPlayers = pVals.length ? Math.round((pVals.reduce((s, v) => s + v, 0) / pVals.length) * 10) / 10 : 0;
    const avgMspt = mVals.length ? Math.round((mVals.reduce((s, v) => s + v, 0) / mVals.length) * 10) / 10 : 0;
    return {
      hour,
      label: `${hh}:00`,
      avgPlayers,
      avgMspt,
      overBudget: avgMspt > msptBudget,
    };
  });

  const scheduleKpis: KpiItem[] = [
    {
      label: 'Best for a restart',
      value: quietHours[0]?.hourLabel ?? '-',
      note: quietHours[0]?.playersText ?? 'Quietest average hour',
    },
    {
      label: 'Busiest hour',
      value: busyHours[0]?.hourLabel ?? '-',
      note: busyHours[0]?.playersText ?? 'Highest average players',
    },
    {
      label: 'Shown in time zone',
      value: zone,
      note: 'Localized from UTC rollups',
    },
  ];

  // --- WORLD AND STORAGE ---
  const wp = ops?.world_pressure;
  const dimensions: WorldDimView[] = (wp?.dimensions ?? []).map((d) => {
    const totalEnt = Math.max(1, num(d.entities) ?? 0);
    return {
      id: d.id,
      label: d.label || d.id,
      entities: num(d.entities),
      items: num(d.items),
      living: num(d.living),
      loadedChunks: num(d.loaded_chunks),
      spawnChunks: num(d.spawn_chunks),
      forcedChunks: num(d.forced_chunks),
      modForcedChunks: num(d.mod_forced_chunks),
      players: num(d.players),
      unattended: Boolean(d.unattended),
      entitiesBaselineP50: num(d.baseline?.entities_p50),
      entitiesBaselineP95: num(d.baseline?.entities_p95),
      topTypes: [...(d.top_types ?? [])]
        .sort((a, b) => (num(b.count) ?? 0) - (num(a.count) ?? 0))
        .map((t) => ({
          type: t.type,
          name: formatEntityName(t.type),
          count: num(t.count) ?? 0,
          sharePct: Math.round(((num(t.count) ?? 0) / totalEnt) * 1000) / 10,
        })),
    };
  });

  const selectedDim = dimensions.find((d) => d.id === input.selectedDimId) ?? dimensions[0];
  const classifiers: WorldClassifierView[] = (wp?.classifiers ?? []).map((c) => ({
    kind: c.kind,
    dimension: c.dimension,
    headline: c.headline,
    detail: c.detail,
    sustainedScans: num(c.sustained_scans) ?? 0,
    nextSteps: c.next_steps ?? [],
    href: hrefFor('issues'),
    linkLabel: 'Open Issues',
  }));

  const selEntities = selectedDim?.entities;
  const selItems = selectedDim?.items;
  const selChunks = selectedDim?.loadedChunks;
  const selKept =
    (selectedDim?.spawnChunks ?? 0) + (selectedDim?.forcedChunks ?? 0) + (selectedDim?.modForcedChunks ?? 0);

  const worldKpis: KpiItem[] = [
    {
      label: 'Entities',
      value: fmtNum(selEntities, 0),
      note:
        selectedDim?.entitiesBaselineP50 !== undefined
          ? `Usual ${fmtNum(selectedDim.entitiesBaselineP50, 0)} to ${fmtNum(selectedDim.entitiesBaselineP95, 0)}`
          : 'Loaded right now',
    },
    {
      label: 'Dropped items',
      value: fmtNum(selItems, 0),
      note:
        selItems !== undefined && selEntities !== undefined && selEntities > 0
          ? `${Math.round((selItems / selEntities) * 100)}% of entities here`
          : 'Loose items on ground',
      tone: selItems !== undefined && selItems >= 1000 ? 'needs' : undefined,
    },
    {
      label: 'Loaded chunks',
      value: fmtNum(selChunks, 0),
      note: `${fmtNum(selKept, 0)} spawn or force-loaded`,
    },
    {
      label: 'Players here',
      value: fmtNum(selectedDim?.players, 0),
      note: selectedDim?.unattended ? 'Unattended dimension' : 'Active in dimension',
    },
  ];

  const cmp = dash?.world_pressure_compare;
  const learning = wp?.learning === true;
  const quietVal = num(cmp?.quiet?.entities_p95);
  const busyVal = num(cmp?.busy?.entities_p95);
  const peakVal = num(cmp?.peak?.entities_max);
  const cmpSamples = num(cmp?.quiet?.sample_minutes) ?? num(cmp?.busy?.sample_minutes);
  const hasCompareHistory = (cmpSamples !== undefined && cmpSamples > 0) || (peakVal !== undefined && peakVal > 0);
  const compareReady = !learning && hasCompareHistory;
  const compareWaitText = learning
    ? COMPARE_WAIT_TEXT.learning
    : !compareReady
      ? COMPARE_WAIT_TEXT['no-history']
      : undefined;

  const nowTotalEntities =
    dimensions.length > 0
      ? dimensions.reduce((s, d) => s + (d.entities ?? 0), 0)
      : num(live?.latest?.entities);

  const rawCompareRows: Array<{ id: string; label: string; sub: string; value?: number; isNow?: boolean }> = [
    { id: 'quiet', label: 'Quiet hours', sub: '95th percentile', value: quietVal },
    { id: 'busy', label: 'Busy evening', sub: '95th percentile', value: busyVal },
    {
      id: 'peak',
      label: '7-day peak',
      sub: cmp?.peak?.entities_at ? formatShortWhen(cmp.peak.entities_at, zone) : 'Highest seen',
      value: peakVal,
    },
    { id: 'now', label: 'Now', sub: 'All dimensions', value: nowTotalEntities, isNow: true },
  ];
  const compareMax = Math.max(1, ...rawCompareRows.map((r) => r.value ?? 0));
  const nowItems = dimensions.reduce((sum, d) => sum + (d.items ?? 0), 0);
  const compareRows: WorldCompareRow[] = rawCompareRows
    .filter((r) => r.value !== undefined)
    .map((r) => ({
      id: r.id,
      label: r.label,
      sub: r.sub,
      value: r.value!,
      valueText: fmtNum(r.value, 0),
      barPct: Math.min(100, Math.round((r.value! / compareMax) * 100)),
      itemsPct: r.isNow && nowItems > 0 ? Math.min(100, Math.round((nowItems / compareMax) * 100)) : undefined,
      isNow: r.isNow,
    }));

  const compareHeadline =
    compareReady && nowTotalEntities !== undefined && busyVal !== undefined && busyVal > 0
      ? nowTotalEntities > busyVal
        ? `${Math.round(((nowTotalEntities - busyVal) / busyVal) * 100)}% above a busy evening.`
        : 'Within normal busy-evening entity counts.'
      : 'Comparing total entities across all dimensions.';

  const loadedChunksTotal =
    selectedDim?.loadedChunks ?? dimensions.reduce((s, d) => s + (d.loadedChunks ?? 0), 0);
  const spawnChunksTotal =
    selectedDim?.spawnChunks ?? dimensions.reduce((s, d) => s + (d.spawnChunks ?? 0), 0);
  const forcedChunksTotal =
    selectedDim?.forcedChunks ?? dimensions.reduce((s, d) => s + (d.forcedChunks ?? 0), 0);
  const modForcedChunksTotal =
    selectedDim?.modForcedChunks ?? dimensions.reduce((s, d) => s + (d.modForcedChunks ?? 0), 0);
  const ticketsCount = forcedChunksTotal + modForcedChunksTotal;
  const keptCount = spawnChunksTotal + ticketsCount;
  const dynamicChunks = Math.max(0, loadedChunksTotal - keptCount);
  const keptPct = loadedChunksTotal > 0 ? Math.round((keptCount / loadedChunksTotal) * 1000) / 10 : 0;

  const worldFilter = input.worldQuery.trim().toLowerCase();
  const entityTypes = (selectedDim?.topTypes ?? []).filter(
    (t) => !worldFilter || t.type.toLowerCase().includes(worldFilter) || t.name.toLowerCase().includes(worldFilter),
  );

  // --- CONFIGS ---
  const jvm = live?.latest?.jvm_health_live;
  const rawCurrentFlags = jvm?.current_flags ?? '';
  const rawRecommendedFlags = jvm?.recommended_flags ?? dash?.jvm_recommended_flags ?? '';
  const rawZgcFlags = jvm?.optional_zgc_flags ?? '';
  const rawMissingFlags = jvm?.missing_flags_paste?.join(' ') || jvm?.missing_flags?.join(' ') || '';

  const matchedFlags = num(jvm?.flags_coverage?.matched) ?? 0;
  const expectedFlags = num(jvm?.flags_coverage?.expected) ?? 0;
  const flagsPct = expectedFlags > 0 ? Math.round((matchedFlags / expectedFlags) * 100) : undefined;
  const gcPauseConfig = num(jvm?.gc_pause_pct_of_wall) ?? num(live?.latest?.gc_pause_pct);

  const ram = dash?.ram_sizing;
  const ramPeak = num(ram?.heap_used_gb_peak);
  const ramXmx = num(ram?.xmx_gb) ?? num(jvm?.xmx_gb);
  const ramHost = num(ram?.host_mem_gb) ?? num(live?.latest?.mem_total_gb);
  const ramPct = ramPeak !== undefined && ramXmx !== undefined && ramXmx > 0 ? Math.round((ramPeak / ramXmx) * 100) : undefined;

  const propsAll = (configAudit?.properties ?? []).map((p) => {
    const verdict = p.verdict || '';
    const vLower = verdict.toLowerCase();
    const bucket: ConfigPropView['bucket'] = vLower.includes('consider')
      ? 'consider'
      : vLower.includes('fine') || vLower.includes('ok')
        ? 'fine'
        : 'other';
    return {
      key: p.key,
      title: p.title || p.key,
      valueText: p.value ?? 'Not set',
      recommended: p.recommended || '-',
      verdict,
      bucket,
      detail: p.detail,
    };
  });
  const considerCount = num(configAudit?.summary?.consider) ?? propsAll.filter((p) => p.bucket === 'consider').length;
  const fineCount = num(configAudit?.summary?.fine) ?? propsAll.filter((p) => p.bucket === 'fine').length;
  const totalPropsCount = fineCount + considerCount + (num(configAudit?.summary?.missing) ?? 0);
  const propsPct = totalPropsCount > 0 ? Math.round((fineCount / totalPropsCount) * 100) : undefined;

  const cfgFilterLower = input.configQuery.trim().toLowerCase();
  const filteredProps = propsAll.filter((p) => {
    if (input.configFilter === 'consider' && p.bucket !== 'consider') return false;
    if (input.configFilter === 'fine' && p.bucket !== 'fine') return false;
    if (!cfgFilterLower) return true;
    return (
      p.key.toLowerCase().includes(cfgFilterLower) ||
      p.title.toLowerCase().includes(cfgFilterLower) ||
      p.detail.toLowerCase().includes(cfgFilterLower)
    );
  });

  const summaryCards: InsightsViewModel['configs']['summaryCards'] = [
    {
      label: 'Java flags',
      value: expectedFlags > 0 ? `${matchedFlags} of ${expectedFlags} recommended` : 'Not reported',
      note:
        jvm?.advice ||
        (gcPauseConfig !== undefined ? `GC pauses took ${fmtNum(gcPauseConfig, 1, '%')} of wall time.` : 'No live JVM report yet.'),
      pct: flagsPct,
      ...(jvm?.verdict === 'consider' ? { tagWord: 'Check flags', tagTone: 'needs' as Tone } : {}),
    },
    {
      label: 'Memory',
      value:
        ramPeak !== undefined && ramXmx !== undefined
          ? `Peak ${fmtNum(ramPeak, 1)} of ${fmtNum(ramXmx, 0)} GB`
          : ramXmx !== undefined
            ? `${fmtNum(ramXmx, 0)} GB heap`
            : 'Not reported',
      note:
        ram?.advice ||
        (ramHost !== undefined ? `Host has ${fmtNum(ramHost, 0)} GB total.` : 'Waiting for memory rollups.'),
      pct: ramPct,
    },
    {
      label: 'server.properties',
      value: totalPropsCount > 0 ? `${fineCount} of ${totalPropsCount} look right` : configAudit?.status === 'disabled' ? 'Audit disabled' : 'Not reported',
      note:
        considerCount > 0
          ? `${considerCount} ${considerCount === 1 ? 'setting' : 'settings'} worth a look below.`
          : 'Checked settings match recommendations.',
      pct: propsPct,
      ...(considerCount > 0 ? { tagWord: `${considerCount} to look at`, tagTone: 'needs' as Tone } : {}),
    },
  ];

  const modIssuesEntries = (ops?.mod_issues?.entries ?? []).map((m) => ({
    id: m.id,
    modId: m.mod_id,
    title: m.title,
    summary: m.summary || m.narrative,
    line: modLogLine(m),
    href: hrefFor('mods', { view: 'log-errors', mod: m.mod_id }),
    tone: severityTone(m.severity),
  }));

  // --- DIGEST ---
  type MadeBy = { jar?: string };
  const madeJar = (r: unknown): string | undefined => {
    const j = (r as { made_by?: MadeBy } | undefined)?.made_by?.jar;
    return typeof j === 'string' && j.trim() ? j.trim() : undefined;
  };
  const currentJar = madeJar(input.digest?.history?.[0]);
  const digestCards: DigestCardView[] = (input.digest?.history ?? []).map((row, idx) => {
    const jar = madeJar(row);
    const madeNote = !jar ? 'Made by an older version' : jar !== currentJar ? `Made by WatchTower ${jar}` : undefined;
    const historyDays = Array.isArray(row.days)
      ? row.days.filter((d) => typeof d?.mspt_avg === 'number' && Number.isFinite(d.mspt_avg)).length
      : undefined;
    const perf = row.performance;
    const crashes = row.crashes;
    const mods = row.mods;
    const disk = row.disk;
    const endIso = row.period_end || row.generated_at;
    const periodLabel = endIso ? `Week ending ${formatShortDate(endIso, zone)}` : `Week ${idx + 1}`;
    // The first scan lists every jar as added, so it gets its own tile text.
    const firstScan = mods?.baseline === true;
    const modChangesCount = (num(mods?.added) ?? 0) + (num(mods?.changed) ?? 0) + (num(mods?.removed) ?? 0);
    const deltaPct = num(perf?.mspt_delta_pct);
    const topActionObj = row.top_action;
    const hasTopAction = Boolean(topActionObj && (topActionObj.message || topActionObj.code));
    const topLink = hasTopAction ? mapTabLink(topActionObj?.tab_link, topActionObj?.message ?? '') : {};

    return {
      id: row.id || `digest-${idx}`,
      generatedAt: row.generated_at ? formatShortWhen(row.generated_at, zone) : 'Not reported',
      periodLabel,
      trigger: row.trigger || 'schedule',
      ...(madeNote ? { madeNote } : {}),
      ...(historyDays !== undefined ? { historyDays } : {}),
      gradeWord: row.grade_word || row.grade || 'Unknown',
      gradeTone: severityTone(row.grade),
      summary: row.headline || row.summary || 'Weekly summary recorded.',
      lines: (row.lines ?? [])
        .filter((l) => typeof l?.text === 'string' && l.text.trim() !== '')
        .map((l) => ({
          area: l.area ?? '',
          label: DIGEST_AREA_LABELS[l.area ?? ''] ?? (l.area ?? '').replace(/_/g, ' '),
          text: l.text ?? '',
          ...(typeof l.number === 'number' ? { number: l.number } : {}),
        })),
      kpis: [
        {
          label: 'Average tick',
          value: fmtNum(num(perf?.mspt_avg), 0, ' ms'),
          note: deltaPct !== undefined ? `${deltaPct >= 0 ? '+' : ''}${fmtNum(deltaPct, 0, '%')} vs prior` : '7-day average',
        },
        {
          label: `Minutes under ${tpsTarget} TPS`,
          value: fmtNum(num(perf?.low_tps_minutes), 0),
          note:
            num(perf?.low_tps_minutes_prior) !== undefined
              ? `${fmtNum(num(perf?.low_tps_minutes_prior), 0)} prior week`
              : 'Slow minutes this week',
        },
        {
          label: 'Crashes',
          value: fmtNum(num(crashes?.count), 0),
          note: crashes?.top_mod_id ? `Top mod: ${modNameFromId(crashes.top_mod_id)}` : 'Recorded crashes',
        },
        firstScan
          ? {
              label: 'Mod changes',
              value: `${fmtNum(num(mods?.tracked) ?? num(mods?.added), 0)} jars`,
              note: 'First scan',
            }
          : {
              label: 'Mod changes',
              value: String(modChangesCount),
              note: `${num(mods?.added) ?? 0} added, ${num(mods?.changed) ?? 0} updated`,
            },
        ...(num(disk?.days_until_full) !== undefined
          ? [
              {
                label: 'Disk runway',
                value: `About ${Math.round(num(disk?.days_until_full)!)} days`,
                note:
                  num(disk?.growth_gb_7d_est) !== undefined
                    ? `${fmtNum(num(disk?.growth_gb_7d_est), 1)} GB per week`
                    : 'Projected disk use',
              },
            ]
          : []),
      ],
      topAction: hasTopAction
        ? {
            message: topActionObj?.message || topActionObj?.code || '',
            tone: severityTone(topActionObj?.severity),
            ...topLink,
          }
        : null,
    };
  });

  return {
    windowRange: input.windowRange,
    timeZone: zone,
    msptBudget,
    tpsTarget,
    enabled,
    sufficientData,
    overview: {
      headline: ovHeadline,
      subline: ovSubline,
      tone: ovTone,
      tagWord: ovTag,
      kpis: overviewKpis,
      dailyCharts,
      takeaways,
      baseline,
    },
    incidents: {
      kpis: incidentsKpis,
      stickyLag,
      outliers,
      relatedEvents,
    },
    load: {
      loadKpis,
      playerBins,
      correlations,
      scheduleKpis,
      quietHours,
      busyHours,
      typicalDay,
      heatmap: {
        hasData: cellMap.size > 0,
        hours: hours24,
        rows: heatmapRows,
      },
    },
    world: {
      dimensions,
      selectedDim,
      classifiers,
      worldKpis,
      compare: {
        ready: compareReady,
        waitText: compareWaitText,
        headline: compareHeadline,
        scaleMax: compareMax,
        rows: compareRows,
      },
      chunkTickets: {
        hasData: loadedChunksTotal > 0 || keptCount > 0,
        loaded: loadedChunksTotal,
        spawn: spawnChunksTotal,
        forced: forcedChunksTotal,
        modForced: modForcedChunksTotal,
        dynamic: dynamicChunks,
        tickets: ticketsCount,
        keptPct,
        note:
          keptCount === 0
            ? '0 force-kept chunks. Chunks load and unload near players.'
            : ticketsCount === 0
              ? `${keptPct.toFixed(1)}% force-kept (spawn area only).`
              : `${keptPct.toFixed(1)}% force-kept (${ticketsCount} command or mod tickets).`,
      },
      entityTypes,
      censusAtLabel: wp?.census_at ? formatShortWhen(wp.census_at, zone) : 'Not reported',
    },
    configs: {
      summaryCards,
      status: configAudit?.status || 'unknown',
      source: configAudit?.source || 'server.properties',
      counts: {
        all: propsAll.length,
        consider: considerCount,
        fine: fineCount,
      },
      properties: filteredProps,
      javaFlags: {
        hasData: Boolean(rawCurrentFlags || rawRecommendedFlags || rawZgcFlags),
        baselineName: jvm?.baseline_name || configAudit?.jvm?.flags_profile || 'G1GC',
        javaVersion: jvm?.java_version || (configAudit?.jvm?.java_major ? `Java ${configAudit.jvm.java_major}` : 'Not reported'),
        advice: jvm?.advice || configAudit?.jvm?.advice || '',
        recommendAction: recommendActionLabel(jvm?.recommend_action),
        matched: matchedFlags,
        expected: expectedFlags,
        current: input.omitHeapFlags ? stripHeapFlags(rawCurrentFlags) : rawCurrentFlags,
        missing: rawMissingFlags,
        recommended: input.omitHeapFlags ? stripHeapFlags(rawRecommendedFlags) : rawRecommendedFlags,
        zgc: input.omitHeapFlags ? stripHeapFlags(rawZgcFlags) : rawZgcFlags,
      },
      modIssues: {
        activeCount: num(ops?.mod_issues?.active_count) ?? modIssuesEntries.length,
        updatedAtLabel: ops?.mod_issues?.updated_at ? formatShortWhen(ops.mod_issues.updated_at, zone) : 'Not reported',
        entries: modIssuesEntries,
        modsHref: hrefFor('mods'),
      },
      sparkHref: hrefFor('spark'),
    },
    digest: {
      latest: digestCards[0] ?? null,
      earlier: digestCards.slice(1),
    },
  };
}

/** The look-back toggle shows on every Insights tab so the tab bar never moves. Where a tab ignores it, it is greyed with a reason. */
export function windowToggleState(view: InsightsView): { enabled: boolean; note?: string } {
  switch (view) {
    case 'world':
      return { enabled: false, note: 'World always shows the last 14 days.' };
    case 'configs':
      return { enabled: false, note: "These settings don't change with the time range." };
    case 'digest':
      return { enabled: false, note: 'The digest always covers one week.' };
    default:
      return { enabled: true };
  }
}
