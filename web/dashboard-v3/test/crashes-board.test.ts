import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireActivity, WireCrashes, WireCrashesAcks, WireSamples } from '../src/api/wire.gen';
import {
  backAfter,
  cameBackNote,
  crashTimeline,
  dayLong,
  dayShort,
  clockOf,
  historyView,
  hostMemoryAt,
  occurrenceList,
  repeatView,
  startPathWaits,
} from '../src/pages/crashes/board';
import { crashesSplit } from '../src/pages/crashes/view';

const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const crashes = read('crashes.json') as WireCrashes;
const acks = read('crashes-acks.json') as WireCrashesAcks;
const activity = read('activity.json') as WireActivity;
const Z = 'UTC';
const ms = (iso: string) => Date.parse(iso);
const NOW = ms('2026-10-31T21:46:00Z');
const split = crashesSplit(crashes, acks);
const cardBy = (tag: string) => split.history.find((c) => c.tag === tag)!;

test('clock words follow the board: Fri 30 Oct, 07:44, Fri 30 Oct 07:44', () => {
  assert.equal(dayShort(ms('2026-10-30T07:44:12Z'), Z), 'Fri 30 Oct');
  assert.equal(clockOf(ms('2026-10-30T07:44:12Z'), Z), '07:44');
  assert.equal(dayLong(ms('2026-10-30T07:44:12Z'), Z), 'Fri 30 Oct 07:44');
  assert.equal(clockOf(ms('2026-10-30T00:05:00Z'), Z), '00:05');
  assert.equal(clockOf(ms('2026-10-30T07:44:00Z'), 'Europe/Berlin'), '08:44');
  assert.equal(dayShort(ms('2026-09-05T03:02:00Z'), Z), 'Sat 5 Sep');
});

test('back up time: the first server start after the crash, within a day, from activity events', () => {
  const ev = activity.events;
  assert.equal(backAfter(ev, ms('2026-10-30T07:44:12Z')), ms('2026-10-30T07:47:00Z'));
  assert.equal(backAfter(ev, ms('2026-10-12T20:31:14Z')), ms('2026-10-12T20:34:00Z'));
  assert.equal(backAfter(ev, ms('2026-10-20T21:12:37Z')), ms('2026-10-20T21:15:00Z'));
  assert.equal(backAfter(ev, ms('2026-10-10T04:12:18Z')), ms('2026-10-10T04:15:00Z'));
  // a start more than a day later is not the restart
  assert.equal(backAfter(ev, ms('2026-10-28T00:00:00Z')), undefined);
  assert.equal(backAfter([], ms('2026-10-30T07:44:12Z')), undefined);
  assert.equal(backAfter([{ time: '2026-10-30T07:47:00Z', type: 'crash' }], ms('2026-10-30T07:44:12Z')), undefined);
});

test('crash timeline: ran, down 3 minutes, running again (DeskCrashes create)', () => {
  const t = crashTimeline({ crashMs: ms('2026-10-30T07:44:12Z'), backMs: ms('2026-10-30T07:47:00Z'), tz: Z })!;
  assert.equal(t.title, 'Fri 30 Oct, 07:30 to 08:00');
  assert.equal(t.sub, 'Down for 3 minutes, back at 07:47');
  assert.equal(t.aria, 'The server ran until the crash at 07:44, was down for 3 minutes and was running again at 07:47.');
  assert.deepEqual(t.parts.map((p) => p.minutes), [14, 3, 13]);
  assert.deepEqual(t.parts.map((p) => p.label), ['07:30', '07:44', '07:47']);
  assert.deepEqual(t.parts.map((p) => p.tone), ['ch-players', 'serious-fill', 'ch-players']);
  assert.equal(t.endLabel, '08:00');
  assert.deepEqual(t.legend.map((l) => l.label), ['Running', 'Down']);
});

test('freeze timeline: one tick of 60 s, then down (DeskCrashes hang)', () => {
  const t = crashTimeline({ crashMs: ms('2026-10-10T04:12:18Z'), backMs: ms('2026-10-10T04:15:00Z'), watchdogMs: 60000, tz: Z })!;
  assert.equal(t.title, 'Sat 10 Oct, 04:00 to 04:30');
  assert.equal(t.sub, 'One tick ran for 60 s, then the server was down until 04:15');
  assert.equal(
    t.aria,
    'The server ran until 04:11, froze on one tick for 60 seconds, stopped itself at 04:12 and was running again at 04:15.',
  );
  assert.deepEqual(t.parts.map((p) => p.minutes), [11, 1, 3, 15]);
  assert.deepEqual(t.parts.map((p) => p.label), ['04:00', '', '04:12', '04:15']);
  assert.deepEqual(t.parts.map((p) => p.tone), ['ch-players', 'needs-fill', 'serious-fill', 'ch-players']);
  assert.deepEqual(t.legend.map((l) => l.label), ['Running', 'Frozen, one tick of 60 s', 'Down']);
});

test('timeline says nothing without a restart time, and a long outage says hours', () => {
  assert.equal(crashTimeline({ crashMs: ms('2026-10-30T07:44:12Z'), tz: Z }), undefined);
  assert.equal(crashTimeline({ crashMs: ms('2026-10-30T07:44:12Z'), backMs: ms('2026-10-30T07:44:00Z'), tz: Z }), undefined);
  const t = crashTimeline({ crashMs: ms('2026-10-30T07:44:12Z'), backMs: ms('2026-10-30T09:50:00Z'), tz: Z })!;
  assert.equal(t.sub, 'Down for 2 hours 6 minutes, back at 09:50');
  assert.equal(t.title, 'Fri 30 Oct, 07:30 to 10:00');
  const one = crashTimeline({ crashMs: ms('2026-10-30T07:44:12Z'), backMs: ms('2026-10-30T07:45:00Z'), tz: Z })!;
  assert.equal(one.sub, 'Down for 1 minute, back at 07:45');
});

test('occurrences carry their own back up time and watchdog', () => {
  const chunky = cardBy('Hang');
  const occ = occurrenceList(chunky, activity.events);
  assert.equal(occ.length, 1);
  assert.equal(occ[0]!.backMs, ms('2026-10-10T04:15:00Z'));
  assert.equal(occ[0]!.downMin, 3);
  assert.equal(occ[0]!.watchdogMs, 60000);
});

test('repeat line: Java ran out of heap memory twice in eight days (DeskCrashes oom)', () => {
  const oom = cardBy('Memory');
  const r = repeatView(oom, occurrenceList(oom, activity.events), NOW, Z)!;
  assert.equal(r.title, 'Mon 12 Oct to now');
  assert.equal(r.sub, 'Twice in eight days.');
  assert.equal(r.aria, 'Java ran out of heap memory on Mon 12 Oct at 20:31 and Tue 20 Oct at 21:12.');
  assert.deepEqual(r.markers.map((m) => m.pct), [4.29, 44.62]);
  assert.deepEqual(r.markers.map((m) => m.label), ['12 Oct', '20 Oct']);
  assert.equal(r.endLabel, 'Now');
  assert.deepEqual(r.legend.map((l) => l.label), ['Running', 'Out of memory']);
});

test('repeat line with a third crash today adds "It happened again today at 18:52" (DeskCrashesMany)', () => {
  const oom = cardBy('Memory');
  const third = {
    file: 'crash-2026-10-31_18.52.00-server.txt', time: '2026-10-31T18:52:00Z', acknowledged: false,
    title: 'Java ran out of heap memory again, even with 14 GB',
  };
  const card = { ...oom, occurrences: [third, ...oom.occurrences], count: 3, unreviewed: 1, reviewed: false };
  const r = repeatView(card, occurrenceList(card, activity.events), NOW, Z)!;
  assert.equal(r.sub, '3 times in 19 days.');
  assert.equal(
    r.aria,
    'Java ran out of heap memory on Mon 12 Oct at 20:31 and Tue 20 Oct at 21:12. It happened again today at 18:52.',
  );
  assert.equal(r.markers[2]!.pct, 99.39);
  assert.equal(r.endLabel, '18:52 today');
});

test('a single crash has no repeat line', () => {
  const create = cardBy('Mod');
  assert.equal(repeatView(create, occurrenceList(create, activity.events), NOW, Z), undefined);
});

test('came back note names who reviewed and when it happened again', () => {
  const oom = cardBy('Memory');
  const third = { file: 'crash-2026-10-31_18.52.00-server.txt', time: '2026-10-31T18:52:00Z', acknowledged: false };
  const card = {
    ...oom, occurrences: [third, ...oom.occurrences], reviewed: false, unreviewed: 1,
    cameBack: { by: 'ella', at: '2026-10-22T18:10:00Z' },
  };
  assert.equal(
    cameBackNote(card, NOW, Z),
    'Came back. ella marked this reviewed on Thu 22 Oct, and it happened again today at 18:52.',
  );
  assert.equal(cameBackNote({ ...card, cameBack: undefined }, NOW, Z), undefined);
  assert.equal(
    cameBackNote({ ...card, cameBack: { at: '2026-10-22T18:10:00Z' } }, NOW, Z),
    'Came back. It was marked reviewed on Thu 22 Oct, and it happened again today at 18:52.',
  );
});

test('history, 30 days: the board headline, subline, chart aria, chips and foot', () => {
  const v = historyView({
    cards: split.history, events: activity.events, now: NOW, tz: Z, range: 30,
    kind: 'all', mod: 'all', q: '', status: 'any', sort: 'newest',
  });
  assert.equal(v.headline, '4 crashes from 3 causes');
  assert.equal(v.subline, 'In the last 30 days. 12 minutes down in total. Last one Fri 30 Oct 07:44.');
  assert.equal(
    v.chartAria,
    'Crashes in the last 30 days: Sat 10 Oct server froze, Mon 12 Oct out of memory, Tue 20 Oct out of memory, Fri 30 Oct mod crash.',
  );
  assert.deepEqual(v.chips.map((c) => [c.label, c.n]), [['All', 4], ['Mod crash', 1], ['Out of memory', 2], ['Server froze', 1]]);
  assert.equal(v.rows.length, 3);
  assert.equal(v.listFoot, 'Showing 3 of 3 causes. 1 older, pick 90 days to see them.');
  assert.equal(v.days.length, 30);
  assert.equal(v.days.filter((d) => d.segs.length > 0).length, 4);
  assert.equal(v.days[29]!.today, true);
  const create = v.days.find((d) => d.segs.length > 0 && d.key.endsWith('-10-30'))!;
  assert.deepEqual(create.segs, ['open']);
});

test('history day labels: weekdays for 7, Mondays and today for 30, month starts and today for 90', () => {
  const base = { cards: split.history, events: activity.events, now: NOW, tz: Z, kind: 'all' as const, mod: 'all', q: '', status: 'any' as const, sort: 'newest' as const };
  const seven = historyView({ ...base, range: 7 });
  assert.deepEqual(seven.days.map((d) => d.label), ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']);
  const thirty = historyView({ ...base, range: 30 });
  assert.equal(thirty.days[29]!.label, '31');
  assert.ok(thirty.days.filter((d) => d.label !== '').length >= 4);
  const ninety = historyView({ ...base, range: 90 });
  assert.equal(ninety.days.length, 90);
  assert.ok(ninety.days.some((d) => d.label === 'Sep'));
  assert.ok(ninety.days.some((d) => d.label === 'Oct'));
  assert.equal(ninety.days[89]!.label, '31');
});

test('history, 90 days: the older group joins and the foot has nothing older', () => {
  const v = historyView({
    cards: split.history, events: activity.events, now: NOW, tz: Z, range: 90,
    kind: 'all', mod: 'all', q: '', status: 'any', sort: 'newest',
  });
  assert.equal(v.headline, '5 crashes from 4 causes');
  assert.equal(v.listFoot, 'Showing 4 of 4 causes.');
});

test('type filter dims the other crashes in the chart and narrows the list', () => {
  const v = historyView({
    cards: split.history, events: activity.events, now: NOW, tz: Z, range: 30,
    kind: 'mem', mod: 'all', q: '', status: 'any', sort: 'newest',
  });
  assert.equal(v.rows.length, 1);
  assert.equal(v.rows[0]!.times, 2);
  const segs = v.days.flatMap((d) => d.segs);
  assert.equal(segs.filter((s) => s === 'dim').length, 2);
  assert.equal(segs.filter((s) => s !== 'dim').length, 2);
  assert.equal(v.listFoot, 'Showing 1 of 3 causes. 1 older, pick 90 days to see them.');
});

test('history rows: times in range, last date, needs you, and sort by downtime', () => {
  const v = historyView({
    cards: split.history, events: activity.events, now: NOW, tz: Z, range: 30,
    kind: 'all', mod: 'all', q: '', status: 'any', sort: 'down',
  });
  const oom = v.rows.find((r) => r.tag === 'Memory')!;
  assert.equal(oom.times, 2);
  assert.equal(oom.last, '20 Oct');
  assert.equal(oom.downMin, 6);
  assert.equal(v.rows[0]!.tag, 'Memory');
  const create = v.rows.find((r) => r.tag === 'Mod')!;
  assert.equal(create.needsYou, true);
  assert.equal(create.times, 1);
  assert.deepEqual(oom.timesList.map((t) => [t.when, t.back]), [
    ['Tue 20 Oct 21:12', 'Back at 21:15, 3 minutes down'],
    ['Mon 12 Oct 20:31', 'Back at 20:34, 3 minutes down'],
  ]);
});

test('empty history says so, with the range and the filter words', () => {
  const base = { cards: [], events: [], now: NOW, tz: Z, range: 30 as const, kind: 'all' as const, mod: 'all', q: '', status: 'any' as const, sort: 'newest' as const };
  const none = historyView(base);
  assert.equal(none.headline, 'No crashes');
  assert.equal(none.subline, 'In the last 30 days.');
  assert.equal(none.emptyText, 'No crashes in the last 30 days.');
  assert.equal(none.chartAria, 'No crashes in the last 30 days.');
  const filtered = historyView({ ...base, q: 'zzz' });
  assert.equal(filtered.emptyText, 'No crash matches these filters.');
});

test('host memory at the crash comes from the sample nearest before it, never invented', () => {
  const t0 = ms('2026-10-31T03:02:00Z');
  const pt = (iso: string, v: number) => ({ t: iso, v });
  const samples = {
    mem_total_gb: [pt('2026-10-31T03:00:00Z', 24), pt('2026-10-31T03:05:00Z', 24)],
    mem_used_gb: [pt('2026-10-31T03:00:00Z', 14.6), pt('2026-10-31T03:05:00Z', 12)],
    mem_available_gb: [pt('2026-10-31T03:00:00Z', 9.4), pt('2026-10-31T03:05:00Z', 12)],
  } as unknown as WireSamples;
  const h = hostMemoryAt(samples, t0, Z)!;
  assert.equal(h.title, 'Host memory at 03:02, 24 GB');
  assert.equal(h.sub, '14.6 GB was in use. 9.4 GB was left.');
  assert.equal(h.aria, 'At 03:02 the host had 24 GB. 14.6 GB was in use and 9.4 GB was left.');
  assert.deepEqual(h.segments.map((s) => [s.label, s.value]), [['In use', 14.6], ['Left', 9.4]]);
  assert.equal(hostMemoryAt(samples, ms('2026-10-30T03:02:00Z'), Z), undefined);
  assert.equal(hostMemoryAt({} as WireSamples, t0, Z), undefined);
  assert.equal(hostMemoryAt(undefined, t0, Z), undefined);
});

test('the start failure phase path waits for data the server does not send', () => {
  assert.match(startPathWaits, /NEEDS DATA/);
});
