import type { WireOpsCache, WirePlayers, WirePlayersWeek } from '../../api/wire.gen';

/**
 * Pure view-model for the Players page (DeskPlayers board).
 *
 * Sources, all read only:
 *  - /api/players: player_directory.players[] name, uuid, online, ping, dimension, playtime_hours, last_seen and
 *    window_stats (PlayersRoutes handlePlayers; wire.gen.ts WirePlayers).
 *  - /api/players/week: players[].sessions[] join, leave, minutes, end_reason (PlayerWeekBuilder; WirePlayersWeek).
 *    Its generated_at is the page's "now", so the numbers and the clock agree.
 *  - /api/ops-cache join_clinic.entries[] (WireOpsCache).
 *  - /api/samples players series, /api/live latest.max_players.
 */

type Dir = WirePlayers['player_directory'];
type DirPlayer = Dir['players'][number];
type Week = WirePlayersWeek;
type WeekPlayer = Week['players'][number];
export type WeekSession = WeekPlayer['sessions'][number];
export type ClinicEntry = NonNullable<WireOpsCache['join_clinic']>['entries'][number];
export type Point = { t: string; v: number };
export type Tone = 'neutral' | 'needs' | 'ink';

export type PlayersInput = {
  dir?: Dir;
  week?: Week;
  clinic?: ClinicEntry[];
  samples?: Point[];
  maxPlayers?: number;
  nowMs: number;
  tz?: string;
};

export const PING_HIGH = 120;
export const PING_SCALE = 200;
export const SESSION_SCALE_MIN = 240;
export const EVENT_LIMIT = 12;
export const RECENT_LIMIT = 6;
export const NO_DATA = 'No data';
export const FOOTER_NOTE = 'WatchTower reads joins and leaves from the log. It does not kick, ban or message players.';

// ---- time, in the dashboard zone ----

const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

const formats = new Map<string, Intl.DateTimeFormat>();

function formatFor(tz: string | undefined): Intl.DateTimeFormat {
  const key = tz ?? '';
  let f = formats.get(key);
  if (!f) {
    const opts: Intl.DateTimeFormatOptions = {
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hourCycle: 'h23',
    };
    try {
      f = new Intl.DateTimeFormat('en-GB', { ...opts, timeZone: tz });
    } catch {
      f = new Intl.DateTimeFormat('en-GB', opts);
    }
    formats.set(key, f);
  }
  return f;
}

type Local = { key: string; h: number; m: number; s: number };

function local(ms: number, tz: string | undefined): Local | null {
  if (!Number.isFinite(ms)) return null;
  const parts = formatFor(tz).formatToParts(ms);
  const get = (type: string) => parts.find((p) => p.type === type)?.value ?? '';
  const y = get('year');
  const mo = get('month');
  const d = get('day');
  if (!y || !mo || !d) return null;
  return { key: `${y}-${mo}-${d}`, h: Number(get('hour')) % 24, m: Number(get('minute')), s: Number(get('second')) };
}

const pad2 = (n: number) => (n < 10 ? `0${n}` : String(n));

function dayKeyOf(ms: number, tz: string | undefined): string {
  return local(ms, tz)?.key ?? '';
}

function clockOf(ms: number, tz: string | undefined): string {
  const l = local(ms, tz);
  return l ? `${pad2(l.h)}:${pad2(l.m)}` : '';
}

function minuteOfDay(ms: number, tz: string | undefined): number {
  const l = local(ms, tz);
  return l ? l.h * 60 + l.m + l.s / 60 : 0;
}

function keyDate(key: string): Date | null {
  const [y, m, d] = key.split('-').map(Number);
  if (!y || !m || !d) return null;
  return new Date(Date.UTC(y, m - 1, d));
}

function addDays(key: string, n: number): string {
  const d = keyDate(key);
  if (!d) return key;
  d.setUTCDate(d.getUTCDate() + n);
  return `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}`;
}

/** "Sun 25" */
function shortDay(key: string): string {
  const d = keyDate(key);
  return d ? `${WEEKDAYS[d.getUTCDay()]} ${d.getUTCDate()}` : '';
}

/** "Wed 28 Oct" */
function longDay(key: string): string {
  const d = keyDate(key);
  return d ? `${WEEKDAYS[d.getUTCDay()]} ${d.getUTCDate()} ${MONTHS[d.getUTCMonth()]}` : '';
}

const parseMs = (iso?: string): number => (iso ? Date.parse(iso) : Number.NaN);

/** "2h 31m". The board writes minutes with two digits and turned-away rows as "0m". */
export function dur(minutes: number): string {
  const total = Math.max(0, Math.round(Number.isFinite(minutes) ? minutes : 0));
  return `${Math.floor(total / 60)}h ${pad2(total % 60)}m`;
}

// ---- small readers ----

export function dimensionName(id?: string): string {
  if (!id) return '';
  const bare = id.includes(':') ? id.slice(id.indexOf(':') + 1) : id;
  if (bare === 'overworld') return 'Overworld';
  if (bare === 'the_nether') return 'Nether';
  if (bare === 'the_end') return 'The End';
  const words = bare.replace(/[_-]+/g, ' ').trim();
  return words ? words.charAt(0).toUpperCase() + words.slice(1) : '';
}

export function median(values: number[]): number | null {
  const v = values.filter((n) => Number.isFinite(n)).sort((a, b) => a - b);
  if (v.length === 0) return null;
  const mid = Math.floor(v.length / 2);
  return v.length % 2 === 1 ? v[mid] : (v[mid - 1] + v[mid]) / 2;
}

export function endTag(reason: string | undefined, stillPlaying: boolean): { label: string; tone: Tone } {
  if (stillPlaying) return { label: 'Still playing', tone: 'ink' };
  switch (reason) {
    case 'timed_out':
      return { label: 'Timed out', tone: 'needs' };
    case 'turned_away':
      return { label: 'Turned away', tone: 'needs' };
    case 'kicked':
      return { label: 'Kicked', tone: 'neutral' };
    default:
      return { label: 'Left', tone: 'neutral' };
  }
}

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

// ---- can't join ----

const KIND_LABEL: Record<string, string> = {
  wrong_version: 'Wrong versions',
  missing_mod: 'Missing mods',
  mismatched_channel: 'Mismatched channels',
  registry: 'Registry mismatch',
};

/** A refusal is tied to a clinic entry only when the entry is this close to the join. */
export const CLINIC_MATCH_MS = 2 * 60000;

const KIND_EVENT_REASON: Record<string, string> = {
  wrong_version: 'Mods do not match',
  missing_mod: 'Mods are missing',
  mismatched_channel: 'Channels do not match',
  registry: 'Registry does not match',
};

export type ModRow = { mod: string; id: string; server: string; theirs: string; flag: string };
export type CantJoinView = {
  tags: { label: string; tone: Tone }[];
  verdict: string;
  when: string;
  rows: ModRow[];
  rest: string;
  message: string;
  step2: string;
  log: string;
};

export function cantJoinView(
  entry: ClinicEntry,
  ctx: { name: string; online: number; turnedAwayToday: number; tz?: string; nowMs?: number },
): CantJoinView {
  const wrong = entry.wrong_version ?? [];
  const missing = entry.missing ?? [];
  const extra = entry.extra ?? [];
  const kind = entry.kind ?? '';

  const tags: CantJoinView['tags'] = [{ label: KIND_LABEL[kind] ?? 'Pack sync mismatch', tone: 'needs' }];
  const conf = (entry.confidence ?? '').toLowerCase();
  if (conf === 'high' || conf === 'medium' || conf === 'low') {
    tags.push({ label: `${conf.charAt(0).toUpperCase()}${conf.slice(1)} confidence`, tone: 'neutral' });
  }

  // vs_known_good: the server's own mods changed since the last good baseline (JoinClinicAnalyzer), so it may be the cause.
  const drifted = entry.vs_known_good === true;
  const drift = drifted ? " The server's mods changed since the last good baseline." : ' The server is fine.';
  let verdict = '';
  if (kind === 'wrong_version' && wrong.length > 0) {
    const n = wrong.length;
    verdict = n === 1 ? 'Their game has a different version of 1 mod.' : `Their game has different versions of ${n} mods.`;
    verdict += drift;
  } else if (kind === 'missing_mod' && missing.length > 0) {
    verdict = `Their game is missing ${plural(missing.length, 'mod', 'mods')} the server needs.${drift}`;
  } else {
    verdict = entry.reason || 'Their game and the server do not agree on the mod set.';
  }

  const attemptMs = parseMs(entry.time);
  const clock = clockOf(attemptMs, ctx.tz);
  let stamp = clock;
  if (clock && ctx.nowMs !== undefined && dayKeyOf(attemptMs, ctx.tz) !== dayKeyOf(ctx.nowMs, ctx.tz)) {
    stamp = `${longDay(dayKeyOf(attemptMs, ctx.tz))}, ${clock}`;
  }
  const lead = kind === 'wrong_version' ? 'Versions are from' : 'This is from';
  let when = `${lead} ${ctx.name}'s last join attempt${stamp ? `, ${stamp}` : ''}.`;
  if (ctx.turnedAwayToday > 0) when += ` Turned away ${plural(ctx.turnedAwayToday, 'time', 'times')} today.`;

  const rows: ModRow[] = [];
  for (const w of wrong) {
    const mod = w.mod_id || 'Unknown mod';
    const server = w.server_version || 'Unknown';
    const theirs = w.client_version || 'Unknown';
    rows.push({ mod, id: '', server, theirs, flag: 'Mismatch' });
  }
  for (const m of missing) {
    const named = m.display_name && m.display_name.trim() ? m.display_name : '';
    const mod = named || m.mod_id || 'Unknown mod';
    const server = m.server_version || 'Unknown';
    rows.push({
      mod,
      id: named && m.mod_id ? m.mod_id : '',
      server,
      theirs: 'None',
      flag: 'Missing',
    });
  }
  for (const x of extra) {
    const mod = x.mod_id || 'Unknown mod';
    rows.push({ mod, id: '', server: 'None', theirs: 'Installed', flag: 'Extra' });
  }

  let rest = '';
  if (missing.length === 0 && extra.length === 0) rest = 'Nothing is missing from their game, and they have nothing extra.';
  else if (extra.length === 0) rest = 'They have nothing extra.';
  else if (missing.length === 0) rest = 'Nothing is missing from their game.';

  let step2 = 'They match the mods and join again.';
  if (kind === 'wrong_version' || kind === 'missing_mod') {
    step2 = drifted
      ? "They match the server's mods and join again. The server's mods changed since the last good baseline, so check the pack pin."
      : "They match the server's mods and join again. Nothing needs to change on the server.";
  }

  return { tags, verdict, when, rows, rest, message: entry.fix_copy ?? '', step2, log: entry.sample_line ?? '' };
}

// ---- the roster ----

export type Tile = { k: string; v: string; note: string };

export type RosterEntry = {
  key: string;
  name: string;
  uuid: string;
  online: boolean;
  ping?: number;
  where: string;
  playtimeHours?: number;
  sortSeen: number;
  seenText: string;
  cant: ClinicEntry | null;
  cantView: CantJoinView | null;
  week?: WeekPlayer;
  sessions: WeekSession[];
  pingText: string;
  pingPct: number;
  pingTone: 'high' | 'mid' | 'low' | 'none';
  playtimeText: string;
  status: string;
  tiles: Tile[];
};

function latestClinic(clinic: ClinicEntry[] | undefined): Map<string, ClinicEntry> {
  const out = new Map<string, ClinicEntry>();
  for (const e of clinic ?? []) {
    if (!e.player) continue;
    const k = e.player.toLowerCase();
    const prev = out.get(k);
    if (!prev || (parseMs(e.time) || 0) >= (parseMs(prev.time) || 0)) out.set(k, e);
  }
  return out;
}

function turnedAwayToday(sessions: WeekSession[], nowMs: number, tz: string | undefined): number {
  const today = dayKeyOf(nowMs, tz);
  return sessions.filter((s) => s.end_reason === 'turned_away' && dayKeyOf(parseMs(s.join), tz) === today).length;
}

function seenLabel(ms: number, nowMs: number, tz: string | undefined, bare = false): string {
  if (!Number.isFinite(ms)) return 'Unknown';
  const k = dayKeyOf(ms, tz);
  if (k === dayKeyOf(nowMs, tz)) return bare ? clockOf(ms, tz) : `${clockOf(ms, tz)} today`;
  return longDay(k) || 'Unknown';
}

function inDimension(where: string): string {
  if (!where) return '';
  return where === 'Overworld' || where === 'Nether' ? `in the ${where}` : `in ${where}`;
}

function buildTiles(
  e: { online: boolean; sessions: WeekSession[]; week?: WeekPlayer; playtimeText: string; ping?: number },
  nowMs: number,
  tz: string | undefined,
): Tile[] {
  const played = e.sessions.filter((s) => s.end_reason !== 'turned_away');
  let first: Tile;
  if (e.online) {
    const open = played.find((s) => !s.leave);
    const j = parseMs(open?.join);
    first = Number.isFinite(j)
      ? { k: 'This session', v: dur((nowMs - j) / 60000), note: 'and counting' }
      : { k: 'This session', v: 'Not known', note: 'no open visit in the week data' };
  } else {
    const closed = played
      .filter((s) => s.leave)
      .sort((a, b) => (parseMs(b.leave) || 0) - (parseMs(a.leave) || 0));
    const last = closed[0];
    if (last) {
      const k = dayKeyOf(parseMs(last.leave), tz);
      first = { k: 'Last session', v: dur(last.minutes), note: k === dayKeyOf(nowMs, tz) ? 'today' : shortDay(k) };
    } else {
      first = { k: 'Last session', v: dur(0), note: 'none this week' };
    }
  }
  const totalMin = Number.isFinite(e.week?.total_minutes) ? (e.week as WeekPlayer).total_minutes : played.reduce((t, s) => t + (s.minutes || 0), 0);
  return [
    first,
    { k: 'Last 7 days', v: dur(totalMin), note: plural(played.length, 'session', 'sessions') },
    {
      k: 'Playtime',
      v: e.playtimeText,
      note: e.online ? (Number.isFinite(e.ping) ? `ping ${e.ping} ms now` : '') : 'played in total',
    },
  ];
}

export function buildRoster(i: { dir?: Dir; week?: Week; clinic?: ClinicEntry[]; nowMs: number; tz?: string }): RosterEntry[] {
  const { dir, week, clinic, nowMs, tz } = i;
  const clinicBy = latestClinic(clinic);
  const weekPlayers = week?.players ?? [];
  const byUuid = new Map<string, WeekPlayer>();
  const byName = new Map<string, WeekPlayer>();
  for (const w of weekPlayers) {
    if (w.uuid) byUuid.set(w.uuid, w);
    byName.set(w.name.toLowerCase(), w);
  }
  const used = new Set<WeekPlayer>();
  const sources: { d?: DirPlayer; w?: WeekPlayer; name: string }[] = [];

  for (const d of dir?.players ?? []) {
    const w = byUuid.get(d.uuid) ?? byName.get(d.name.toLowerCase());
    if (week && !w && !d.online && !clinicBy.has(d.name.toLowerCase())) continue;
    if (w) used.add(w);
    sources.push({ d, w, name: d.name });
  }
  for (const w of weekPlayers) {
    if (!used.has(w)) sources.push({ w, name: w.name });
  }
  const have = new Set(sources.map((s) => s.name.toLowerCase()));
  for (const [k, e] of clinicBy) {
    if (!have.has(k)) sources.push({ name: e.player });
  }

  const onlineCount = sources.filter((s) => (s.d?.online ?? s.w?.online ?? false)).length;

  return sources.map(({ d, w, name }) => {
    const online = d?.online ?? w?.online ?? false;
    const sessions = w?.sessions ?? [];
    const rawUuid = d?.uuid && !d.uuid.startsWith('online:') ? d.uuid : (w?.uuid ?? d?.uuid ?? name);
    const entry = clinicBy.get(name.toLowerCase());
    const attemptMs = parseMs(entry?.time);
    const joinedAfter = sessions.some((s) => s.end_reason !== 'turned_away' && (parseMs(s.join) || 0) > attemptMs);
    const cant = entry && !online && !joinedAfter ? entry : null;

    let seenMs = online ? Number.NaN : parseMs(d?.last_seen ?? w?.last_seen);
    if (cant && Number.isFinite(attemptMs) && !(seenMs > attemptMs)) seenMs = attemptMs;
    const seenText = online ? 'On now' : seenLabel(seenMs, nowMs, tz, Boolean(cant));

    const where = online ? dimensionName(d?.dimension) : '';
    const ping = online && Number.isFinite(d?.ping) ? (d?.ping as number) : undefined;
    const hours = Number.isFinite(d?.playtime_hours) ? (d?.playtime_hours as number) : undefined;
    const playtimeText = hours === undefined ? NO_DATA : `${Math.round(hours)}h`;
    const high = ping !== undefined && ping > PING_HIGH;

    let status: string;
    if (online) {
      const open = sessions.find((s) => !s.leave && s.end_reason !== 'turned_away');
      const j = parseMs(open?.join);
      const since = Number.isFinite(j) ? `, since ${clockOf(j, tz)}` : '';
      const where2 = inDimension(where);
      status = `On now${where2 ? ` ${where2}` : ''}${since}`;
    } else if (cant) {
      status = `Tried to join at ${clockOf(attemptMs, tz)} and was turned away`;
    } else {
      status = `Last seen ${seenText}`;
    }

    const base = { online, sessions, week: w, playtimeText, ping };
    return {
      key: rawUuid || name,
      name,
      uuid: rawUuid,
      online,
      ping,
      where,
      playtimeHours: hours,
      sortSeen: online ? Number.MAX_SAFE_INTEGER : Number.isFinite(seenMs) ? seenMs : 0,
      seenText,
      cant,
      cantView: cant
        ? cantJoinView(cant, { name, online: onlineCount, turnedAwayToday: turnedAwayToday(sessions, nowMs, tz), tz, nowMs })
        : null,
      week: w,
      sessions,
      pingText: ping === undefined ? '' : `${ping} ms${high ? ', high' : ''}`,
      pingPct: ping === undefined ? 0 : Math.max(0, Math.min(100, Math.round((ping / PING_SCALE) * 100))),
      pingTone: ping === undefined ? 'none' : high ? 'high' : ping >= 80 ? 'mid' : 'low',
      playtimeText,
      status,
      tiles: buildTiles(base, nowMs, tz),
    };
  });
}

export type Filter = 'on' | 'all' | 'cant';
export type Sort = 'seen' | 'name' | 'play' | 'ping';

export function filterCounts(roster: RosterEntry[]): Record<Filter, number> {
  return { on: roster.filter((r) => r.online).length, all: roster.length, cant: roster.filter((r) => r.cant).length };
}

export function applyRoster(roster: RosterEntry[], o: { filter: Filter; query: string; sort: Sort }): RosterEntry[] {
  const q = o.query.trim().toLowerCase();
  const keep = (r: RosterEntry) => (o.filter === 'on' ? r.online : o.filter === 'cant' ? Boolean(r.cant) : true);
  const byName = (a: RosterEntry, b: RosterEntry) => {
    const x = a.name.toLowerCase();
    const y = b.name.toLowerCase();
    return x < y ? -1 : x > y ? 1 : 0;
  };
  const cmp: Record<Sort, (a: RosterEntry, b: RosterEntry) => number> = {
    seen: (a, b) => b.sortSeen - a.sortSeen || byName(a, b),
    name: byName,
    play: (a, b) => (b.playtimeHours ?? -1) - (a.playtimeHours ?? -1) || byName(a, b),
    ping: (a, b) => (b.ping ?? -1) - (a.ping ?? -1) || byName(a, b),
  };
  return roster
    .filter((r) => keep(r) && (!q || `${r.name} ${r.uuid}`.toLowerCase().includes(q)))
    .sort(cmp[o.sort]);
}

export function pingStats(roster: RosterEntry[]): { median: number | null; over: number; sampled: number } {
  const pings = roster.filter((r) => r.online && r.ping !== undefined).map((r) => r.ping as number);
  return { median: median(pings), over: pings.filter((p) => p > PING_HIGH).length, sampled: pings.length };
}

// ---- hourly bars ----

export type HourBar = { hour: number; value: number | null; pct: number; now: boolean; label: string };

export function hourlyBars(points: Point[] | undefined, nowMs: number, tz?: string): { bars: HourBar[]; nowHour: number; max: number; aria: string } {
  const today = dayKeyOf(nowMs, tz);
  const nowHour = local(nowMs, tz)?.h ?? 0;
  const values: (number | null)[] = Array.from({ length: 24 }, () => null);
  for (const p of points ?? []) {
    const ms = parseMs(p.t);
    const l = local(ms, tz);
    if (!l || l.key !== today || !Number.isFinite(p.v)) continue;
    const prev = values[l.h];
    values[l.h] = prev === null || p.v > prev ? p.v : prev;
  }
  const max = Math.max(1, ...values.map((v) => v ?? 0));
  const bars = values.map((value, hour) => ({
    hour,
    value,
    pct: value === null ? 0 : Math.round((value / max) * 100),
    now: hour === nowHour,
    label: hour === nowHour ? 'now' : hour % 3 === 0 ? pad2(hour) : '',
  }));
  const seen = values.filter((v): v is number => v !== null);
  const aria =
    seen.length === 0
      ? 'No hourly player counts yet today.'
      : `Players online by hour today, from 00:00 to ${pad2(nowHour)}:00: ${values
          .slice(0, nowHour + 1)
          .map((v) => (v === null ? 'no data' : String(v)))
          .join(', ')}. The peak was ${Math.max(...seen)}.`;
  return { bars, nowHour, max, aria };
}

// ---- the 7 day timeline ----

export type TimelineBlock = { startMin: number; endMin: number; kind: 'played' | 'live' | 'timeout' | 'kicked' };
export type TimelineDay = { key: string; label: string; today: boolean; blocks: TimelineBlock[]; ticks: { min: number }[]; nowMin?: number };

/** Cuts [startMs, endMs] at local midnights. A 23 or 25 hour day can leave a piece a little short; the loop always moves forward. */
function splitByDay(startMs: number, endMs: number, tz: string | undefined): { key: string; startMin: number; endMin: number }[] {
  const out: { key: string; startMin: number; endMin: number }[] = [];
  let t = startMs;
  for (let guard = 0; guard < 16; guard++) {
    const key = dayKeyOf(t, tz);
    const mod = minuteOfDay(t, tz);
    const room = Math.max(1, 1440 - mod) * 60000;
    const segEnd = Math.min(endMs, t + room);
    out.push({ key, startMin: mod, endMin: Math.min(1440, mod + (segEnd - t) / 60000) });
    if (segEnd >= endMs) break;
    t = segEnd;
  }
  return out;
}

export function buildTimeline(sessions: WeekSession[], online: boolean, nowMs: number, tz?: string): TimelineDay[] {
  const today = dayKeyOf(nowMs, tz);
  const days: TimelineDay[] = [];
  for (let n = 6; n >= 0; n--) {
    const key = addDays(today, -n);
    days.push({
      key,
      label: n === 0 ? 'Today' : shortDay(key),
      today: n === 0,
      blocks: [],
      ticks: [],
      ...(n === 0 ? { nowMin: minuteOfDay(nowMs, tz) } : {}),
    });
  }
  const at = new Map(days.map((d) => [d.key, d]));
  const ordered = [...sessions].sort((a, b) => (parseMs(a.join) || 0) - (parseMs(b.join) || 0));
  for (const s of ordered) {
    const start = parseMs(s.join);
    if (!Number.isFinite(start)) continue;
    if (s.end_reason === 'turned_away') {
      const d = at.get(dayKeyOf(start, tz));
      if (d) d.ticks.push({ min: minuteOfDay(start, tz) });
      continue;
    }
    const open = !s.leave;
    if (open && !online) continue;
    const end = open ? nowMs : parseMs(s.leave);
    if (!Number.isFinite(end) || end <= start) continue;
    const kind: TimelineBlock['kind'] = open ? 'live' : s.end_reason === 'timed_out' ? 'timeout' : s.end_reason === 'kicked' ? 'kicked' : 'played';
    for (const seg of splitByDay(start, end, tz)) {
      const d = at.get(seg.key);
      if (d) d.blocks.push({ startMin: seg.startMin, endMin: seg.endMin, kind });
    }
  }
  return days;
}

const hm = (min: number) => `${pad2(Math.floor(min / 60) % 24)}:${pad2(Math.floor(min % 60))}`;

export function timelineAria(name: string, days: TimelineDay[]): string {
  const bits: string[] = [];
  for (const d of days) {
    for (const b of d.blocks) bits.push(`${d.label} ${hm(b.startMin)} to ${b.kind === 'live' ? 'now' : hm(b.endMin)}`);
    for (const t of d.ticks) bits.push(`${d.label} turned away at ${hm(t.min)}`);
  }
  return `${name} over the last 7 days: ${bits.length ? bits.join(', ') : 'did not play'}.`;
}

// ---- recent sessions ----

export type RecentRow = { id: string; day: string; range: string; pct: number; dur: string; end: { label: string; tone: Tone } };

export function recentSessions(sessions: WeekSession[], online: boolean, nowMs: number, tz?: string): RecentRow[] {
  const today = dayKeyOf(nowMs, tz);
  return [...sessions]
    .sort((a, b) => (parseMs(b.join) || 0) - (parseMs(a.join) || 0))
    .slice(0, RECENT_LIMIT)
    .map((s, i) => {
      const start = parseMs(s.join);
      const key = dayKeyOf(start, tz);
      const turned = s.end_reason === 'turned_away';
      const live = !s.leave && online && !turned;
      const minutes = turned ? 0 : live ? Math.max(0, (nowMs - start) / 60000) : s.minutes || 0;
      const endClock = live ? 'now' : s.leave ? clockOf(parseMs(s.leave), tz) : '';
      return {
        id: `${s.join}-${i}`,
        day: key === today ? 'Today' : shortDay(key),
        range: turned || !endClock ? clockOf(start, tz) : `${clockOf(start, tz)} to ${endClock}`,
        pct: Math.min(100, Math.round((minutes / SESSION_SCALE_MIN) * 100)),
        dur: turned ? '0m' : dur(minutes),
        end: endTag(s.end_reason, live),
      };
    });
}

// ---- joins and leaves ----

export type EventRow = { id: string; clock: string; tag: 'Joined' | 'Left' | 'Turned away'; tone: Tone; who: string; why: string; stayed: string };

export function buildEvents(
  week: Week | undefined,
  clinic: ClinicEntry[] | undefined,
  nowMs: number,
  tz?: string,
  limit: number = EVENT_LIMIT,
): { rows: EventRow[]; since: string | null; total: number } {
  const today = dayKeyOf(nowMs, tz);
  const all: (EventRow & { ms: number; rank: number })[] = [];
  for (const p of week?.players ?? []) {
    const ordered = [...p.sessions].sort((a, b) => (parseMs(a.join) || 0) - (parseMs(b.join) || 0));
    ordered.forEach((s, idx) => {
      const j = parseMs(s.join);
      if (!Number.isFinite(j)) return;
      if (s.end_reason === 'turned_away') {
        const near = (clinic ?? []).find((c) => c.player?.toLowerCase() === p.name.toLowerCase() && Math.abs((parseMs(c.time) || 0) - j) <= CLINIC_MATCH_MS);
        const why = KIND_EVENT_REASON[near?.kind ?? ''] ?? 'Could not join';
        all.push({ id: `${p.name}-${s.join}-t${idx}`, ms: j, rank: 1, clock: clockOf(j, tz), tag: 'Turned away', tone: 'needs', who: p.name, why, stayed: '' });
        return;
      }
      all.push({ id: `${p.name}-${s.join}-j${idx}`, ms: j, rank: 1, clock: clockOf(j, tz), tag: 'Joined', tone: 'ink', who: p.name, why: '', stayed: '' });
      const l = parseMs(s.leave);
      if (s.leave && Number.isFinite(l)) {
        const why = s.end_reason === 'timed_out' ? 'Timed out' : s.end_reason === 'kicked' ? 'Kicked' : 'Left the game';
        all.push({ id: `${p.name}-${s.join}-l${idx}`, ms: l, rank: 0, clock: clockOf(l, tz), tag: 'Left', tone: 'neutral', who: p.name, why, stayed: dur(s.minutes) });
      }
    });
  }
  const todays = all.filter((e) => dayKeyOf(e.ms, tz) === today).sort((a, b) => b.ms - a.ms || b.rank - a.rank);
  const rows = todays.slice(0, limit).map(({ ms: _ms, rank: _rank, ...row }) => row);
  return { rows, since: rows.length ? rows[rows.length - 1].clock : null, total: todays.length };
}

// ---- the whole page ----

export type Kpi = { k: string; v: string; sub: string };

export type PlayersView = {
  roster: RosterEntry[];
  counts: Record<Filter, number>;
  kpis: Kpi[];
  headline: string;
  peakMeta: string;
  cantCount: number;
  cantFirst: RosterEntry | undefined;
  hourly: ReturnType<typeof hourlyBars>;
  nowKey: string;
  events: ReturnType<typeof buildEvents>;
  tabCounts: { players: number; events: number };
  rosterFoot: (shown: number, total: number) => string;
};

export function buildPlayersView(i: PlayersInput): PlayersView {
  const { dir, week, clinic, nowMs, tz } = i;
  const roster = buildRoster({ dir, week, clinic, nowMs, tz });
  const counts = filterCounts(roster);
  const stats = pingStats(roster);
  const ws = dir?.window_stats;
  const hasPeak = Boolean(ws) && Number.isFinite(ws?.peak_concurrent);
  const peakMs = parseMs(ws?.peak_at);
  const peakClock = Number.isFinite(peakMs) ? clockOf(peakMs, tz) : '';

  const kpis: Kpi[] = [
    {
      k: 'On now',
      v: String(counts.on),
      sub: Number.isFinite(i.maxPlayers) && (i.maxPlayers as number) > 0 ? `of ${i.maxPlayers}` : '',
    },
    {
      k: 'Peak, last 24 hours',
      v: hasPeak ? String(ws?.peak_concurrent) : NO_DATA,
      sub: hasPeak && peakClock ? `at ${peakClock}` : '',
    },
    { k: 'Median ping', v: stats.median === null ? NO_DATA : `${Math.round(stats.median)} ms`, sub: '' },
    { k: 'Ping over 120 ms', v: String(stats.over), sub: '' },
  ];

  const cants = roster.filter((r) => r.cant);
  const cantCount = cants.length;
  const cantFirst = [...cants].sort((a, b) => (parseMs(b.cant?.time) || 0) - (parseMs(a.cant?.time) || 0))[0];

  const n = counts.on;
  const first = n === 0 ? 'No one is on now.' : `${plural(n, 'player', 'players')} on now.`;
  let second = '';
  if (cantCount > 0) {
    if (n > 0) second = cantCount === 1 ? " One more tried to join and couldn't." : ` ${cantCount} more tried to join and couldn't.`;
    else second = cantCount === 1 ? " One player tried to join and couldn't." : ` ${cantCount} players tried to join and couldn't.`;
  }

  const meta = [dir?.world_name, hasPeak ? `peak ${ws?.peak_concurrent}${peakClock ? ` at ${peakClock}` : ''}` : ''].filter(Boolean);
  const events = buildEvents(week, clinic, nowMs, tz);
  const nowClock = clockOf(nowMs, tz);
  const nowHour = nowClock.slice(0, 2);

  return {
    roster,
    counts,
    kpis,
    headline: `${first}${second}`,
    peakMeta: meta.join(' · '),
    cantCount,
    cantFirst,
    hourly: hourlyBars(i.samples, nowMs, tz),
    nowKey: nowClock ? `Now, ${nowHour}:00 to ${nowClock}` : 'Now',
    events,
    tabCounts: { players: roster.length, events: events.rows.length },
    rosterFoot: (shown, total) =>
      `Showing ${shown} of ${total} players seen in the last 7 days. Playtime counts all time on this world.`,
  };
}

// ---- heads ----

// Picture data for the fallback pixel head, not theme colours, so they stay hsl() and do not follow the theme.
const SKIN = ['hsl(32 44% 60%)', 'hsl(27 59% 71%)', 'hsl(23 41% 39%)', 'hsl(24 37% 48%)'];
const HAIR = ['hsl(29 39% 17%)', 'hsl(0 0% 12%)', 'hsl(28 58% 30%)', 'hsl(39 59% 63%)', 'hsl(7 62% 43%)'];
const EYE = 'hsl(30 11% 15%)';

/** An 8 by 8 pixel face drawn from the name, so nothing is fetched. Row by row, 64 colours. */
export function headGrid(name: string): string[] {
  let h = 7;
  for (let i = 0; i < name.length; i++) h = (h * 31 + name.charCodeAt(i)) % 100003;
  const skin = SKIN[h % SKIN.length];
  const hair = HAIR[Math.floor(h / 4) % HAIR.length];
  const fringe = Math.floor(h / 20) % 3;
  return Array.from({ length: 64 }, (_, n) => {
    const x = n % 8;
    const y = n >> 3;
    if (y < 2 || (y === 2 && (x <= fringe || x >= 7 - fringe))) return hair;
    if (y === 4 && (x === 2 || x === 5)) return EYE;
    return skin;
  });
}

export function headDataUri(name: string): string {
  const rects = headGrid(name)
    .map((c, i) => `<rect x="${i % 8}" y="${i >> 3}" width="1" height="1" fill="${c}"/>`)
    .join('');
  return `data:image/svg+xml,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 8 8" shape-rendering="crispEdges">${rects}</svg>`)}`;
}

// ---- avatar gate (heads come from this server only) ----

const UUID = /^([0-9a-f]{32}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i;

/** The server answers 400 for anything else, so the browser does not ask. */
export const isAvatarUuid = (value: string): boolean => UUID.test(value);

export const avatarProxyUrl = (uuid: string): string => `/api/avatar/${uuid}`;

/**
 * Whether the server will serve player heads. It answers 403 turned_off for every head when Internet use has them
 * off. A clear 2xx opens the gate, a clear 403 turned_off closes it, anything else stays 'unknown' (pixel head,
 * ask again later).
 */
export type AvatarGate = 'unknown' | 'on' | 'off';
export type AvatarProbe = (url: string) => Promise<{ status: number; text: () => Promise<string> }>;
export const RETRY_AFTER_MS = 10_000;

export async function probeAvatarGate(uuid: string, probe: AvatarProbe): Promise<AvatarGate> {
  try {
    const res = await probe(avatarProxyUrl(uuid));
    if (res.status >= 200 && res.status < 300) return 'on';
    if (res.status === 403 && /"error"\s*:\s*"turned_off"/.test(await res.text())) return 'off';
  } catch {
    /* a network failure decides nothing */
  }
  return 'unknown';
}

/** The small line under a mod name in the join clinic table (board: "Server has X, FridayGuest has Y"). The name comes from the player, never fixed. */
export const modSub = (name: string, m: Pick<ModRow, 'server' | 'theirs'>): string => `Server has ${m.server}, ${name} has ${m.theirs}`;
