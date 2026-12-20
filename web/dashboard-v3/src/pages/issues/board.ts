// Pure builders for the DeskIssues board pieces: card words, the five card visuals and the History view.
// No React, no CSS. Every field read here is a field the server sends (cites sit on each builder).
import type { WireActivity, WireIssuesPeek, WireLive, WireOpsCache, WireSamples } from '../../api/wire.gen';
import { ariaSegments, fmtNum } from '../../kit/charts/boardChartsView';
import { emptyHistoryText } from '../../kit/pageState';

const MIN = 60_000;
const DAY = 86_400_000;

// ---------- words and times ----------

export const BOARD_KINDS: readonly { id: string; label: string }[] = [
  { id: 'lag', label: 'Lag' },
  { id: 'crash', label: 'Crash' },
  { id: 'join', label: 'Join' },
  { id: 'mem', label: 'Memory' },
  { id: 'tidy', label: 'Tidy up' },
  { id: 'update', label: 'Update' },
];

const OTHER_KIND: Record<string, string> = { boot_err: 'Startup', log_stale: 'Logs' };
const OTHER_SOURCE: Record<string, string> = {
  ops: 'Scan', backups: 'Backup', event: 'Event', catchup: 'Install', report: 'Install',
};

type KindIn = { kind: string; key: string; source: string; issueId?: string; ruleId?: string };

/** The board has six kind words. A row that fits none keeps the word it had before (Startup, Logs, Backup, ...). */
export function boardKindOf(i: KindIn): { id: string; label: string } {
  const word = (id: string) => ({ id, label: BOARD_KINDS.find((k) => k.id === id)!.label });
  if (i.kind === 'crash') return word('crash');
  if (i.kind === 'lag') return word('lag');
  const id = (i.issueId ?? i.key).toUpperCase();
  const rule = (i.ruleId ?? '').toLowerCase();
  if (/JOIN/.test(id) || rule.startsWith('join.')) return word('join');
  if (/HEAP|MEMORY|\bRAM\b|OOM/.test(id) || /^(heap|mem|ram)\./.test(rule)) return word('mem');
  if (/VIEW_DISTANCE|MSPT|\bTPS\b|LAG/.test(id) || /^(lag|tick|view)/.test(rule)) return word('lag');
  if (i.source === 'updates' || /UPDATE/.test(id)) return word('update');
  if (i.kind === 'mod' || i.kind === 'boot_warn') return word('tidy');
  return { id: 'other', label: OTHER_KIND[i.kind] ?? OTHER_SOURCE[i.source] ?? 'WatchTower' };
}

const FOUND: Record<string, string> = {
  join: 'Join check', crash: 'Crash report', lag: 'Live sample', update: 'Modrinth lookup', mem: 'Host sample', tidy: 'Mods scan',
};
const FOUND_SOURCE: Record<string, string> = {
  live: 'Live sample', ops: 'Scan', event: 'Event', catchup: 'Install', report: 'Install', updates: 'Update',
  crashes: 'Crash report', backups: 'Backup', boot: 'Boot',
};

/** The "Found by" column. */
export function foundBy(kindId: string, source: string): string {
  return FOUND[kindId] ?? FOUND_SOURCE[source] ?? 'WatchTower';
}

/** The small line beside the tag on an open card, for example "Crash report · Fri 30 Oct 07:44". */
export function metaLine(m: { kindId: string; source: string; near: string; climbText?: string }): string {
  if (m.kindId === 'lag' && m.climbText) return `Seen live · started ${m.climbText}, still going`;
  if (m.kindId === 'tidy' && m.source === 'boot') return `Found at boot · ${m.near}`;
  return `${foundBy(m.kindId, m.source)} · ${m.near}`;
}

function zoned(ms: number, tz: string | undefined, locale: string, opts: Intl.DateTimeFormatOptions): string {
  try {
    return new Intl.DateTimeFormat(locale, { ...opts, timeZone: tz }).format(ms).replace(',', '');
  } catch {
    return new Intl.DateTimeFormat(locale, opts).format(ms).replace(',', '');
  }
}

export const clockText = (ms: number, tz?: string): string =>
  zoned(ms, tz, 'en-GB', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
export const shortDate = (ms: number, tz?: string): string =>
  zoned(ms, tz, 'en-GB', { weekday: 'short', day: 'numeric', month: 'short' });
const dayMonth = (ms: number, tz?: string): string => zoned(ms, tz, 'en-GB', { day: 'numeric', month: 'short' });
const dayKey = (ms: number, tz?: string): string => zoned(ms, tz, 'en-CA', { year: 'numeric', month: '2-digit', day: '2-digit' });

/** "15:40 today" on the same local day as now, else "Fri 30 Oct 07:44". */
export function nearText(ms: number, nowMs: number, tz?: string): string {
  return dayKey(ms, tz) === dayKey(nowMs, tz) ? `${clockText(ms, tz)} today` : `${shortDate(ms, tz)} ${clockText(ms, tz)}`;
}

/** Minutes the zone is ahead of UTC at that moment. */
function offsetMin(ms: number, tz?: string): number {
  const p = zoned(ms, tz, 'en-CA', { year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' });
  const m = /^(\d+)-(\d+)-(\d+) (\d+):(\d+):(\d+)$/.exec(p);
  if (!m) return 0;
  const asUtc = Date.UTC(+m[1]!, +m[2]! - 1, +m[3]!, +m[4]!, +m[5]!, +m[6]!);
  return Math.round((asUtc - Math.floor(ms / 1000) * 1000) / MIN);
}

const floorHalfHour = (ms: number, tz?: string): number => {
  const off = offsetMin(ms, tz) * MIN;
  return Math.floor((ms + off) / (30 * MIN)) * 30 * MIN - off;
};
const ceilHalfHour = (ms: number, tz?: string): number => {
  const off = offsetMin(ms, tz) * MIN;
  return Math.ceil((ms + off) / (30 * MIN)) * 30 * MIN - off;
};

// ---------- the "Do this" line ----------

export type StepParts = { text: string; code?: string; copyLabel?: string };

/**
 * A step that ends in a command, a JVM flag or a message for a player is split into words and one copyable line.
 * "Clear the pile: /kill ..." becomes "Clear the pile with this command:" plus the command.
 * The server sends the whole step as one string (the steps array of an issue row); nothing is invented.
 */
export function splitStep(step: string): StepParts {
  const i = step.indexOf(': ');
  if (i < 1) return { text: step };
  const head = step.slice(0, i + 1);
  const tail = step.slice(i + 2).trim();
  if (!tail) return { text: step };
  const lead = head.slice(0, -1);
  if (/^\/\S/.test(tail)) {
    return { text: /command/i.test(head) ? head : `${lead} with this command:`, code: tail, copyLabel: 'Copy command' };
  }
  if (/^-X\w/.test(tail)) return { text: head, code: tail, copyLabel: 'Copy flag' };
  if (/^Send\b/i.test(head) && tail.length > 8) {
    return { text: /message/i.test(head) ? head : `${lead} this message:`, code: tail, copyLabel: 'Copy message' };
  }
  return { text: step };
}

// ---------- lag: tick time over the last hour ----------

type Pt = { ms: number; v: number };

function seriesOf(raw: unknown): Pt[] {
  if (!Array.isArray(raw)) return [];
  const out: Pt[] = [];
  for (const p of raw as { t?: unknown; v?: unknown }[]) {
    if (!p || typeof p.t !== 'string' || typeof p.v !== 'number' || !Number.isFinite(p.v)) continue;
    const ms = Date.parse(p.t);
    if (!Number.isNaN(ms)) out.push({ ms, v: p.v });
  }
  return out.sort((a, b) => a.ms - b.ms);
}

/**
 * Fallback when no lag incident carries a time: the latest point whose value is within noise of the lowest point of the
 * tail that rises or holds to the end. Returns undefined for a flat or falling series.
 */
export function climbStart(points: Pt[], noise = 1, minRise = 5): number | undefined {
  if (points.length < 2) return undefined;
  const top = Math.max(...points.map((p) => p.v));
  const plateau = top * 0.9;
  let from = points.length - 1;
  // Walk back while the series rises or holds. A dip of up to 1.5 ms is jitter, but only once it sits on the plateau.
  while (from > 0) {
    const prev = points[from - 1]!.v;
    const cur = points[from]!.v;
    if (prev <= cur || (cur >= plateau && prev <= cur + 1.5)) from--;
    else break;
  }
  const tail = points.slice(from);
  const low = Math.min(...tail.map((p) => p.v));
  if (points[points.length - 1]!.v - low < minRise) return undefined;
  for (let i = tail.length - 1; i >= 0; i--) if (tail[i]!.v <= low + noise) return tail[i]!.ms;
  return undefined;
}

/**
 * When the open lag incident began: the issues peek entry's time (LagIssueBuilder.java:44-45, the incident pinned_at).
 * Pass the incident id to pick that entry; without one the first open entry is used.
 */
export function lagClimbAt(peek: WireIssuesPeek | undefined, incidentId: string | undefined): number | undefined {
  const open = (peek?.lag_issues ?? []).filter((e) => e && e.resolved !== true && Number.isFinite(Date.parse(e.time)));
  const hit = (incidentId ? open.find((e) => e.id === incidentId || e.incident_id === incidentId) : undefined) ?? open[0];
  return hit ? Date.parse(hit.time) : undefined;
}

export type LagBar = { label: string; value: number; tone: 'faint' | 'ink' | 'needs' };
export type LagChart = {
  title: string;
  sub: string;
  aria: string;
  bars: LagBar[];
  budget: number;
  labelEvery: number;
  legend: { label: string; tone: LagBar['tone'] }[];
};

/**
 * Thirteen bars, one per 5 minutes ending at the newest tick sample. Source: /api/samples mspt (the sampler series).
 * Colours: grey before the climb, ink after it, yellow over the budget.
 */
export function lagChart(samples: WireSamples | undefined, climbAtMs: number | undefined, tz?: string, budget = 50): LagChart | undefined {
  const pts = seriesOf(samples?.mspt);
  if (pts.length < 6) return undefined;
  const end = pts[pts.length - 1]!.ms;
  const marks: { ms: number; v: number }[] = [];
  for (let k = 0; k < 13; k++) {
    const target = end - (12 - k) * 5 * MIN;
    let best: Pt | undefined;
    for (const p of pts) if (!best || Math.abs(p.ms - target) < Math.abs(best.ms - target)) best = p;
    if (best && Math.abs(best.ms - target) <= 2.5 * MIN) marks.push({ ms: target, v: Math.round(best.v) });
  }
  if (marks.length < 6) return undefined;
  const climb = climbAtMs ?? climbStart(marks.map((m) => ({ ms: m.ms, v: m.v })));
  const bars: LagBar[] = marks.map((m) => ({
    label: clockText(m.ms, tz),
    value: m.v,
    tone: m.v > budget ? 'needs' : climb !== undefined && m.ms < climb ? 'faint' : 'ink',
  }));
  const at = climb !== undefined ? clockText(climb, tz) : undefined;
  const lead = `Tick time every 5 minutes from ${bars[0]!.label} to ${bars[bars.length - 1]!.label}, in ms: ${bars.map((b) => b.value).join(', ')}. The budget is ${budget} ms.`;
  return {
    title: 'Tick time over the last hour, ms',
    sub: at ? `Steady until ${at}, then climbing` : 'No clear climb in the last hour',
    aria: at ? `${lead} It started climbing at ${at}.` : lead,
    bars,
    budget,
    labelEvery: 3,
    legend: [
      ...(at ? [{ label: 'Before the pile', tone: 'faint' as const }, { label: `Since ${at}`, tone: 'ink' as const }] : []),
      { label: `Over the ${budget} ms budget`, tone: 'needs' as const },
    ],
  };
}

// ---------- crash: ran, down, running again ----------

/** The first server start after the crash. Source: activity events type server_start (LogScanner.java:485-493, written at the Done line). */
export function restartAfter(events: WireActivity['events'] | undefined, crashMs: number): number | undefined {
  let best: number | undefined;
  for (const e of events ?? []) {
    if (!e || e.type !== 'server_start') continue;
    const t = Date.parse(e.time);
    if (Number.isFinite(t) && t > crashMs && (best === undefined || t < best)) best = t;
  }
  return best;
}

export type Timeline = {
  title: string;
  sub: string;
  aria: string;
  parts: { minutes: number; tone: 'faint' | 'serious' }[];
  ticks: string[];
  legend: { label: string; tone: 'faint' | 'serious' }[];
};

/** A crash older than this gets no timeline. */
export const CRASH_TIMELINE_MS = 24 * 3600_000;

/** "From 25 Nov, not reviewed yet" for a crash that is not from the last day; undefined for a recent one. */
export function oldCrashMeta(whenMs: number, nowMs: number, tz?: string): string | undefined {
  if (!Number.isFinite(whenMs) || nowMs - whenMs <= CRASH_TIMELINE_MS) return undefined;
  return `From ${dayMonth(whenMs, tz)}, not reviewed yet`;
}

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/**
 * Half hour window around the stop. crashMs is the crash report time (IssueListBuilder.java:372-381) or, for a freeze, the
 * time the watchdog saw it. freezeMs is the single long tick (watchdog_tick_ms). No restartMs means still down.
 */
export function crashTimeline(i: { crashMs: number; restartMs?: number; freezeMs?: number; tz?: string; nowMs?: number }): Timeline | undefined {
  const { crashMs, restartMs, freezeMs, tz, nowMs } = i;
  if (!Number.isFinite(crashMs)) return undefined;
  // Only a crash from the last day gets a ran/down/restart bar. An older one is just a report that was never read.
  if (nowMs !== undefined && nowMs - crashMs > CRASH_TIMELINE_MS) return undefined;
  if (restartMs !== undefined && (!Number.isFinite(restartMs) || restartMs < crashMs)) return undefined;
  const start = floorHalfHour(crashMs, tz);
  const reach = restartMs ?? crashMs + 15 * MIN;
  const end = ceilHalfHour(reach, tz) === reach ? reach + 30 * MIN : ceilHalfHour(reach, tz);
  const frozen = freezeMs !== undefined && freezeMs > 0;
  const what = frozen ? 'freeze' : 'crash';
  const c = clockText(crashMs, tz);
  const day = shortDate(crashMs, tz);
  const title = `${day}, ${clockText(start, tz)} to ${clockText(end, tz)}`;
  const back = restartMs !== undefined ? clockText(restartMs, tz) : '';
  const secs = frozen ? Math.round(freezeMs! / 1000) : 0;
  if (restartMs === undefined) {
    return {
      title,
      sub: `Down since ${c}, no restart yet`,
      aria: frozen
        ? `The server froze on one tick for ${secs} seconds at ${c} and has not come back yet.`
        : `The server ran until the ${what} at ${c} and has not come back yet.`,
      parts: [{ minutes: (crashMs - start) / MIN, tone: 'faint' }, { minutes: (end - crashMs) / MIN, tone: 'serious' }],
      ticks: [clockText(start, tz), c, clockText(end, tz)],
      legend: [{ label: 'Running', tone: 'faint' }, { label: `Down after the ${what}`, tone: 'serious' }],
    };
  }
  const down = Math.max(1, Math.round((restartMs - crashMs) / MIN));
  return {
    title,
    sub: frozen
      ? `Frozen for ${secs} seconds, down for ${plural(down, 'minute', 'minutes')}, until the restart at ${back}`
      : `Down for ${plural(down, 'minute', 'minutes')}, until the restart at ${back}`,
    aria: frozen
      ? `The server froze on one tick for ${secs} seconds at ${c}, stopped itself and was running again at ${back}.`
      : `The server ran until the crash at ${c}, was down for ${plural(down, 'minute', 'minutes')} and was running again at ${back}.`,
    parts: [
      { minutes: (crashMs - start) / MIN, tone: 'faint' },
      { minutes: (restartMs - crashMs) / MIN, tone: 'serious' },
      { minutes: (end - restartMs) / MIN, tone: 'faint' },
    ],
    ticks: [clockText(start, tz), c, back, clockText(end, tz)],
    legend: [{ label: 'Running', tone: 'faint' }, { label: `Down after the ${what}`, tone: 'serious' }],
  };
}

// ---------- join: mods that did not match ----------

type JoinEntry = NonNullable<WireOpsCache['join_clinic']>['entries'][number];
export type JoinRow = { name: string; server: string; theirs: string };

/**
 * Wrong versions then missing mods of one join clinic entry. wrong_version rows are {mod_id, server_version, client_version}
 * (JoinClinicAnalyzer.java:229-245); missing rows are {mod_id, server_version, display_name} (:249-253).
 */
export function joinRows(entry: JoinEntry | undefined, names: Map<string, string>): JoinRow[] {
  if (!entry) return [];
  const rows: JoinRow[] = [];
  for (const w of (entry.wrong_version ?? []) as { mod_id?: string; server_version?: string; client_version?: string }[]) {
    if (!w?.mod_id) continue;
    rows.push({
      name: names.get(w.mod_id) ?? w.mod_id,
      server: w.server_version ? `Server ${w.server_version}` : '',
      theirs: w.client_version ? `Theirs ${w.client_version}` : '',
    });
  }
  for (const m of entry.missing ?? []) {
    rows.push({
      name: m.display_name || names.get(m.mod_id) || m.mod_id,
      server: m.server_version ? `Server ${m.server_version}` : '',
      theirs: 'Theirs missing',
    });
  }
  return rows;
}

export const joinSub = (n: number): string => plural(n, 'mod', 'mods');

// ---------- client-only jars and host memory (split bars) ----------

export type BarSeg = { label: string; value: number; tone: 'faint' | 'needs' | 'ink' | 'heap' | 'other' | 'free' };
export type SplitBar = { title: string; sub: string; aria: string; segments: BarSeg[]; unit: string };

type ClientSummary = { detected?: number; likely_removable_count?: number; test_remove_count?: number };

/**
 * Source: modrinth_scan.client_only_mods_summary (ModSideScorer.java:232-234; likely_removable is "sure", test_remove is
 * "check first") and mods_inventory.jar_count (ModForensicsCollector.java:94).
 */
export function clientBar(summary: ClientSummary | undefined, jarCount: number | undefined): SplitBar | undefined {
  const detected = summary?.detected;
  if (!summary || !detected || detected <= 0 || !jarCount || jarCount < detected) return undefined;
  const sure = summary.likely_removable_count ?? 0;
  const check = summary.test_remove_count ?? 0;
  const server = jarCount - detected;
  const segments: BarSeg[] = [
    { label: 'Server mods', value: server, tone: 'faint' },
    { label: 'Client-only, sure', value: sure, tone: 'needs' },
    { label: 'Client-only, check first', value: check, tone: 'ink' },
  ];
  return {
    title: `mods/, ${jarCount} jars`,
    sub: `${detected} of them only work on a player’s client`,
    aria: `${jarCount} jars in mods/: ${server} server mods, ${sure} client-only for sure, ${check} to check first`,
    segments,
    unit: '',
  };
}

const r2 = (n: number) => Math.round(n * 100) / 100;

/**
 * Source: /api/live latest mem_total_gb and mem_used_gb (CgroupProbe.java:47-50), mem_available_gb
 * (HostMetricsCollector.java:339), java_rss_gb (:392), heap_mb.max.
 */
export function hostMemory(latest: WireLive['latest'] | undefined): SplitBar | undefined {
  const total = latest?.mem_total_gb;
  const java = latest?.java_rss_gb;
  const free = latest?.mem_available_gb;
  if (![total, java, free].every((n) => typeof n === 'number' && Number.isFinite(n)) || total! <= 0) return undefined;
  const used = typeof latest?.mem_used_gb === 'number' ? latest.mem_used_gb : total! - free!;
  const other = Math.max(0, r2(used - java!));
  const heapGb = typeof latest?.heap_mb?.max === 'number' ? latest.heap_mb.max / 1024 : undefined;
  const segments: BarSeg[] = [
    { label: 'Java', value: java!, tone: 'heap' },
    { label: 'Other', value: other, tone: 'other' },
    { label: 'Free', value: free!, tone: 'free' },
  ];
  return {
    title: `Host memory, ${fmtNum(total!)} GB`,
    sub: heapGb !== undefined ? `The heap limit is ${fmtNum(heapGb)} GB` : '',
    aria: `Host memory ${fmtNum(total!)} GB: Java uses ${fmtNum(java!)} GB, other programs ${fmtNum(other)} GB and ${fmtNum(free!)} GB is free`,
    segments,
    unit: 'GB',
  };
}

export { ariaSegments };

// ---------- History ----------

export type HistoryItem = {
  key: string;
  kindId: string;
  kindLabel: string;
  title: string;
  foundBy: string;
  /** When it was found or last seen. Missing for a row the server gave no time for. */
  atMs?: number;
  state: 'needs' | 'worth' | 'reviewed';
  /** A lag issue that is still going shows "now". */
  live?: boolean;
  /** Extra words the search box looks in. */
  text?: string;
};

export type HistoryFilters = {
  range: 7 | 30 | 90;
  kind: string;
  status: 'all' | 'open' | 'reviewed';
  query: string;
  sort: 'new' | 'old' | 'kind';
  nowMs: number;
  tz?: string;
  /** Clock time of the last check, for the quiet-range line. */
  checkedAt?: string | null;
};

export type DaySeg = { tone: 'needs' | 'ink' | 'dim'; name: string };
export type HistoryDay = { key: string; lab: string; today: boolean; segs: DaySeg[] };
export type HistoryRow = HistoryItem & { stateLabel: string; lastText: string };

export type HistoryModel = {
  headline: string;
  subline: string;
  days: HistoryDay[];
  chartAria: string;
  kinds: { id: string; label: string; n: number }[];
  listed: HistoryRow[];
  listFoot: string;
  emptyText: string;
  hasFilters: boolean;
  older: number;
};

const STATE_LABEL: Record<HistoryItem['state'], string> = { needs: 'Needs you', worth: 'Worth knowing', reviewed: '' };

export function historyView(items: HistoryItem[], f: HistoryFilters): HistoryModel {
  const { range, nowMs, tz } = f;
  const since = nowMs - range * DAY;
  const ranged = items.filter((x) => x.atMs === undefined || x.atMs >= since);
  const older = items.length - ranged.length;
  const reviewed = ranged.filter((x) => x.state === 'reviewed').length;
  const open = ranged.length - reviewed;
  const dated = ranged.filter((x): x is HistoryItem & { atMs: number } => x.atMs !== undefined);
  const newest = dated.reduce<number | undefined>((m, x) => (m === undefined || x.atMs > m ? x.atMs : m), undefined);
  const headline = ranged.length ? plural(ranged.length, 'issue', 'issues') + `, ${reviewed} reviewed` : 'No issues';
  const subline = ranged.length
    ? `In the last ${range} days. ${open ? `${open} still open, listed above. ` : 'None still open. '}${newest !== undefined ? `Newest ${nearText(newest, nowMs, tz)}.` : ''}`.trim()
    : `In the last ${range} days.`;

  const days: HistoryDay[] = [];
  for (let i = 0; i < range; i++) {
    const ms = nowMs - (range - 1 - i) * DAY;
    const today = i === range - 1;
    const dom = dayMonth(ms, tz).split(' ');
    const weekday = zoned(ms, tz, 'en-GB', { weekday: 'short' });
    const num = String(Number(dom[0]));
    const lab = range === 7 ? weekday : range === 30 ? (weekday === 'Mon' || today ? num : '') : (Number(dom[0]) === 1 ? dom[1]! : today ? num : '');
    const key = dayKey(ms, tz);
    days.push({
      key,
      lab,
      today,
      segs: dated
        .filter((x) => dayKey(x.atMs, tz) === key)
        .map((x) => ({
          tone: f.kind !== 'all' && x.kindId !== f.kind ? ('dim' as const) : x.state === 'needs' ? ('needs' as const) : ('ink' as const),
          name: x.kindLabel,
        })),
    });
  }
  const chartAria = dated.length
    ? `Issues found in the last ${range} days: ${[...dated].sort((a, b) => a.atMs - b.atMs).map((x) => `${shortDate(x.atMs, tz)} ${x.kindLabel.toLowerCase()}`).join(', ')}.`
    : `No issues in the last ${range} days.`;

  const kindCount = new Map<string, { label: string; n: number }>();
  for (const x of ranged) kindCount.set(x.kindId, { label: x.kindLabel, n: (kindCount.get(x.kindId)?.n ?? 0) + 1 });
  const order = [...BOARD_KINDS.map((k) => k.id), ...[...kindCount.keys()].filter((k) => !BOARD_KINDS.some((b) => b.id === k))];
  const kinds = [
    { id: 'all', label: 'All', n: ranged.length },
    ...order
      .filter((id) => kindCount.has(id) || f.kind === id)
      .map((id) => ({ id, label: kindCount.get(id)?.label ?? BOARD_KINDS.find((k) => k.id === id)?.label ?? id, n: kindCount.get(id)?.n ?? 0 })),
  ];

  const q = f.query.trim().toLowerCase();
  const matches = (x: HistoryItem) => !q || `${x.title} ${x.foundBy} ${x.kindLabel} ${x.text ?? ''}`.toLowerCase().includes(q);
  const atOf = (x: HistoryItem) => (x.live ? nowMs : x.atMs);
  const cmpTime = (dir: 1 | -1) => (a: HistoryItem, b: HistoryItem) => {
    const ta = atOf(a);
    const tb = atOf(b);
    if (ta === undefined || tb === undefined) return ta === tb ? 0 : ta === undefined ? 1 : -1;
    return (ta - tb) * dir;
  };
  const rank = (x: HistoryItem) => {
    const i = order.indexOf(x.kindId);
    return i < 0 ? order.length : i;
  };
  const listed = ranged
    .filter((x) => matches(x) && (f.status === 'all' || (f.status === 'open' ? x.state !== 'reviewed' : x.state === 'reviewed')) && (f.kind === 'all' || x.kindId === f.kind))
    .sort(f.sort === 'old' ? cmpTime(1) : f.sort === 'kind' ? (a, b) => rank(a) - rank(b) || cmpTime(-1)(a, b) : cmpTime(-1))
    .map<HistoryRow>((x) => ({
      ...x,
      stateLabel: STATE_LABEL[x.state],
      lastText: x.live ? 'now' : x.atMs !== undefined ? dayMonth(x.atMs, tz) : '',
    }));
  const hasFilters = q !== '' || f.kind !== 'all' || f.status !== 'all';
  return {
    headline,
    subline,
    days,
    chartAria,
    kinds,
    listed,
    listFoot: `Showing ${listed.length} of ${plural(ranged.length, 'issue', 'issues')}${older > 0 ? `. ${older} older, pick 90 days to see them.` : '.'}`,
    emptyText: emptyHistoryText('issue', { range, filtered: hasFilters, checkedAt: f.checkedAt }),
    hasFilters,
    older,
  };
}

/**
 * True when an issue key is the client-only mod finding. Real servers send CLIENT_ON_SERVER:<mod>
 * (IssueKeys.java:80, IssueIdMoves.java:265), with "issue:" in front on the open list, and the boot
 * scan sends BOOT_WARN:client_on_server (IssueListBuilder.bootRows, one row per kind). The preview uses client_only.
 */
export function isClientOnlyKey(key: string): boolean {
  return /client[_-]?(only|on[_-]?server)/i.test(key);
}

/**
 * The tag and time on one "Needs you" row of the Overview, in the board's words: Lag, Join, Crash, a
 * clock time for today ("21:12 today") or a short date, and "now" for a lag row (the queue only holds open ones).
 */
export function needsRowWords(
  c: { kind: string; key: string; source: string; issueId?: string; when?: string },
  nowMs: number,
  tz?: string,
): { tag: string; when: string } {
  const k = boardKindOf({ kind: c.kind, key: c.key, source: c.source, issueId: c.issueId });
  const ms = c.when ? Date.parse(c.when) : NaN;
  if (c.kind === 'lag') return { tag: k.label, when: 'now' };
  return { tag: k.label, when: Number.isFinite(ms) ? nearText(ms, nowMs, tz) : 'Recently' };
}
