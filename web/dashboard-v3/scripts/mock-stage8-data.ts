/**
 * Stage 8 player story, one set of numbers for every Players mock. Sat 31 Oct 2026 21:46 UTC, 40 slots, 30 players
 * seen this week, 27 on now. It follows the Lantern Desk Players board (.superpowers/design/concept-9-lantern-desk/
 * generators/players.py) and the 31 Oct evening in activity.json. `buildPlayers` and `buildWeek` write
 * mock/routes/players.json and players-week.json; test/mock-stage8.test.ts keeps the files equal to them.
 * Java side: collect/world/PlayerWeekBuilder.java, PlayerWindowService.java, PlayerSessionService.java.
 */
import crypto from 'node:crypto';

type Obj = Record<string, unknown>;

export const SCAN_AT = '2026-10-31T21:45:00Z';
export const PEAK_AT = '2026-10-31T20:40:14Z';
export const PEAK = 31;

/** Players each hour of Sat 31 Oct, hours 00 to 23. Hour 21 is the current hour; 22 and 23 have no points yet. */
export const BOARD_HOURLY = [6, 4, 3, 2, 2, 1, 1, 2, 3, 4, 6, 8, 10, 11, 12, 13, 15, 18, 22, 26, 31, 27, 0, 0];

export const ONLINE_NAMES = [
  'Kestrel_', 'mossy_tam', 'Pellucid', 'Bramblewick', 'ella', 'quillfeather', 'NordWind', 'tinker_bo', 'Ashgrove',
  'redstone_rae', 'Lumen_', 'copperjack', 'Wren', 'oakhart', 'Saffron_K', 'deepslate_dan', 'Mirela', 'tovarich',
  'Glimmer', 'hollyhock', 'Bastion99', 'fennel', 'Corvid', 'juniper_ay', 'Otterpop', 'Ravenna', 'stonewort',
];
const PINGS = [38, 44, 61, 112, 22, 47, 39, 55, 186, 41, 49, 33, 70, 45, 52, 38, 64, 140, 43, 36, 58, 48, 41, 67, 39, 52, 44];
const HOURS = [212, 188, 64, 146, 302, 97, 155, 81, 40, 233, 120, 77, 59, 168, 92, 140, 66, 31, 101, 85, 47, 129, 73, 58, 111, 94, 62];
const DIMS = ['minecraft:overworld', 'minecraft:overworld', 'minecraft:overworld', 'minecraft:the_nether', 'minecraft:overworld', 'minecraft:the_end', 'minecraft:overworld', 'minecraft:overworld', 'minecraft:the_nether'];

const at = (day: number, hhmmss: string) => `2026-10-${String(day).padStart(2, '0')}T${hhmmss.length === 5 ? `${hhmmss}:00` : hhmmss}Z`;

/**
 * Ten players who were on at 20:40 and left before the 21:46 scan. With them the count of real visits reaches 31 at
 * 20:40:14 (Mirela and stonewort joining) and never goes above it; the leaves keep it under 31 after that.
 */
const EARLY = [
  { name: 'Thistledown', hours: 58, join: '17:40:00', leave: '20:41:40', end: 'left' },
  { name: 'rowan_mc', hours: 141, join: '18:05:00', leave: '20:43:30', end: 'left' },
  { name: 'Pip_the_Mole', hours: 27, join: '18:30:00', leave: '20:45:00', end: 'left' },
  { name: 'sundial', hours: 96, join: '18:55:00', leave: '20:46:30', end: 'timed_out' },
  { name: 'BrackenFox', hours: 73, join: '19:10:00', leave: '20:48:40', end: 'left' },
  { name: 'lowtide', hours: 12, join: '19:40:00', leave: '20:50:20', end: 'left' },
  { name: 'Marigold_7', hours: 205, join: '19:55:00', leave: '20:52:10', end: 'left' },
  { name: 'cinderpaw', hours: 44, join: '20:10:00', leave: '20:55:30', end: 'left' },
  { name: 'Hazelwood', hours: 83, join: '20:20:00', leave: '21:03:20', end: 'left' },
  { name: 'amberleaf', hours: 36, join: '20:28:00', leave: '21:18:40', end: 'left' },
];

const OFFLINE: Array<{ name: string; hours: number; last_seen: string }> = [
  { name: 'FridayGuest', hours: 3, last_seen: '2026-10-31T21:12:00Z' },
  { name: 'Halcyon_', hours: 176, last_seen: '2026-10-31T21:44:03Z' },
  { name: 'pinecone', hours: 24, last_seen: '2026-10-31T20:58:03Z' },
  ...EARLY.map((e) => ({ name: e.name, hours: e.hours, last_seen: at(31, e.leave) })),
];

/** The six accounts the older mock already named keep their ids. */
const KEPT_UUID: Record<string, string> = {
  ella: '3f1c9a52-7b0e-4d18-9a64-2c5e81b7d0a1',
  Bramblewick: 'a84d02e6-19c3-4b77-8f50-6d3e2a91c4b8',
  Halcyon_: '0c7be3d9-5a42-41f6-b1d8-9e60f27a35c2',
  Saffron_K: 'd29e6f40-83b1-4c05-a7e2-14b95c80d6f3',
  Pellucid: '5e8a17c3-c640-49d2-83fb-a0d7924e1b56',
  FridayGuest: 'b61f4d08-2e97-4a3c-95d1-7c83e0a5f2d4',
};
function uuidFor(name: string): string {
  if (KEPT_UUID[name]) return KEPT_UUID[name];
  const h = crypto.createHash('md5').update(`watchtower-mock:${name}`).digest('hex');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-4${h.slice(13, 16)}-a${h.slice(17, 20)}-${h.slice(20, 32)}`;
}

/** Where tonight's open visit started, UTC. Times from activity.json where it has the join line. */
const TODAY_JOIN: Record<string, string> = {
  Kestrel_: '19:04:14', mossy_tam: '19:17:14', Pellucid: '21:32:14', Bramblewick: '21:42:14', ella: '19:15:00',
  quillfeather: '20:09:14', NordWind: '19:26:14', tinker_bo: '20:25:14', Ashgrove: '21:06:14', redstone_rae: '19:20:14',
  Lumen_: '19:48:14', copperjack: '20:29:14', Wren: '20:47:14', oakhart: '19:23:14', Saffron_K: '20:14:14',
  deepslate_dan: '18:48:14', Mirela: '20:40:14', tovarich: '21:15:14', Glimmer: '20:05:14', hollyhock: '20:21:14',
  Bastion99: '20:59:14', fennel: '19:35:14', Corvid: '20:33:14', juniper_ay: '20:48:14', Otterpop: '20:51:14',
  Ravenna: '20:44:14', stonewort: '20:40:14',
};

type Sess = { join: string; leave?: string; minutes: number; end_reason?: string };
type Player = { name: string; uuid: string; online: boolean; last_seen?: string; total_minutes: number; sessions: Sess[] };

const r1 = (n: number) => Math.round(n * 10) / 10;
const mins = (a: string, b: string) => r1((Date.parse(b) - Date.parse(a)) / 60000);

function hash(s: string): number {
  let h = 2166136261;
  for (let i = 0; i < s.length; i++) h = Math.imul(h ^ s.charCodeAt(i), 16777619);
  return h >>> 0;
}

function closed(join: string, leave: string, end: string): Sess {
  return { join, leave, minutes: mins(join, leave), end_reason: end };
}
function open(join: string): Sess {
  return { join, minutes: mins(join, SCAN_AT) };
}
function away(join: string): Sess {
  return { join, leave: join, minutes: 0, end_reason: 'turned_away' };
}

/** Earlier evenings, Sun 25 to Fri 30 Oct. About six in ten days have a visit. */
function earlier(name: string): Sess[] {
  const out: Sess[] = [];
  for (let d = 0; d < 6; d++) {
    let k = hash(`${name}#${d}`);
    k = Math.imul(k ^ (k >>> 7), 2654435761) >>> 0;
    k = (k ^ (k >>> 13)) >>> 3;
    if (k % 10 >= 6) continue;
    const a = 17 * 60 + (k % 180);
    const b = Math.min(1439, a + 50 + (k % 170));
    const hm = (m: number) => `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}:00`;
    out.push(closed(at(25 + d, hm(a)), at(25 + d, hm(b)), k % 13 === 0 ? 'timed_out' : 'left'));
  }
  return out;
}

function sessionsOf(name: string): Sess[] {
  if (name === 'FridayGuest') {
    return [closed(at(28, '19:40:00'), at(28, '22:40:00'), 'left'), away(at(31, '21:06:00')), away(at(31, '21:09:00')), away(at(31, '21:12:00'))];
  }
  if (name === 'pinecone') {
    return [closed(at(27, '19:10:00'), at(27, '19:55:00'), 'left'), closed(at(31, '20:36:14'), at(31, '20:58:03'), 'left')];
  }
  const out = earlier(name);
  const early = EARLY.find((e) => e.name === name);
  if (early) return [...out, closed(at(31, early.join), at(31, early.leave), early.end)].sort((a, b) => (a.join < b.join ? -1 : 1));
  if (name === 'deepslate_dan') {
    const i = out.findIndex((s) => s.join.startsWith('2026-10-28'));
    const kicked = closed(at(28, '19:30:00'), at(28, '19:52:00'), 'kicked');
    if (i >= 0) out[i] = kicked;
    else out.push(kicked);
  }
  if (name === 'Halcyon_') out.push(closed(at(31, '19:13:03'), at(31, '21:44:03'), 'left'));
  else if (name === 'Bramblewick') out.push(closed(at(31, '19:58:03'), at(31, '21:39:03'), 'timed_out'), open(at(31, TODAY_JOIN.Bramblewick!)));
  else {
    if (name === 'ella') out.push(closed(at(31, '08:05:00'), at(31, '08:20:00'), 'left'));
    out.push(open(at(31, TODAY_JOIN[name]!)));
  }
  return out.sort((a, b) => (a.join < b.join ? -1 : 1));
}

const NAMES = [...ONLINE_NAMES, ...OFFLINE.map((o) => o.name)];

function roster(): Player[] {
  const rows: Player[] = NAMES.map((name) => {
    const sessions = sessionsOf(name);
    const real = sessions.filter((s) => s.end_reason !== 'turned_away');
    const off = OFFLINE.find((o) => o.name === name);
    const p: Player = { name, uuid: uuidFor(name), online: !off, total_minutes: r1(real.reduce((n, s) => n + s.minutes, 0)), sessions };
    if (off) p.last_seen = off.last_seen;
    return p;
  });
  return rows.sort((a, b) => b.total_minutes - a.total_minutes || (a.name < b.name ? -1 : 1));
}

export function buildWeek(): Obj {
  const players = roster();
  const real = (p: Player) => p.sessions.filter((s) => s.end_reason !== 'turned_away');
  const ended: Record<string, number> = { left: 0, timed_out: 0, kicked: 0, turned_away: 0 };
  for (const p of players) for (const s of p.sessions) if (s.end_reason) ended[s.end_reason]! += 1;
  const perDay = new Map<string, Set<string>>();
  for (const p of players) {
    for (const s of real(p)) {
      for (const d of new Set([s.join.slice(0, 10), (s.leave ?? SCAN_AT).slice(0, 10)])) {
        if (!perDay.has(d)) perDay.set(d, new Set());
        perDay.get(d)!.add(p.name);
      }
    }
  }
  const busiest = [...perDay.entries()].sort((a, b) => b[1].size - a[1].size || (a[0] < b[0] ? 1 : -1))[0]![0];
  const minutes = players.reduce((n, p) => n + real(p).reduce((m, s) => m + s.minutes, 0), 0);
  return {
    week: {
      unique_players: players.filter((p) => real(p).length > 0).length,
      total_hours: r1(minutes / 60),
      peak: { count: PEAK, at: PEAK_AT },
      busiest_day: busiest,
      ended,
    },
    players,
    generated_at: SCAN_AT,
    days: 7,
  };
}

export function buildPlayers(): Obj {
  const week = buildWeek() as { players: Player[] };
  const online = ONLINE_NAMES.map((name, i) => ({
    name,
    uuid: uuidFor(name),
    online: true,
    ping: PINGS[i]!,
    dimension: DIMS[i % DIMS.length]!,
    playtime_ticks: HOURS[i]! * 72000,
    playtime_hours: HOURS[i]!,
  }));
  const offline = OFFLINE.map((o) => ({
    name: o.name,
    uuid: uuidFor(o.name),
    online: false,
    playtime_ticks: o.hours * 72000,
    playtime_hours: o.hours,
    last_seen: o.last_seen,
  }));
  const since = Date.parse(SCAN_AT) - 24 * 3600_000;
  const rows = week.players.flatMap((p) => p.sessions.map((s) => ({ p: p.name, s }))).filter((x) => Date.parse(x.s.leave ?? SCAN_AT) >= since);
  const real = rows.filter((x) => x.s.end_reason !== 'turned_away');
  const hours = real.reduce((n, x) => n + (Date.parse(x.s.leave ?? SCAN_AT) - Math.max(since, Date.parse(x.s.join))) / 3600_000, 0);
  const sessions = rows
    .sort((a, b) => (a.s.join < b.s.join ? 1 : a.s.join > b.s.join ? -1 : a.p < b.p ? -1 : 1))
    .slice(0, 20)
    .map((x) => ({ player: x.p, ...x.s }));
  return {
    player_directory: {
      known_count: NAMES.length,
      online_count: 27,
      players: [...online, ...offline],
      scanned_at: SCAN_AT,
      world_name: 'ironvale',
      window_stats: {
        peak_concurrent: PEAK,
        peak_at: PEAK_AT,
        player_hours: r1(hours),
        unique_players: new Set(real.map((x) => x.p)).size,
        sessions,
      },
      window_stats_at: '2026-10-31T21:40:00Z',
    },
  };
}
