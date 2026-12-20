import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireActivity } from '../src/api/wire.gen';
import {
  ACTIVITY_KIND_ORDER,
  DEFAULT_SELECTED_KINDS,
  buildActivityView,
  pairPlayerSessions,
  rangeToHours,
  summarizeDayRows,
  type ActivityKind,
} from '../src/pages/activity/view';

const rawActivity = JSON.parse(
  readFileSync(new URL('../mock/routes/activity.json', import.meta.url), 'utf8'),
) as WireActivity;

const NOW = new Date('2026-10-31T21:46:00Z');
const ALL_KINDS = Object.fromEntries(ACTIVITY_KIND_ORDER.map((k) => [k, true])) as Record<ActivityKind, boolean>;
const NO_DASH_RE = /[\u2013\u2014]/;

function filterByHours(doc: WireActivity, hours: number): WireActivity {
  const cutoff = NOW.getTime() - hours * 3_600_000;
  return {
    ...doc,
    hours,
    events: doc.events.filter((e) => Date.parse(e.time) >= cutoff),
    incident_stories: doc.incident_stories.filter((s) => Date.parse(s.ended_at ?? s.started_at ?? '') >= cutoff),
  };
}

test('rangeToHours maps 24h, 7d, 30d to 24, 168, 720', () => {
  assert.equal(rangeToHours('24h'), 24);
  assert.equal(rangeToHours('7d'), 168);
  assert.equal(rangeToHours('30d'), 720);
});

test('pairPlayerSessions pairs join and leave into durations and keeps open joins without inventing reasons', () => {
  // Sat 31 Oct only: the mock now carries 30 days of sessions for the same players.
  const todayEvents = rawActivity.events.filter((e) => e.time.startsWith('2026-10-31'));
  const rows = pairPlayerSessions(todayEvents, NOW.toISOString(), { timeZone: 'UTC' });

  const saffron = rows.find((r) => r.who === 'Saffron_K');
  assert.ok(saffron);
  assert.equal(saffron.title, 'Saffron_K played 07:30 to 08:15');
  assert.equal(saffron.right, '45m');

  const halcyon = rows.find((r) => r.who === 'Halcyon_');
  assert.ok(halcyon);
  assert.equal(halcyon.title, 'Halcyon_ played 19:13 to 21:44');
  assert.equal(halcyon.right, '2h 31m');

  const bramble = rows.filter((r) => r.who === 'Bramblewick');
  assert.equal(bramble.length, 2);
  assert.ok(bramble.some((r) => r.title === 'Bramblewick played 19:58 to 21:39' && r.right === '1h 41m'));
  assert.ok(bramble.some((r) => r.title === 'Bramblewick on since 21:42' && r.right === 'on now'));

  const ella = rows.find((r) => r.who === 'ella');
  assert.ok(ella);
  assert.equal(ella.title, 'ella on since 16:44');
  assert.equal(ella.right, 'on now');

  const serialized = JSON.stringify(rows);
  assert.doesNotMatch(serialized, /timed out|cut off/i);
  assert.doesNotMatch(serialized, NO_DASH_RE);
});

test('pairPlayerSessions handles orphan leaves, missing player field, and one-by-one mode', () => {
  const events: WireActivity['events'] = [
    { time: '2026-10-31T10:00:00Z', type: 'player_leave', detail: 'OrphanPlayer left the game', source: 'scan' },
    { time: '2026-10-31T11:00:00Z', type: 'player_join', detail: 'NoFieldPlayer joined the game', source: 'scan' },
  ];

  const folded = pairPlayerSessions(events, NOW.toISOString(), { timeZone: 'UTC' });
  assert.equal(folded.length, 2);
  assert.ok(folded.some((r) => r.who === 'OrphanPlayer' && r.title === 'OrphanPlayer left'));
  assert.ok(folded.some((r) => r.who === 'NoFieldPlayer' && r.title === 'NoFieldPlayer on since 11:00'));

  const oneByOne = pairPlayerSessions(events, NOW.toISOString(), { foldSessions: false, timeZone: 'UTC' });
  assert.equal(oneByOne.length, 2);
  assert.ok(oneByOne.some((r) => r.title === 'OrphanPlayer left'));
  assert.ok(oneByOne.some((r) => r.title === 'NoFieldPlayer joined'));
});

test('unchecked type toggles fold into routineRows and Also this day summary per day', () => {
  const data7d = filterByHours(rawActivity, 168);
  const view = buildActivityView(
    data7d,
    {
      range: '7d',
      selectedKinds: { ...DEFAULT_SELECTED_KINDS },
      query: '',
      player: '',
      dayKey: null,
      foldSessions: true,
    },
    NOW,
    'UTC',
  );

  const today = view.days.find((d) => d.label === 'Today');
  assert.ok(today);
  assert.ok(today.rows.some((r) => r.kind === 'problems'));
  assert.ok(today.rows.every((r) => r.kind !== 'players' && r.kind !== 'commands' && r.kind !== 'backups'));
  assert.ok(today.routineRows.some((r) => r.kind === 'players'));
  assert.ok(today.routineRows.some((r) => r.kind === 'commands'));
  assert.ok(today.routineRows.some((r) => r.kind === 'backups'));
  assert.match(today.routineSummary, /^Also this day:/);
  assert.match(today.routineSummary, /session/);
  assert.match(today.routineSummary, /command/);
  assert.match(today.routineSummary, /backup/);
});

test('dailyBars returns 7 bars for 7d, 30 bars for 30d, and 0 bars for 24h, oldest-first', () => {
  const v24 = buildActivityView(
    filterByHours(rawActivity, 24),
    { range: '24h', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.equal(v24.dailyBars.length, 0);

  const v7 = buildActivityView(
    filterByHours(rawActivity, 168),
    { range: '7d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.equal(v7.dailyBars.length, 7);
  assert.equal(v7.dailyBars[0]?.dayKey, '2026-10-25');
  assert.equal(v7.dailyBars[6]?.dayKey, '2026-10-31');
  assert.ok((v7.dailyBars[6]?.total ?? 0) > 0);

  const v30 = buildActivityView(
    rawActivity,
    { range: '30d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.equal(v30.dailyBars.length, 30);
  assert.equal(v30.dailyBars[0]?.dayKey, '2026-10-02');
  assert.equal(v30.dailyBars[29]?.dayKey, '2026-10-31');
});

test('incident_stories map cleanly with deep links and day grouping labels match Today, Yesterday, This week, dates', () => {
  const view = buildActivityView(
    rawActivity,
    { range: '30d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );

  assert.equal(view.stories.length, 1);
  const story = view.stories[0]!;
  assert.equal(story.id, 'story-2026-10-30T07-44-12Z');
  assert.deepEqual(story.domains, ['crashes', 'server']);
  assert.deepEqual(story.ruleMatches, ['RULE_CRASH_RECOVERY']);
  assert.match(story.narrative, /Create contraption/);
  assert.equal(story.events[0]?.href, '?tab=crashes&view=review&group=crash-2026-10-30_07.44.12-server.txt');
  assert.equal(story.events[1]?.href, '?tab=startup');

  const labels = view.days.map((d) => d.label);
  assert.equal(labels[0], 'Today');
  assert.equal(labels[1], 'Yesterday');
  assert.ok(labels.some((l) => l.startsWith('This week')));
  assert.ok(labels.includes('20 Oct'));
  assert.ok(labels.includes('12 Oct'));
  assert.ok(labels.includes('10 Oct'));

  const yesterday = view.days.find((d) => d.label === 'Yesterday');
  const crashRow = yesterday?.rows.find((r) => r.kind === 'crashes');
  assert.ok(crashRow);
  assert.ok(crashRow.lines.some((l) => l.includes('crash-2026-10-30_07.44.12-server.txt')));
});

test('stripped empty WireActivity and missing optional fields degrade safely with zero NaN, undefined, or em/en dashes', () => {
  const empty: WireActivity = { count: 0, hours: 24, events: [], incident_stories: [] };
  const emptyView = buildActivityView(
    empty,
    { range: '24h', selectedKinds: { ...DEFAULT_SELECTED_KINDS }, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.equal(emptyView.days.length, 0);
  assert.equal(emptyView.stories.length, 0);
  assert.equal(emptyView.playersList.length, 0);
  assert.match(emptyView.headline, /^In the last 24 hours:/);

  const sparse: WireActivity = {
    count: 2,
    hours: 168,
    events: [
      { time: 'not-a-date', type: 'unknown_event', detail: '', source: '' },
      { time: '2026-10-30T07:44:12Z', type: 'oom', detail: 'Out of memory', source: 'report' },
    ],
    incident_stories: [{}],
  };
  const sparseView = buildActivityView(
    sparse,
    { range: '7d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  const json = JSON.stringify(sparseView) + JSON.stringify(emptyView);
  assert.ok(!json.includes('NaN'), 'no NaN anywhere');
  assert.ok(!json.includes('undefined'), 'no literal undefined strings');
  assert.doesNotMatch(json, NO_DASH_RE);
});

test('query, player, dayKey filters and zero-selected-kinds fold behavior', () => {
  const viewByPlayer = buildActivityView(
    rawActivity,
    { range: '30d', selectedKinds: ALL_KINDS, query: '', player: 'ella', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.ok(viewByPlayer.days.length > 0);
  for (const d of viewByPlayer.days) {
    for (const r of [...d.rows, ...d.routineRows]) {
      assert.equal(r.who, 'ella');
    }
  }

  const viewByQuery = buildActivityView(
    rawActivity,
    { range: '30d', selectedKinds: ALL_KINDS, query: 'jei', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.equal(viewByQuery.days.length, 1);
  assert.equal(viewByQuery.days[0]?.dayKey, '2026-10-26');

  const viewByDay = buildActivityView(
    rawActivity,
    { range: '7d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: '2026-10-30', foldSessions: true },
    NOW,
    'UTC',
  );
  assert.equal(viewByDay.days.length, 1);
  assert.equal(viewByDay.days[0]?.dayKey, '2026-10-30');
  assert.equal(viewByDay.activeDayLabel, 'Fri 30 Oct');

  const nonePicked = Object.fromEntries(ACTIVITY_KIND_ORDER.map((k) => [k, false])) as Record<ActivityKind, boolean>;
  const foldedAll = buildActivityView(
    rawActivity,
    { range: '7d', selectedKinds: nonePicked, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.equal(foldedAll.anyKindSelected, false);
  assert.ok(foldedAll.days.every((d) => d.rows.length === 0 && d.routineRows.length > 0));
});

test('pairPlayerSessions handles consecutive joins without an intervening leave', () => {
  const events: WireActivity['events'] = [
    { time: '2026-10-31T10:00:00Z', type: 'player_join', player: 'Alex', detail: 'Alex joined the game', source: 'scan' },
    { time: '2026-10-31T12:00:00Z', type: 'player_join', player: 'Alex', detail: 'Alex joined the game', source: 'scan' },
  ];
  const rows = pairPlayerSessions(events, NOW.toISOString(), { timeZone: 'UTC' });
  assert.equal(rows.length, 2);
  assert.ok(rows.some((r) => r.title === 'Alex joined' && r.note === 'no leave recorded'));
  assert.ok(rows.some((r) => r.title === 'Alex on since 12:00' && r.right === 'on now'));
});

test('summarizeDayRows uses KIND_META singular/plural labels in ACTIVITY_KIND_ORDER without saying server(s)', () => {
  const empty = summarizeDayRows([]);
  assert.equal(empty.text, 'nothing of the picked types');
  assert.equal(empty.tone, 'neutral');

  const mixed = summarizeDayRows([
    {
      id: '1', time: '2026-10-31T03:00:00Z', clock: '03:00', dayKey: '2026-10-31',
      kind: 'server', tag: 'Server', tone: 'ink', title: 'Server started', lines: [], sourceText: 'From latest.log',
    },
    {
      id: '2', time: '2026-10-31T04:00:00Z', clock: '04:00', dayKey: '2026-10-31',
      kind: 'server', tag: 'Server', tone: 'ink', title: 'Server stopped cleanly', lines: [], sourceText: 'From latest.log',
    },
    {
      id: '3', time: '2026-10-31T05:00:00Z', clock: '05:00', dayKey: '2026-10-31',
      kind: 'crashes', tag: 'Crash', tone: 'serious', title: 'Crash', lines: [], sourceText: 'From crash report',
    },
  ]);
  assert.equal(mixed.text, '1 crash · 2 starts and stops');
  assert.equal(mixed.tone, 'serious');
});

test('pairPlayerSessions breaks equal-timestamp ties by placing player_join before player_leave', () => {
  const events: WireActivity['events'] = [
    { time: '2026-10-31T10:00:00Z', type: 'player_leave', player: 'TiePlayer', detail: 'TiePlayer left the game', source: 'scan' },
    { time: '2026-10-31T10:00:00Z', type: 'player_join', player: 'TiePlayer', detail: 'TiePlayer joined the game', source: 'scan' },
  ];
  const rows = pairPlayerSessions(events, NOW.toISOString(), { timeZone: 'UTC' });
  assert.equal(rows.length, 1);
  assert.equal(rows[0]?.title, 'TiePlayer played 10:00 to 10:00');
  assert.equal(rows[0]?.right, '0m');
});

test('buildActivityView subline names the newest outside folder change regardless of input event order', () => {
  const oldestFirst: WireActivity = {
    count: 2,
    hours: 168,
    events: [
      { time: '2026-10-26T10:14:00Z', type: 'mod_jar_added', detail: 'mods/a.jar', path: 'mods/a.jar', source: 'scan' },
      { time: '2026-10-28T18:09:00Z', type: 'mod_jar_updated', detail: 'mods/b.jar', path: 'mods/b.jar', source: 'scan' },
    ],
    incident_stories: [],
  };
  const view = buildActivityView(
    oldestFirst,
    { range: '7d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.match(view.subline, /2 folder changes \(latest 28 Oct\) happened outside WatchTower\./);
});

test('buildActivityView preserves acronyms like AE2 in subline and keeps same-day wording when folder changes share a date', () => {
  const sample: WireActivity = {
    count: 3,
    hours: 168,
    events: [
      { time: '2026-10-31T20:00:00Z', type: 'lag_incident', detail: 'AE2 network tick spike', source: 'scan' },
      { time: '2026-10-28T18:09:00Z', type: 'mod_jar_updated', detail: 'mods/a.jar', path: 'mods/a.jar', source: 'scan' },
      { time: '2026-10-28T18:11:00Z', type: 'config_changed', detail: 'config/a.toml', path: 'config/a.toml', source: 'scan' },
    ],
    incident_stories: [],
  };
  const view = buildActivityView(
    sample,
    { range: '7d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  assert.match(view.subline, /Newest problem: AE2 network tick spike, today 20:00\./);
  assert.match(view.subline, /2 folder changes on 28 Oct happened outside WatchTower\./);
});



test('a start-up re-save line stays out of the list and a jar update line reads plainly', () => {
  const doc: WireActivity = {
    count: 2,
    hours: 168,
    events: [
      {
        time: '2026-10-28T18:12:40Z',
        type: 'config_resaved',
        detail: 'Mods re-saved 16 config files at start, nothing changed',
        source: 'scan',
        evidence: [{ quote: 'config/terrablender.toml' }],
      },
      {
        time: '2026-10-28T18:12:40Z',
        type: 'mod_jar_updated',
        detail: 'watchtower-neoforge 1.0.0-beta.1 → 1.0.0-beta.2',
        path: 'watchtower-neoforge-1.0.0-beta.2+mc1.21.jar',
        source: 'scan',
      },
    ],
    incident_stories: [],
  } as unknown as WireActivity;
  const view = buildActivityView(
    doc,
    { range: '30d', selectedKinds: ALL_KINDS, query: '', player: '', dayKey: null, foldSessions: true },
    NOW,
    'UTC',
  );
  const rows = view.days.flatMap((d) => d.rows);
  assert.equal(rows.some((r) => r.title.startsWith('Mods re-saved')), false);
  assert.equal(rows.length, 1);
  assert.ok(rows.some((r) => r.title === 'Updated watchtower-neoforge 1.0.0-beta.1 → 1.0.0-beta.2'));
});
