import type { WireSamples } from '../../api/wire.gen';
import { emptyHistoryText } from '../../kit/pageState';
import { filterCrashHistory } from './view';
import type { CrashCardTag, CrashGroupCard, CrashKind, CrashSort } from './view';

/*
 * Pure view helpers for the board visuals on the Crashes page
 * (DeskCrashes.dc.html, DeskCrashesMany.dc.html).
 *
 * Data sources, nothing else:
 *  - /api/crashes members: time, title, watchdog_tick_ms, acknowledged
 *    (CrashFingerprintGrouper.java Member.toJson, :561)
 *  - /api/activity events of type server_start for "back up" times. The writer
 *    is LogScanner.java:485-497, which stamps server_start at the Done line.
 *    ReportRoutes.java:465-531 (handleActivity) serves them.
 *  - /api/samples mem_total_gb, mem_used_gb, mem_available_gb for host memory.
 * Heap-raised config changes and the start-failure phase have no server field.
 */

const MIN = 60_000;
const DAY = 86_400_000;
const BACK_CAP_MS = DAY;

export type ActivityEventLite = { time: string; type: string };

export const startPathWaits =
  'NEEDS DATA: the server sends no field for the phase a failed start stopped at, so the phase path is not drawn.';

type Parts = { y: number; m: number; d: number; h: number; mi: number; s: number; wd: string; mon: string };

const fmtCache = new Map<string, Intl.DateTimeFormat>();
function fmt(tz: string): Intl.DateTimeFormat {
  let f = fmtCache.get(tz);
  if (!f) {
    const opts: Intl.DateTimeFormatOptions = {
      timeZone: tz,
      weekday: 'short',
      day: 'numeric',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hourCycle: 'h23',
    };
    try {
      f = new Intl.DateTimeFormat('en-GB', opts);
    } catch {
      f = new Intl.DateTimeFormat('en-GB', { ...opts, timeZone: 'UTC' });
    }
    fmtCache.set(tz, f);
  }
  return f;
}

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

function partsOf(ms: number, tz: string): Parts {
  const out: Record<string, string> = {};
  for (const p of fmt(tz).formatToParts(new Date(ms))) out[p.type] = p.value;
  const mon = out.month ?? 'Jan';
  return {
    y: Number(out.year),
    m: Math.max(0, MONTHS.indexOf(mon.slice(0, 3))) + 1,
    d: Number(out.day),
    h: Number(out.hour) % 24,
    mi: Number(out.minute),
    s: Number(out.second),
    wd: out.weekday ?? '',
    mon: MONTHS[Math.max(0, MONTHS.indexOf(mon.slice(0, 3)))]!,
  };
}

const two = (n: number): string => String(n).padStart(2, '0');

export function dayShort(ms: number, tz: string): string {
  const p = partsOf(ms, tz);
  return `${p.wd} ${p.d} ${p.mon}`;
}
export function clockOf(ms: number, tz: string): string {
  const p = partsOf(ms, tz);
  return `${two(p.h)}:${two(p.mi)}`;
}
export function dayLong(ms: number, tz: string): string {
  return `${dayShort(ms, tz)} ${clockOf(ms, tz)}`;
}
function monthDay(ms: number, tz: string): string {
  const p = partsOf(ms, tz);
  return `${p.d} ${p.mon}`;
}
function dayKey(ms: number, tz: string): string {
  const p = partsOf(ms, tz);
  return `${p.y}-${two(p.m)}-${two(p.d)}`;
}
function startOfDay(ms: number, tz: string): number {
  const p = partsOf(ms, tz);
  return ms - ((p.h * 60 + p.mi) * 60 + p.s) * 1000 - (ms % 1000 + 1000) % 1000;
}
function floorMinute(ms: number): number {
  return Math.floor(ms / MIN) * MIN;
}
function floor30(ms: number, tz: string): number {
  const p = partsOf(ms, tz);
  return floorMinute(ms) - (p.mi % 30) * MIN;
}

const plural = (n: number, one: string, many: string): string => `${n} ${n === 1 ? one : many}`;

function downWords(min: number): string {
  if (min < 60) return plural(min, 'minute', 'minutes');
  const h = Math.floor(min / 60);
  const r = min % 60;
  const hours = plural(h, 'hour', 'hours');
  return r === 0 ? hours : `${hours} ${plural(r, 'minute', 'minutes')}`;
}

const NUMBER_WORDS = ['zero', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine', 'ten'];
const numWord = (n: number): string => NUMBER_WORDS[n] ?? String(n);

/** First server_start after the crash, within a day. Undefined when none is on record. */
export function backAfter(
  events: ReadonlyArray<ActivityEventLite>,
  crashMs: number,
  cap: number = BACK_CAP_MS,
): number | undefined {
  let best: number | undefined;
  for (const e of events) {
    if (e.type !== 'server_start') continue;
    const t = Date.parse(e.time);
    if (!Number.isFinite(t) || t <= crashMs || t > crashMs + cap) continue;
    if (best === undefined || t < best) best = t;
  }
  return best;
}

export type TimelinePart = { minutes: number; label: string; tone: string };
export type TimelineLegend = { label: string; tone: string };
export type Timeline = {
  title: string;
  sub: string;
  aria: string;
  parts: TimelinePart[];
  endLabel: string;
  legend: TimelineLegend[];
  downMin: number;
};

const RUN = 'ch-players';
const DOWN = 'serious-fill';
const FROZEN = 'needs-fill';

export function crashTimeline(args: {
  crashMs: number;
  backMs?: number;
  watchdogMs?: number;
  tz: string;
}): Timeline | undefined {
  const { crashMs, backMs, watchdogMs, tz } = args;
  if (backMs === undefined || !(backMs > crashMs)) return undefined;
  const start = floor30(crashMs, tz);
  const end = floor30(backMs, tz) + 30 * MIN;
  const crashMin = floorMinute(crashMs);
  const backMin = floorMinute(backMs);
  const down = Math.round((backMin - crashMin) / MIN);
  if (down <= 0) return undefined;
  const at = (ms: number): string => clockOf(ms, tz);
  const title = `${dayShort(start, tz)}, ${at(start)} to ${at(end)}`;
  const freezeSec = watchdogMs && watchdogMs > 0 ? Math.round(watchdogMs / 1000) : 0;
  const parts: TimelinePart[] = [];
  const push = (p: TimelinePart): void => {
    if (p.minutes > 0) parts.push(p);
  };
  let sub: string;
  let aria: string;
  let legend: TimelineLegend[];
  if (freezeSec > 0) {
    const frozenMin = Math.max(1, Math.ceil(freezeSec / 60));
    const ranUntil = crashMin - frozenMin * MIN;
    push({ minutes: Math.round((ranUntil - start) / MIN), label: at(start), tone: RUN });
    push({ minutes: frozenMin, label: '', tone: FROZEN });
    push({ minutes: down, label: at(crashMin), tone: DOWN });
    push({ minutes: Math.round((end - backMin) / MIN), label: at(backMin), tone: RUN });
    sub = `One tick ran for ${freezeSec} s, then the server was down until ${at(backMin)}`;
    aria = `The server ran until ${at(ranUntil)}, froze on one tick for ${freezeSec} seconds, stopped itself at ${at(crashMin)} and was running again at ${at(backMin)}.`;
    legend = [
      { label: 'Running', tone: RUN },
      { label: `Frozen, one tick of ${freezeSec} s`, tone: FROZEN },
      { label: 'Down', tone: DOWN },
    ];
  } else {
    push({ minutes: Math.round((crashMin - start) / MIN), label: at(start), tone: RUN });
    push({ minutes: down, label: at(crashMin), tone: DOWN });
    push({ minutes: Math.round((end - backMin) / MIN), label: at(backMin), tone: RUN });
    sub = `Down for ${downWords(down)}, back at ${at(backMin)}`;
    aria = `The server ran until the crash at ${at(crashMin)}, was down for ${downWords(down)} and was running again at ${at(backMin)}.`;
    legend = [
      { label: 'Running', tone: RUN },
      { label: 'Down', tone: DOWN },
    ];
  }
  return { title, sub, aria, parts, endLabel: at(end), legend, downMin: down };
}

export type Occ = {
  file: string;
  ms: number;
  title?: string;
  acknowledged: boolean;
  backMs?: number;
  downMin?: number;
  watchdogMs?: number;
};

/** Occurrences with a usable time, newest first, each with its back up time when the activity log has one. */
export function occurrenceList(card: CrashGroupCard, events: ReadonlyArray<ActivityEventLite>): Occ[] {
  const out: Occ[] = [];
  for (const o of card.occurrences) {
    const ms = o.time ? Date.parse(o.time) : Number.NaN;
    if (!Number.isFinite(ms)) continue;
    const backMs = backAfter(events, ms);
    const downMin = backMs === undefined ? undefined : Math.round((floorMinute(backMs) - floorMinute(ms)) / MIN);
    out.push({
      file: o.file,
      ms,
      title: o.title,
      acknowledged: o.acknowledged,
      backMs,
      downMin: downMin !== undefined && downMin > 0 ? downMin : undefined,
      watchdogMs: o.watchdogMs,
    });
  }
  out.sort((a, b) => b.ms - a.ms);
  return out;
}

const TAG_REPEAT_LABEL: Record<CrashCardTag, string> = {
  Memory: 'Out of memory',
  Hang: 'Froze',
  Mod: 'Crashed',
  Killed: 'Killed by host',
  Start: 'Failed to start',
  Crash: 'Crashed',
};

export type RepeatMarker = { pct: number; label: string };
export type RepeatView = {
  title: string;
  sub: string;
  aria: string;
  markers: RepeatMarker[];
  endLabel: string;
  legend: TimelineLegend[];
};

export function repeatView(
  card: CrashGroupCard,
  occ: Occ[],
  now: number,
  tz: string,
): RepeatView | undefined {
  if (occ.length < 2) return undefined;
  const asc = [...occ].sort((a, b) => a.ms - b.ms);
  const first = asc[0]!;
  const last = asc[asc.length - 1]!;
  const start = startOfDay(first.ms, tz);
  const span = Math.max(1, floorMinute(now) - start);
  const lastToday = dayKey(last.ms, tz) === dayKey(now, tz);
  const markers: RepeatMarker[] = asc.map((o) => ({
    pct: Math.round(Math.min(100, Math.max(0, ((floorMinute(o.ms) - start) / span) * 100)) * 100) / 100,
    label: o === last && lastToday ? '' : monthDay(o.ms, tz),
  }));
  const days = Math.round((last.ms - first.ms) / DAY);
  const n = asc.length;
  let sub: string;
  if (days < 1) sub = n === 2 ? 'Twice within a day.' : `${n} times within a day.`;
  else sub = n === 2 ? `Twice in ${numWord(days)} ${days === 1 ? 'day' : 'days'}.` : `${n} times in ${days} days.`;
  const name = (first.title ?? card.title).replace(/[.]+$/, '');
  const listed = lastToday ? asc.slice(0, -1) : asc;
  const when = listed.map((o) => `${dayShort(o.ms, tz)} at ${clockOf(o.ms, tz)}`);
  const joined = when.length > 1 ? `${when.slice(0, -1).join(', ')} and ${when[when.length - 1]}` : (when[0] ?? '');
  let aria = `${name} on ${joined}.`;
  if (lastToday) aria += ` It happened again today at ${clockOf(last.ms, tz)}.`;
  return {
    title: `${dayShort(first.ms, tz)} to now`,
    sub,
    aria,
    markers,
    endLabel: lastToday ? `${clockOf(last.ms, tz)} today` : 'Now',
    legend: [
      { label: 'Running', tone: 'faint' },
      { label: TAG_REPEAT_LABEL[card.tag], tone: DOWN },
    ],
  };
}

export function cameBackNote(card: CrashGroupCard, now: number, tz: string): string | undefined {
  if (!card.cameBack || card.reviewed) return undefined;
  const dated = card.occurrences
    .map((o) => ({ o, ms: o.time ? Date.parse(o.time) : Number.NaN }))
    .filter((x) => Number.isFinite(x.ms))
    .sort((a, b) => b.ms - a.ms);
  const newest = dated.find((x) => !x.o.acknowledged) ?? dated[0];
  const at = card.cameBack.at ? Date.parse(card.cameBack.at) : Number.NaN;
  const reviewed = Number.isFinite(at) ? `on ${dayShort(at, tz)}` : 'earlier';
  const who = card.cameBack.by ? `${card.cameBack.by} marked this reviewed` : 'It was marked reviewed';
  const again = newest
    ? dayKey(newest.ms, tz) === dayKey(now, tz)
      ? `today at ${clockOf(newest.ms, tz)}`
      : `on ${dayShort(newest.ms, tz)} at ${clockOf(newest.ms, tz)}`
    : 'since';
  return `Came back. ${who} ${reviewed}, and it happened again ${again}.`;
}

export type HostMemory = {
  title: string;
  sub: string;
  aria: string;
  segments: { label: string; value: number; tone: string }[];
};

type Series = ReadonlyArray<{ t: string; v: number }> | undefined;

function nearestBefore(series: Series, ms: number): number | undefined {
  if (!series || series.length === 0) return undefined;
  let step = Number.POSITIVE_INFINITY;
  let prev = Number.NaN;
  for (const p of series) {
    const t = Date.parse(p.t);
    if (Number.isFinite(prev) && t > prev) step = Math.min(step, t - prev);
    prev = t;
  }
  const limit = Math.max(10 * MIN, Number.isFinite(step) ? step * 2 : 0);
  let best: { t: number; v: number } | undefined;
  for (const p of series) {
    const t = Date.parse(p.t);
    if (!Number.isFinite(t) || t > ms || ms - t > limit) continue;
    if (!best || t > best.t) best = { t, v: p.v };
  }
  return best?.v;
}

const gb = (n: number): string => (Number.isInteger(n) ? String(n) : n.toFixed(1));

/** Host memory at the crash, from the sample series. Undefined when the series does not reach back that far. */
export function hostMemoryAt(samples: WireSamples | undefined, ms: number, tz: string): HostMemory | undefined {
  if (!samples) return undefined;
  const total = nearestBefore(samples.mem_total_gb, ms);
  const used = nearestBefore(samples.mem_used_gb, ms);
  const left = nearestBefore(samples.mem_available_gb, ms);
  if (total === undefined || used === undefined || left === undefined || total <= 0) return undefined;
  const at = clockOf(ms, tz);
  return {
    title: `Host memory at ${at}, ${gb(total)} GB`,
    sub: `${gb(used)} GB was in use. ${gb(left)} GB was left.`,
    aria: `At ${at} the host had ${gb(total)} GB. ${gb(used)} GB was in use and ${gb(left)} GB was left.`,
    segments: [
      { label: 'In use', value: used, tone: 'ch-heap' },
      { label: 'Left', value: left, tone: 'faint' },
    ],
  };
}

export type HistoryRange = 7 | 30 | 90;
export type DaySeg = 'open' | 'reviewed' | 'dim';
export type HistoryDay = { key: string; label: string; today: boolean; segs: DaySeg[] };
export type HistoryChip = { kind: CrashKind; label: string; n: number };
export type HistoryRow = {
  card: CrashGroupCard;
  fingerprint: string;
  tag: CrashCardTag;
  title: string;
  modLabel: string;
  times: number;
  last: string;
  lastMs: number;
  downMin?: number;
  needsYou: boolean;
  timesList: { when: string; back?: string; file: string }[];
};
export type HistoryView = {
  headline: string;
  subline: string;
  chartAria: string;
  days: HistoryDay[];
  chips: HistoryChip[];
  rows: HistoryRow[];
  listFoot: string;
  emptyText: string;
};

const KIND_ORDER: Exclude<CrashKind, 'all'>[] = ['mod', 'mem', 'hang', 'start', 'host', 'other'];
const KIND_LABEL: Record<Exclude<CrashKind, 'all'>, string> = {
  mod: 'Mod crash',
  mem: 'Out of memory',
  hang: 'Server froze',
  start: 'Failed to start',
  host: 'Killed by host',
  other: 'Other crash',
};
const TAG_KIND: Record<CrashCardTag, Exclude<CrashKind, 'all'>> = {
  Mod: 'mod',
  Memory: 'mem',
  Hang: 'hang',
  Start: 'start',
  Killed: 'host',
  Crash: 'other',
};

export function kindOfTag(tag: CrashCardTag): Exclude<CrashKind, 'all'> {
  return TAG_KIND[tag];
}

export function historyView(args: {
  cards: CrashGroupCard[];
  events: ReadonlyArray<ActivityEventLite>;
  now: number;
  tz: string;
  range: HistoryRange;
  kind: CrashKind;
  mod: string;
  q: string;
  status: 'any' | 'open' | 'reviewed';
  sort: CrashSort;
  /** Clock time of the last check, for the quiet-range line. */
  checkedAt?: string | null;
}): HistoryView {
  const { cards, events, now, tz, range, kind, mod, q, status, sort } = args;
  const todayKey = dayKey(now, tz);
  const startKey = dayKey(now - (range - 1) * DAY, tz);
  const inRange = (ms: number): boolean => {
    const k = dayKey(ms, tz);
    return k >= startKey && k <= todayKey;
  };
  const occByCard = new Map<string, Occ[]>();
  for (const c of cards) {
    occByCard.set(c.fingerprint, occurrenceList(c, events).filter((o) => inRange(o.ms)));
  }
  const withOcc = cards.filter((c) => (occByCard.get(c.fingerprint) ?? []).length > 0);
  const causesInRange = withOcc.length;
  const older = cards.length - causesInRange;

  const filtersActive = kind !== 'all' || mod !== 'all' || q.trim() !== '' || status !== 'any';
  const passing = new Set(
    filterCrashHistory(withOcc, { q, kind, mod, status, sort: 'newest' }).map((c) => c.fingerprint),
  );
  const passingNoKind = new Set(
    filterCrashHistory(withOcc, { q, kind: 'all', mod, status, sort: 'newest' }).map((c) => c.fingerprint),
  );

  // chart days
  const days: HistoryDay[] = [];
  const base = partsOf(now, tz);
  for (let i = range - 1; i >= 0; i -= 1) {
    const ms = Date.UTC(base.y, base.m - 1, base.d - i, 12);
    const p = partsOf(ms, 'UTC');
    const key = `${p.y}-${two(p.m)}-${two(p.d)}`;
    const today = i === 0;
    let label = '';
    if (range === 7) label = p.wd;
    else if (today) label = String(p.d);
    else if (range === 30) label = p.wd === 'Mon' ? String(p.d) : '';
    else label = p.d === 1 ? p.mon : '';
    days.push({ key, label, today, segs: [] });
  }
  const dayAt = new Map(days.map((d) => [d.key, d]));

  type Pick = { card: CrashGroupCard; o: Occ };
  const picks: Pick[] = [];
  for (const c of withOcc) {
    for (const o of occByCard.get(c.fingerprint) ?? []) {
      const seg: DaySeg = !passing.has(c.fingerprint) ? 'dim' : o.acknowledged ? 'reviewed' : 'open';
      dayAt.get(dayKey(o.ms, tz))?.segs.push(seg);
      if (passing.has(c.fingerprint)) picks.push({ card: c, o });
    }
  }
  // Open first at the bottom of the stack is the board's order: open on top.
  for (const d of days) {
    const rank: Record<DaySeg, number> = { open: 0, reviewed: 1, dim: 2 };
    d.segs.sort((a, b) => rank[a] - rank[b]);
  }

  const rangeWords = `the last ${range} days`;
  const allInRange: Pick[] = [];
  for (const c of withOcc) for (const o of occByCard.get(c.fingerprint) ?? []) allInRange.push({ card: c, o });
  const ariaItems = allInRange
    .sort((a, b) => a.o.ms - b.o.ms)
    .map((p) => `${dayShort(p.o.ms, tz)} ${KIND_LABEL[TAG_KIND[p.card.tag]].toLowerCase().replace('other crash', 'crash')}`);
  const chartAria = ariaItems.length === 0 ? `No crashes in ${rangeWords}.` : `Crashes in ${rangeWords}: ${ariaItems.join(', ')}.`;

  // chips by occurrence, ignoring the type filter itself
  const chipCount = new Map<Exclude<CrashKind, 'all'>, number>();
  let chipAll = 0;
  for (const c of withOcc) {
    if (!passingNoKind.has(c.fingerprint)) continue;
    const n = (occByCard.get(c.fingerprint) ?? []).length;
    chipAll += n;
    const k = TAG_KIND[c.tag];
    chipCount.set(k, (chipCount.get(k) ?? 0) + n);
  }
  const chips: HistoryChip[] = [{ kind: 'all', label: 'All', n: chipAll }];
  for (const k of KIND_ORDER) {
    const n = chipCount.get(k) ?? 0;
    if (n > 0) chips.push({ kind: k, label: KIND_LABEL[k], n });
  }

  // rows
  const rows: HistoryRow[] = [];
  for (const c of withOcc) {
    if (!passing.has(c.fingerprint)) continue;
    const occ = occByCard.get(c.fingerprint) ?? [];
    const newest = occ[0]!;
    const known = occ.filter((o) => o.downMin !== undefined);
    rows.push({
      card: c,
      fingerprint: c.fingerprint,
      tag: c.tag,
      title: c.title,
      modLabel: c.modLabel,
      times: occ.length,
      last: monthDay(newest.ms, tz),
      lastMs: newest.ms,
      downMin: known.length ? known.reduce((s, o) => s + (o.downMin ?? 0), 0) : undefined,
      needsYou: !c.reviewed,
      timesList: occ.map((o) => ({
        when: dayLong(o.ms, tz),
        back:
          o.backMs !== undefined && o.downMin !== undefined
            ? `Back at ${clockOf(o.backMs, tz)}, ${downWords(o.downMin)} down`
            : undefined,
        file: o.file,
      })),
    });
  }
  if (sort === 'oldest') rows.sort((a, b) => a.lastMs - b.lastMs);
  else if (sort === 'often') rows.sort((a, b) => b.times - a.times || b.lastMs - a.lastMs);
  else if (sort === 'kind') rows.sort((a, b) => a.tag.localeCompare(b.tag) || b.lastMs - a.lastMs);
  else if (sort === 'down') rows.sort((a, b) => (b.downMin ?? 0) - (a.downMin ?? 0) || b.lastMs - a.lastMs);
  else rows.sort((a, b) => b.lastMs - a.lastMs);

  const n = picks.length;
  const causes = rows.length;
  const downTotal = picks.reduce((s, p) => s + (p.o.downMin ?? 0), 0);
  const newestPick = picks.reduce<Pick | undefined>((b, p) => (!b || p.o.ms > b.o.ms ? p : b), undefined);
  const headline = n === 0 ? 'No crashes' : `${plural(n, 'crash', 'crashes')} from ${plural(causes, 'cause', 'causes')}`;
  const subParts = [`In ${rangeWords}.`];
  if (n > 0) {
    if (downTotal > 0) subParts.push(`${plural(downTotal, 'minute', 'minutes')} down in total.`);
    if (newestPick) subParts.push(`Last one ${dayLong(newestPick.o.ms, tz)}.`);
  }
  let listFoot = `Showing ${causes} of ${causesInRange} causes.`;
  if (older > 0 && range !== 90) listFoot += ` ${older} older, pick 90 days to see them.`;
  const emptyText = emptyHistoryText('crash', { range, filtered: filtersActive, checkedAt: args.checkedAt });

  return { headline, subline: subParts.join(' '), chartAria, days, chips, rows, listFoot, emptyText };
}
