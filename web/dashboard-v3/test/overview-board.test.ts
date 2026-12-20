import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireIssuesAcks, WireLive, WireOpsCache, WireOverviewMeta, WirePerformanceDashboard, WireWeeklyDigest } from '../src/api/wire.gen';
import { overviewView, type OverviewView } from '../src/pages/overview/view';

// F2 Task 3: the Overview cards carry the DeskOverview board words and numbers, from the preview fixtures.
const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const meta = read('overview-meta.json') as WireOverviewMeta;
const live = read('live.json') as WireLive;
const ops = read('ops-cache.json') as WireOpsCache;
const digest = read('weekly-digest.json') as WireWeeklyDigest;
const acks = read('issues-acks.json') as WireIssuesAcks;
const perf = read('performance-dashboard.json') as WirePerformanceDashboard;
const NOW = new Date('2026-10-31T21:46:00Z');

const view = (over: Partial<Parameters<typeof overviewView>[0]> = {}): OverviewView =>
  overviewView({ meta, live, ops, digest, acks, perf, ...over }, NOW, 'UTC');

test('Storage: board words, the five way disk bar and its spoken label', () => {
  const s = view().cards.storage!;
  assert.equal(s.sub, "About 19 days left at today's rate");
  assert.equal(s.totalGb, 1000);
  assert.equal(s.runwayText, '19 days');
  assert.deepEqual(s.bar!.segments.map((x) => [x.label, x.value]), [
    ['Backups', 158.9],
    ['World', 46.2],
    ['Rest of the server', 7.4],
    ['Other files', 400.5],
    ['Free', 387],
  ]);
  assert.equal(
    s.bar!.aria,
    'Disk of 1,000 GB: backups 158.9 GB, world 46.2 GB, rest of the server 7.4 GB, other files 400.5 GB, free 387 GB',
  );
  assert.equal(s.bar!.caption, 'Disk, 1,000 GB · Backups, world, other files and free space');
  assert.equal(Math.round(s.bar!.segments.reduce((a, x) => a + x.value, 0)), 1000);
});

test('Storage: no total or no free number means no bar, never a guess', () => {
  const noTotal = { ...live, latest: { ...live.latest, disk_total_gb: undefined }, storage: { ...live.storage, total_gb: undefined } } as WireLive;
  const s = view({ live: noTotal }).cards.storage!;
  assert.equal(s.bar, null);
  assert.equal(s.totalGb, null);
});

test('Last start: took, change over the usual, slowest, and the five segment bar', () => {
  const l = view().cards.lastStart!;
  assert.equal(l.sub, 'Fri 07:47 after the crash');
  assert.equal(l.took.value, '142 s');
  assert.equal(l.took.note, 'Fri 07:47');
  assert.deepEqual(l.change, { value: '+13.0 s', note: 'over the usual 129 s' });
  assert.equal(l.slowestTile?.value, '41.6 s');
  assert.equal(l.slowestTile?.note, 'Mod construct');
  assert.equal(l.bar!.caption, 'Where the 142 s went');
  assert.deepEqual(l.bar!.segments.map((x) => [x.label, x.value]), [
    ['Mod construct', 41.6],
    ['Registry freeze', 27.3],
    ['Common setup', 22.8],
    ['Datapack / loot load', 33.1],
    ['Server start', 17.2],
  ]);
  assert.equal(
    l.bar!.aria,
    'Start took 142 seconds: mod construct 41.6, registry freeze 27.3, common setup 22.8, datapack and loot load 33.1, server start 17.2',
  );
});

test('Last start: fewer than three starts leaves the change tile out', () => {
  const one = { ...ops, startup_profile: { ...ops.startup_profile, boot_history: ops.startup_profile!.boot_history!.slice(-2) } } as WireOpsCache;
  const l = view({ ops: one }).cards.lastStart!;
  assert.equal(l.change, null);
});

test('Pregen jobs: board rows, spoken labels and the next and last done tiles', () => {
  const p = view().cards.pregen!;
  assert.equal(p.sub, 'Two jobs running in the background');
  assert.equal(p.running, 2);
  assert.deepEqual(p.nextDone, { value: '5h 12m', note: 'Distant Horizons' });
  assert.deepEqual(p.allDone, { value: '7d 8h', note: 'Chunky' });
  assert.deepEqual(p.jobs.map((j) => [j.label, j.dim, j.pctText, j.etaText]), [
    ['Chunky', 'Overworld', '43.5%', 'About 7 days 8 hours left'],
    ['Distant Horizons', 'LODs', '21.8%', 'About 5 hours 12 minutes left'],
  ]);
  assert.equal(p.jobs[0]!.aria, 'Chunky Overworld, 43.5% done, About 7 days 8 hours left');
  assert.equal(p.jobs[1]!.aria, 'Distant Horizons LODs, 21.8% done, About 5 hours 12 minutes left');
});

test('Pregen jobs: one job has no all done tile', () => {
  const one = { ...live, dh_pregen: undefined } as WireLive;
  const p = view({ live: one }).cards.pregen!;
  assert.equal(p.sub, 'One job running in the background');
  assert.equal(p.allDone, null);
  assert.equal(p.nextDone?.note, 'Chunky');
});

test('Backups: the Ironvale fixture reads OK with an age, a 14 day strip and one detail line', () => {
  const b = view().cards.backups!;
  assert.equal(b.state, 'ok');
  assert.equal(b.word, 'OK');
  assert.equal(b.answer, 'Last backup 18 hours ago. Backups count as late after 1 day.');
  assert.deepEqual(b.big, { value: '18', unit: 'hours old', serious: false });
  assert.equal(b.strip?.cells.length, 14);
  assert.equal(b.strip?.from, '18 Oct');
  assert.equal(b.strip?.cells[13]!.today, true);
  assert.equal(b.strip?.cells[13]!.aria, 'Sat 31 Oct, today, 18.4 GB');
  assert.equal(b.strip?.count, '7 backups');
  assert.match(b.detail, /^Last one: today 03:00, 18\.4 GB\. Checked: every file in the archive is listed\.$/);
});

test('Backups: there is no Next tile and no day picker, no route sends a schedule', () => {
  const b = view().cards.backups!;
  assert.ok(!JSON.stringify(b).includes('Next'));
  assert.ok(!('week' in b) && !('lateAfter' in b));
});

test('This week: tick bars, budget, crash flag and the four tiles', () => {
  const w = view().cards.thisWeek!;
  assert.equal(w.chart!.label, 'Average tick time per day in ms');
  assert.deepEqual(w.chart!.days.map((p) => [p.day, p.ms]), [
    ['Sun', 28], ['Mon', 30], ['Tue', 29], ['Wed', 31], ['Thu', 33], ['Fri', 29], ['Sat', 37],
  ]);
  assert.deepEqual(w.chart!.budget, { value: 50, unit: 'ms' });
  assert.equal(w.chart!.days[5]!.flag, 'Crash on Friday');
  assert.equal(w.chart!.days[5]!.mark, 'crash');
  assert.equal(w.chart!.days[0]!.flag, undefined);
  assert.equal(w.chart!.yMax, 50);
  assert.equal(w.chart!.showBudget, true);
  assert.equal(w.chart!.caption, 'Average tick time per day, ms · Sun 25 to Sat 31 Oct');
  assert.deepEqual(w.stats.map((t) => [t.label, t.value, t.note]), [
    ['Crashes', '1', 'Fri 07:44'],
    ['Average tick', '31 ms', 'budget 50 ms'],
    ['Busiest day', '37 ms', 'today'],
    ['Mods', '146', '3 updated'],
  ]);
  assert.equal(w.stats[0]!.tone, 'serious');
  assert.equal(w.verdict, '1 crash report needs a look');
  assert.equal(w.statusWord, 'Critical');
});

test('This week: without the performance route the tiles stay and the chart waits', () => {
  const w = view({ perf: undefined }).cards.thisWeek!;
  assert.equal(w.chart, null);
  assert.equal(w.stats.find((t) => t.label === 'Busiest day'), undefined);
  assert.equal(w.stats.find((t) => t.label === 'Average tick')?.value, '31 ms');
});

test('This week: a day over budget is named in the verdict when no crash needs a look', () => {
  const hot = { ...perf, daily_series: perf.daily_series.map((d, i) => (i === 6 ? { ...d, mspt_avg: 61 } : d)) } as WirePerformanceDashboard;
  const quiet = { ...meta, scorecard: { ...meta.scorecard, crashes: { ...meta.scorecard!.crashes, unreviewed: 0 } } } as WireOverviewMeta;
  const w = view({ perf: hot, meta: quiet, digest: { ...digest, history: [{ ...digest.history[0]!, crashes: { count: 0 } }] } }).cards.thisWeek!;
  assert.equal(w.verdict, 'Tick time went over the 50 ms budget on Sat.');
  assert.equal(w.statusWord, 'Watch');
  assert.equal(w.stats.find((t) => t.label === 'Busiest day')?.value, '61 ms');
});

test('Restart advice: best time, then why not now from the players blocker', () => {
  const r = view().plate.restart!;
  assert.equal(r.line, 'Best time to restart: Sun 04:00. Not now, 27 players are on.');
});

function allText(v: unknown): string {
  return JSON.stringify(v);
}

test('every new string is free of undefined, NaN and dashes', () => {
  const v = view();
  const strings: string[] = [];
  const walk = (x: unknown) => {
    if (typeof x === 'string') strings.push(x);
    else if (Array.isArray(x)) x.forEach(walk);
    else if (x && typeof x === 'object') Object.values(x).forEach(walk);
  };
  walk(v.cards);
  for (const s of strings) assert.ok(!new RegExp(`undefined|NaN|[${String.fromCharCode(0x2013, 0x2014)}]`).test(s), `bad string: ${s}`);
});
