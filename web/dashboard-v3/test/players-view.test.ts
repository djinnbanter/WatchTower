import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { WireOpsCache, WirePlayers, WirePlayersWeek } from '../src/api/wire.gen';
import {
  PING_HIGH,
  applyRoster,
  modSub,
  avatarProxyUrl,
  buildEvents,
  buildPlayersView,
  buildRoster,
  buildTimeline,
  cantJoinView,
  dimensionName,
  endTag,
  probeAvatarGate,
  filterCounts,
  headGrid,
  hourlyBars,
  isAvatarUuid,
  median,
  pingStats,
  recentSessions,
  type PlayersInput,
} from '../src/pages/players/view';

const here = path.dirname(fileURLToPath(import.meta.url));
const mock = (f: string) => JSON.parse(fs.readFileSync(path.join(here, '..', 'mock', 'routes', f), 'utf8'));
const dir: WirePlayers['player_directory'] = mock('players.json').player_directory;
const week: WirePlayersWeek = mock('players-week.json');
const clinic: NonNullable<WireOpsCache['join_clinic']>['entries'] = mock('ops-cache.json').join_clinic.entries;
const samples: Array<{ t: string; v: number }> = mock('samples.json').players;
const NOW = Date.parse(week.generated_at);

function story(over: Partial<PlayersInput> = {}): PlayersInput {
  return {
    dir,
    week,
    clinic,
    samples: [
      { t: '2026-10-31T00:00:00Z', v: 6 },
      { t: '2026-10-31T20:00:00Z', v: 31 },
      { t: '2026-10-31T21:00:00Z', v: 27 },
    ],
    maxPlayers: 40,
    nowMs: NOW,
    tz: 'UTC',
    ...over,
  };
}

// ---- names, ping ----

test('dimension names are plain and unknown ids are cleaned', () => {
  assert.equal(dimensionName('minecraft:overworld'), 'Overworld');
  assert.equal(dimensionName('minecraft:the_nether'), 'Nether');
  assert.equal(dimensionName('minecraft:the_end'), 'The End');
  assert.equal(dimensionName('twilightforest:twilight_forest'), 'Twilight forest');
  assert.equal(dimensionName(undefined), '');
  assert.equal(dimensionName(''), '');
});

test('median of an odd and an even list, and of nothing', () => {
  assert.equal(median([3, 1, 2]), 2);
  assert.equal(median([10, 20, 30, 41]), 25);
  assert.equal(median([]), null);
});

test('the mock story: 27 online, median ping from the data, two over 120', () => {
  const online = dir.players.filter((p) => p.online);
  const sorted = online.map((p) => p.ping as number).sort((a, b) => a - b);
  const stats = pingStats(buildRoster({ dir, week, clinic, nowMs: NOW, tz: 'UTC' }));
  assert.equal(online.length, 27);
  assert.equal(stats.sampled, 27);
  assert.equal(stats.median, sorted[13]);
  assert.equal(stats.over, 2);
  assert.equal(PING_HIGH, 120);
});

test('ping stats skip players with no ping', () => {
  const roster = buildRoster({
    dir: { ...dir, players: [{ name: 'a', uuid: 'a', online: true }, { name: 'b', uuid: 'b', online: true, ping: 130 }] },
    nowMs: NOW,
    tz: 'UTC',
  });
  assert.deepEqual(pingStats(roster), { median: 130, over: 1, sampled: 1 });
  assert.deepEqual(pingStats([]), { median: null, over: 0, sampled: 0 });
});

// ---- roster, filters, sorts, search ----

test('the roster holds everyone seen this week with the can\'t-join flag on FridayGuest', () => {
  const roster = buildRoster({ dir, week, clinic, nowMs: NOW, tz: 'UTC' });
  assert.equal(roster.length, 40);
  assert.deepEqual(filterCounts(roster), { on: 27, all: 40, cant: 1 });
  const g = roster.find((r) => r.name === 'FridayGuest')!;
  assert.ok(g.cant);
  assert.equal(g.seenText, '21:12');
  assert.equal(roster.find((r) => r.name === 'Kestrel_')!.seenText, 'On now');
  assert.equal(roster.find((r) => r.name === 'Kestrel_')!.where, 'Overworld');
});

test('a can\'t-join entry is dropped once the player joined after it', () => {
  const later: WirePlayersWeek = {
    ...week,
    players: week.players.map((p) =>
      p.name === 'FridayGuest'
        ? { ...p, sessions: [...p.sessions, { join: '2026-10-31T21:20:00Z', leave: '2026-10-31T21:40:00Z', minutes: 20, end_reason: 'left' }] }
        : p,
    ),
  };
  const roster = buildRoster({ dir, week: later, clinic, nowMs: NOW, tz: 'UTC' });
  assert.equal(roster.find((r) => r.name === 'FridayGuest')!.cant, null);
});

test('filters On now, Everyone and Can\'t join', () => {
  const roster = buildRoster({ dir, week, clinic, nowMs: NOW, tz: 'UTC' });
  assert.equal(applyRoster(roster, { filter: 'on', query: '', sort: 'name' }).length, 27);
  assert.equal(applyRoster(roster, { filter: 'all', query: '', sort: 'name' }).length, 40);
  assert.deepEqual(applyRoster(roster, { filter: 'cant', query: '', sort: 'name' }).map((r) => r.name), ['FridayGuest']);
});

test('sorts: last seen puts online first then newest, name is A to Z, playtime and ping are high to low', () => {
  const roster = buildRoster({ dir, week, clinic, nowMs: NOW, tz: 'UTC' });
  const seen = applyRoster(roster, { filter: 'all', query: '', sort: 'seen' });
  assert.ok(seen.slice(0, 27).every((r) => r.online));
  const offline = seen.slice(27);
  for (let i = 1; i < offline.length; i++) assert.ok((offline[i - 1].sortSeen ?? 0) >= (offline[i].sortSeen ?? 0));
  const names = applyRoster(roster, { filter: 'all', query: '', sort: 'name' }).map((r) => r.name.toLowerCase());
  assert.deepEqual(names, [...names].sort());
  const play = applyRoster(roster, { filter: 'all', query: '', sort: 'play' }).map((r) => r.playtimeHours ?? -1);
  assert.deepEqual(play, [...play].sort((a, b) => b - a));
  const ping = applyRoster(roster, { filter: 'on', query: '', sort: 'ping' }).map((r) => r.ping ?? -1);
  assert.deepEqual(ping, [...ping].sort((a, b) => b - a));
  assert.equal(ping[0], 186);
});

test('search finds a player by name part or by UUID part, any case', () => {
  const roster = buildRoster({ dir, week, clinic, nowMs: NOW, tz: 'UTC' });
  const byName = applyRoster(roster, { filter: 'all', query: 'FRIDAY', sort: 'name' });
  assert.deepEqual(byName.map((r) => r.name), ['FridayGuest']);
  const uuid = dir.players.find((p) => p.name === 'Halcyon_')!.uuid;
  const byUuid = applyRoster(roster, { filter: 'all', query: uuid.slice(9, 18).toUpperCase(), sort: 'name' });
  assert.ok(byUuid.some((r) => r.name === 'Halcyon_'));
  assert.equal(applyRoster(roster, { filter: 'all', query: 'zzzz-no-one', sort: 'name' }).length, 0);
});

test('without the week the roster falls back to the directory', () => {
  const roster = buildRoster({ dir, nowMs: NOW, tz: 'UTC' });
  assert.equal(roster.length, 40);
  assert.equal(roster.find((r) => r.name === 'Halcyon_')!.seenText, '21:44 today');
});

// ---- hourly bars ----

test('hourly bars: 24 bars, the current hour marked, the empty hours stay empty', () => {
  const h = hourlyBars(story().samples, NOW, 'UTC');
  assert.equal(h.bars.length, 24);
  assert.equal(h.nowHour, 21);
  assert.equal(h.bars[20].value, 31);
  assert.equal(h.bars[20].pct, 100);
  assert.equal(h.bars[21].value, 27);
  assert.equal(h.bars[21].now, true);
  assert.equal(h.bars[21].label, 'now');
  assert.equal(h.bars[22].value, null);
  assert.equal(h.bars[23].pct, 0);
  assert.equal(h.bars[0].label, '00');
  assert.equal(h.bars[3].label, '03');
  assert.equal(h.bars[4].label, '');
  assert.match(h.aria, /peak was 31/);
});

test('hourly bars take the busiest sample in an hour and read the dashboard zone', () => {
  const pts = [
    { t: '2026-10-31T20:05:00Z', v: 10 },
    { t: '2026-10-31T20:35:00Z', v: 14 },
  ];
  const utc = hourlyBars(pts, NOW, 'UTC');
  assert.equal(utc.bars[20].value, 14);
  const tokyo = hourlyBars(pts, NOW, 'Asia/Tokyo');
  assert.equal(tokyo.nowHour, 6);
  assert.equal(tokyo.bars[5].value, 14);
});

test('hourly bars with no samples are calm', () => {
  const h = hourlyBars(undefined, NOW, 'UTC');
  assert.equal(h.bars.length, 24);
  assert.ok(h.bars.every((b) => b.value === null && b.pct === 0));
  assert.ok(!/NaN|undefined/.test(JSON.stringify(h)));
});

// ---- timeline ----

const SESS = (join: string, leave: string | undefined, end?: string, minutes = 0) => ({ join, leave, minutes, end_reason: end });

test('timeline gives seven days ending today and a played block', () => {
  const days = buildTimeline([SESS('2026-10-31T19:00:00Z', '2026-10-31T21:00:00Z', 'left', 120)], false, NOW, 'UTC');
  assert.equal(days.length, 7);
  assert.equal(days[0].label, 'Sun 25');
  assert.equal(days[6].label, 'Today');
  assert.deepEqual(days[6].blocks, [{ startMin: 1140, endMin: 1260, kind: 'played' }]);
  assert.equal(days[6].nowMin, 21 * 60 + 45);
  assert.equal(days[5].nowMin, undefined);
});

test('a visit across midnight splits in UTC', () => {
  const days = buildTimeline([SESS('2026-10-30T23:00:00Z', '2026-10-31T02:00:00Z', 'left', 180)], false, NOW, 'UTC');
  assert.deepEqual(days[5].blocks, [{ startMin: 1380, endMin: 1440, kind: 'played' }]);
  assert.deepEqual(days[6].blocks, [{ startMin: 0, endMin: 120, kind: 'played' }]);
});

test('the same visit does not split in Tokyo, where it is one morning', () => {
  const days = buildTimeline([SESS('2026-10-30T23:00:00Z', '2026-10-31T02:00:00Z', 'left', 180)], false, NOW, 'Asia/Tokyo');
  // Tokyo now is Sun 1 Nov 06:45, so today is Nov 1 and the visit is Sat 31 Oct 08:00 to 11:00.
  assert.equal(days[6].label, 'Today');
  assert.deepEqual(days[5].blocks, [{ startMin: 480, endMin: 660, kind: 'played' }]);
  assert.deepEqual(days[6].blocks, []);
});

test('a Tokyo evening visit splits across Tokyo midnight', () => {
  const days = buildTimeline([SESS('2026-10-31T10:00:00Z', '2026-10-31T20:00:00Z', 'left', 600)], false, NOW, 'Asia/Tokyo');
  assert.deepEqual(days[5].blocks, [{ startMin: 1140, endMin: 1440, kind: 'played' }]);
  assert.deepEqual(days[6].blocks, [{ startMin: 0, endMin: 300, kind: 'played' }]);
});

test('a Los Angeles visit splits west of UTC', () => {
  const now = Date.parse('2026-10-31T21:45:00Z'); // 14:45 Sat 31 Oct in Los Angeles
  const days = buildTimeline([SESS('2026-10-31T05:00:00Z', '2026-10-31T09:00:00Z', 'left', 240)], false, now, 'America/Los_Angeles');
  assert.equal(days[6].label, 'Today');
  assert.deepEqual(days[5].blocks, [{ startMin: 1320, endMin: 1440, kind: 'played' }]);
  assert.deepEqual(days[6].blocks, [{ startMin: 0, endMin: 120, kind: 'played' }]);
});

test('timed out and turned away leave ticks, an open visit is live, kicked is plain', () => {
  const days = buildTimeline(
    [
      SESS('2026-10-31T10:00:00Z', '2026-10-31T11:00:00Z', 'timed_out', 60),
      SESS('2026-10-31T12:00:00Z', '2026-10-31T12:00:00Z', 'turned_away', 0),
      SESS('2026-10-31T13:00:00Z', '2026-10-31T14:00:00Z', 'kicked', 60),
      SESS('2026-10-31T19:15:00Z', undefined, undefined, 150),
    ],
    true,
    NOW,
    'UTC',
  );
  const kinds = days[6].blocks.map((b) => b.kind);
  assert.deepEqual(kinds, ['timeout', 'kicked', 'live']);
  assert.deepEqual(days[6].ticks, [{ min: 720 }]);
  const live = days[6].blocks[2];
  assert.equal(live.startMin, 1155);
  assert.equal(live.endMin, 21 * 60 + 45);
});

test('an open visit for a player who is not online is left off the track', () => {
  const days = buildTimeline([SESS('2026-10-31T19:15:00Z', undefined)], false, NOW, 'UTC');
  assert.deepEqual(days[6].blocks, []);
});

// ---- end reasons, recent sessions ----

test('end tags, kicked included', () => {
  assert.deepEqual(endTag('left', false), { label: 'Left', tone: 'neutral' });
  assert.deepEqual(endTag('timed_out', false), { label: 'Timed out', tone: 'needs' });
  assert.deepEqual(endTag('turned_away', false), { label: 'Turned away', tone: 'needs' });
  assert.deepEqual(endTag('kicked', false), { label: 'Kicked', tone: 'neutral' });
  assert.deepEqual(endTag(undefined, true), { label: 'Still playing', tone: 'ink' });
  assert.deepEqual(endTag('odd_new_word', false), { label: 'Left', tone: 'neutral' });
});

test('recent sessions: newest first, six at most, with ranges and durations', () => {
  const b = week.players.find((p) => p.name === 'Bramblewick')!;
  const rows = recentSessions(b.sessions, true, NOW, 'UTC');
  assert.equal(rows.length, 5);
  assert.equal(rows[0].range, '21:42 to now');
  assert.equal(rows[0].end.label, 'Still playing');
  assert.equal(rows[1].range, '19:58 to 21:39');
  assert.equal(rows[1].end.label, 'Timed out');
  assert.equal(rows[1].dur, '1h 41m');
  assert.equal(rows[0].day, 'Today');
  assert.equal(rows[2].day, 'Fri 30');
  const many = recentSessions(Array.from({ length: 9 }, (_, i) => SESS(`2026-10-2${i}T19:00:00Z`, `2026-10-2${i}T20:00:00Z`, 'left', 60)), false, NOW, 'UTC');
  assert.equal(many.length, 6);
});

test('a turned-away row shows a clock and zero minutes', () => {
  const rows = recentSessions([SESS('2026-10-31T21:12:00Z', '2026-10-31T21:12:00Z', 'turned_away', 0)], false, NOW, 'UTC');
  assert.equal(rows[0].range, '21:12');
  assert.equal(rows[0].dur, '0m');
  assert.equal(rows[0].pct, 0);
});

// ---- can't join ----

test('the can\'t-join verdict, tags, mods, message and the three refusals today', () => {
  const view = buildPlayersView(story());
  const g = view.roster.find((r) => r.name === 'FridayGuest')!;
  assert.ok(g.cantView);
  const cj = g.cantView!;
  assert.deepEqual(cj.tags, [{ label: 'Wrong versions', tone: 'needs' }, { label: 'High confidence', tone: 'neutral' }]);
  assert.equal(cj.verdict, "Their game has different versions of 2 mods. The server's mods changed since the last good baseline.");
  assert.match(cj.when, /last join attempt, 21:12\./);
  assert.match(cj.when, /Turned away 3 times today\./);
  assert.ok(!/28 Oct/.test(cj.when));
  assert.deepEqual(
    cj.rows.map((r) => [r.mod, r.server, r.theirs, r.flag]),
    [
      ['supplementaries', '3.1.10', '3.0.4', 'Mismatch'],
      ['moonlight', '2.13.4', '2.11.0', 'Mismatch'],
    ],
  );
  assert.equal(cj.rest, 'Nothing is missing from their game, and they have nothing extra.');
  assert.equal(cj.message, clinic[0].fix_copy);
  assert.match(cj.step2, /^They match the server's mods and join again\. The server's mods changed since the last good baseline, so check the pack pin\.$/);
  assert.ok(!/server is fine|Nothing needs|already have|update/i.test(cj.step2 + cj.verdict));
  assert.equal(cj.log, clinic[0].sample_line);
});

test('missing mods use the display name, extra mods have no server version', () => {
  const entry = {
    ...clinic[0],
    kind: 'missing_mod',
    vs_known_good: false,
    confidence: 'medium',
    wrong_version: [],
    missing: [{ display_name: 'Create', mod_id: 'create', server_version: '6.0.0' }, { display_name: '', mod_id: 'flywheel', server_version: '1.0.1' }],
    extra: [{ mod_id: 'minimap' }, {}],
  };
  const cj = cantJoinView(entry, { name: 'FridayGuest', online: 1, turnedAwayToday: 1, tz: 'UTC' });
  assert.equal(cj.tags[0].label, 'Missing mods');
  assert.equal(cj.tags[1].label, 'Medium confidence');
  assert.equal(cj.verdict, 'Their game is missing 2 mods the server needs. The server is fine.');
  assert.deepEqual(cj.rows.map((r) => [r.mod, r.server, r.theirs, r.flag]), [
    ['Create', '6.0.0', 'None', 'Missing'],
    ['flywheel', '1.0.1', 'None', 'Missing'],
    ['minimap', 'None', 'Installed', 'Extra'],
    ['Unknown mod', 'None', 'Installed', 'Extra'],
  ]);
  assert.equal(cj.rest, '');
  assert.match(cj.when, /Turned away 1 time today\./);
  assert.match(cj.step2, /^They match the server's mods and join again\. Nothing needs to change on the server\.$/);
});

test('an unknown kind falls back to the clinic reason and a bare entry stays calm', () => {
  const cj = cantJoinView(
    { ...clinic[0], kind: 'registry', wrong_version: [], reason: 'The registry did not match.', fix_copy: '', sample_line: '' },
    { name: 'FridayGuest', online: 0, turnedAwayToday: 0, tz: 'UTC' },
  );
  assert.equal(cj.tags[0].label, 'Registry mismatch');
  assert.equal(cj.verdict, 'The registry did not match.');
  assert.equal(cj.message, '');
  assert.ok(!/Turned away/.test(cj.when));
  assert.ok(!/NaN|undefined/.test(JSON.stringify(cj)));
});

test('a newer client version is never called older and never told to update', () => {
  const entry = { ...clinic[0], wrong_version: [{ mod_id: 'a', server_version: '1.2.0', client_version: '1.3.0' }] };
  const cj = cantJoinView(entry, { name: 'x', online: 3, turnedAwayToday: 1, tz: 'UTC' });
  assert.equal(cj.verdict, "Their game has a different version of 1 mod. The server's mods changed since the last good baseline.");
});

// ---- joins and leaves ----

test('joins and leaves: today only, newest first, Stayed from minutes', () => {
  const ev = buildEvents(week, clinic, NOW, 'UTC');
  assert.equal(ev.rows.length, 12);
  assert.ok(ev.rows.length <= 12);
  const clocks = ev.rows.map((r) => r.clock);
  assert.deepEqual(clocks, [...clocks].sort().reverse());
  const halc = ev.rows.find((r) => r.who === 'Halcyon_' && r.tag === 'Left');
  assert.ok(halc);
  assert.equal(halc!.clock, '21:44');
  assert.equal(halc!.why, 'Left the game');
  assert.equal(halc!.stayed, '2h 31m');
  const timed = ev.rows.find((r) => r.who === 'Bramblewick' && r.tag === 'Left')!;
  assert.equal(timed.why, 'Timed out');
  assert.equal(timed.stayed, '1h 41m');
  const back = ev.rows.find((r) => r.who === 'Bramblewick' && r.tag === 'Joined')!;
  assert.equal(back.why, '');
  const fg = ev.rows.filter((r) => r.who === 'FridayGuest');
  assert.equal(fg.length, 3);
  assert.ok(fg.every((r) => r.tag === 'Turned away' && r.stayed === ''));
  // only the row within CLINIC_MATCH_MS of the clinic entry (21:12) takes its kind
  assert.deepEqual(fg.map((r) => [r.clock, r.why]), [['21:12', 'Mods do not match'], ['21:09', 'Could not join'], ['21:06', 'Could not join']]);
  assert.equal(ev.since, ev.rows[ev.rows.length - 1].clock);
});

test('joins and leaves with no week is an empty list', () => {
  const ev = buildEvents(undefined, clinic, NOW, 'UTC');
  assert.deepEqual(ev.rows, []);
  assert.equal(ev.since, null);
});

test('a kicked visit reads Kicked in the feed', () => {
  const w: WirePlayersWeek = {
    ...week,
    players: [{ name: 'k', online: false, total_minutes: 10, sessions: [SESS('2026-10-31T10:00:00Z', '2026-10-31T10:10:00Z', 'kicked', 10)] }],
  };
  const ev = buildEvents(w, [], NOW, 'UTC');
  assert.equal(ev.rows[0].why, 'Kicked');
  assert.equal(ev.rows[0].tag, 'Left');
});

// ---- the whole view ----

test('headline and numbers for the mock story', () => {
  const v = buildPlayersView(story());
  assert.equal(v.headline, "27 players on now. One more tried to join and couldn't.");
  assert.deepEqual(v.kpis.map((k) => k.k), ['On now', 'Peak, last 24 hours', 'Median ping', 'Ping over 120 ms']);
  assert.equal(v.kpis[0].v, '27');
  assert.equal(v.kpis[0].sub, 'of 40');
  assert.equal(v.kpis[1].v, '31');
  assert.equal(v.kpis[1].sub, 'at 20:40');
  assert.equal(v.kpis[3].v, '2');
  assert.equal(v.peakMeta, 'ironvale \u00b7 peak 31 at 20:40');
  assert.equal(v.cantCount, 1);
  assert.equal(v.cantFirst?.name, 'FridayGuest');
  assert.equal(v.tabCounts.players, 40);
  assert.equal(v.tabCounts.events, 12);
  assert.equal(v.rosterFoot(40, 40), 'Showing 40 of 40 players seen in the last 7 days. Playtime counts all time on this world.');
});

test('headline wording for one player, nobody, and several refusals', () => {
  const one = buildPlayersView(story({ dir: { ...dir, players: dir.players.filter((p) => p.name === 'Kestrel_'), known_count: 1, online_count: 1 }, week: undefined, clinic: [] }));
  assert.equal(one.headline, '1 player on now.');
  const nobody = buildPlayersView(story({ dir: { ...dir, players: [], online_count: 0, known_count: 0 }, week: undefined, clinic: [] }));
  assert.equal(nobody.headline, 'No one is on now.');
  const three = [clinic[0], { ...clinic[0], player: 'A' }, { ...clinic[0], player: 'B' }];
  const v = buildPlayersView(
    story({
      clinic: three,
      dir: { ...dir, players: [...dir.players, { name: 'A', uuid: 'a', online: false }, { name: 'B', uuid: 'b', online: false }] },
      week: undefined,
    }),
  );
  assert.equal(v.headline, "27 players on now. 3 more tried to join and couldn't.");
  const empty = buildPlayersView(story({ dir: { ...dir, players: [], online_count: 0, known_count: 0 }, week: undefined, clinic: [clinic[0]] }));
  assert.equal(empty.headline, "No one is on now. One player tried to join and couldn't.");
});

test('stripped payloads give calm text, never NaN or undefined', () => {
  const bare = buildPlayersView({ nowMs: NOW, tz: 'UTC' });
  assert.equal(bare.roster.length, 0);
  assert.equal(bare.headline, 'No one is on now.');
  assert.equal(bare.kpis[1].v, 'No data');
  assert.equal(bare.kpis[2].v, 'No data');
  assert.equal(bare.kpis[0].sub, '');
  assert.equal(bare.peakMeta, '');
  assert.ok(!/NaN|undefined/.test(JSON.stringify(bare)));

  const noPing = buildPlayersView(
    story({
      dir: { ...dir, window_stats: undefined, players: dir.players.map((p) => ({ ...p, ping: undefined, dimension: undefined, playtime_hours: undefined })) },
      week: undefined,
      maxPlayers: undefined,
    }),
  );
  assert.equal(noPing.kpis[1].v, 'No data');
  assert.equal(noPing.kpis[2].v, 'No data');
  assert.equal(noPing.kpis[3].v, '0');
  assert.equal(noPing.kpis[0].sub, '');
  assert.ok(!/NaN|undefined/.test(JSON.stringify(noPing.kpis)));
  const row = noPing.roster.find((r) => r.name === 'Kestrel_')!;
  assert.equal(row.where, '');
  assert.equal(row.playtimeText, 'No data');
  assert.equal(row.pingText, '');
});

test('a player the week knows but the directory does not still appears', () => {
  const v = buildPlayersView(story({ dir: { ...dir, players: dir.players.filter((p) => p.name !== 'pinecone') } }));
  const p = v.roster.find((r) => r.name === 'pinecone')!;
  assert.ok(p);
  assert.equal(p.online, false);
});

test('tiles: this session for online, last session for offline, week totals from the visits', () => {
  const v = buildPlayersView(story());
  const ella = v.roster.find((r) => r.name === 'ella')!;
  assert.equal(ella.tiles[0].k, 'This session');
  assert.equal(ella.tiles[0].note, 'and counting');
  assert.equal(ella.tiles[1].k, 'Last 7 days');
  assert.equal(ella.tiles[2].k, 'Playtime');
  assert.match(ella.tiles[2].note, /^ping \d+ ms now$/);
  assert.match(ella.status, /^On now in the Overworld, since \d\d:\d\d$/);
  const halc = v.roster.find((r) => r.name === 'Halcyon_')!;
  assert.equal(halc.tiles[0].k, 'Last session');
  assert.equal(halc.tiles[0].v, '2h 31m');
  assert.equal(halc.tiles[0].note, 'today');
  assert.equal(halc.tiles[2].note, 'played in total');
  assert.equal(halc.status, 'Last seen 21:44 today');
  const fg = v.roster.find((r) => r.name === 'FridayGuest')!;
  assert.equal(fg.status, 'Tried to join at 21:12 and was turned away');
});

// ---- heads, gate ----

test('a head is a repeatable 8 by 8 grid from the name', () => {
  const a = headGrid('Kestrel_');
  assert.equal(a.length, 64);
  assert.deepEqual(headGrid('Kestrel_'), a);
  assert.notDeepEqual(headGrid('mossy_tam'), a);
  assert.ok(a.every((c) => /^hsl\(\d+ \d+% \d+%\)$/.test(c)));
});

test('avatar urls only for real uuids and only from this server', () => {
  assert.equal(isAvatarUuid('951cbcc4-f724-455e-a529-b9278e842f6a'), true);
  assert.equal(isAvatarUuid('online:Kestrel_'), false);
  assert.equal(avatarProxyUrl('951cbcc4-f724-455e-a529-b9278e842f6a'), '/api/avatar/951cbcc4-f724-455e-a529-b9278e842f6a');
});

test('the avatar gate opens on a clear 2xx, closes on turned_off, and stays unknown after anything else', async () => {
  const r = (status: number, body = '') => async () => ({ status, text: async () => body });
  assert.equal(await probeAvatarGate('u', r(404)), 'unknown');
  assert.equal(await probeAvatarGate('u', r(200)), 'on');
  assert.equal(await probeAvatarGate('u', r(403, '{"error":"turned_off"}')), 'off');
  assert.equal(await probeAvatarGate('u', r(403, '{"error":"x"}')), 'unknown');
  assert.equal(await probeAvatarGate('u', async () => { throw new Error('down'); }), 'unknown');
});

// ---- copy rules ----

test('the new files hold no em or en dashes', () => {
  const dirp = path.join(here, '..', 'src', 'pages', 'players');
  for (const f of fs.readdirSync(dirp)) {
    const text = fs.readFileSync(path.join(dirp, f), 'utf8');
    assert.ok(!/[\u2013\u2014]/.test(text), f);
  }
  assert.ok(!/[\u2013\u2014]/.test(fs.readFileSync(fileURLToPath(import.meta.url), 'utf8')));
});

test('the server is only called fine when its mods did not drift', () => {
  const ctx = { name: 'x', online: 3, turnedAwayToday: 1, tz: 'UTC' };
  const fine = cantJoinView({ ...clinic[0], vs_known_good: false }, ctx);
  assert.match(fine.verdict, /The server is fine\.$/);
  assert.match(fine.step2, /Nothing needs to change on the server/);
  const drift = cantJoinView({ ...clinic[0], vs_known_good: true }, ctx);
  assert.ok(!/server is fine|Nothing needs/i.test(drift.verdict + drift.step2));
  assert.match(drift.verdict, /changed since the last good baseline/);
});

test('ping over 120 counts strictly above 120', () => {
  const r = buildRoster({ dir: { ...story().dir!, players: [{ ...story().dir!.players[0], online: true, ping: 120 }, { ...story().dir!.players[1], online: true, ping: 121 }] } as never, week: undefined, clinic: [], nowMs: NOW });
  assert.equal(pingStats(r).over, 1);
});

test('modSub names the player from the data, never a fixed name', () => {
  const row = { mod: 'Supplementaries', id: 'supplementaries', server: '3.1.10', theirs: '3.0.4', flag: 'Mismatch' };
  assert.equal(modSub('FridayGuest', row), 'Server has 3.1.10, FridayGuest has 3.0.4');
  const gone = { ...row, theirs: 'None', flag: 'Missing' };
  assert.equal(modSub('Alex_99', gone), 'Server has 3.1.10, Alex_99 has None');
});
