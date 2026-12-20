import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireSamples } from '../src/api/wire.gen';
import { buildLiveView, buildRowsForSeries, formatSpan, windowCoverageNote, type MergedSample } from '../src/pages/live/view';
import { CRASH_TIMELINE_MS, crashTimeline, oldCrashMeta } from '../src/pages/issues/board';
import { historyBanner, modLogLine } from '../src/pages/insights/view';
import { CRASH_ACTION, looksLikeExceptionLine } from '../src/pages/issues/view';
import { defaultEngine } from '../src/pages/setup/wizardState';
import { tagFor } from '../src/pages/setup/StepHistory';
import { discoveryReducer, modrinthLine } from '../src/pages/setup/setupView';
import { railFooter } from '../src/app/railFooter';

const Z = 'UTC';
const ms = (iso: string) => Date.parse(iso);

// ---- A6: sparse series survive thinning ----
test('a sparse series keeps its points when the busy series is thinned', () => {
  const pts: MergedSample[] = [];
  for (let i = 0; i < 3000; i++) {
    const p: MergedSample = { ms: 1_000_000 + i * 1000, mspt: 20 };
    if (i % 30 === 0) p.disk_use_pct = 50 + (i % 7);
    pts.push(p);
  }
  const rows = buildRowsForSeries(pts, 160, 3_000_000, Z, (p) => ({ disk_use_pct: p.disk_use_pct }));
  assert.equal(rows.length, 100);
  assert.ok(rows.every((r) => typeof r.disk_use_pct === 'number'));
  // The old way (thin first, then pick) would have kept about 160 / 30 points.
  const busy = buildRowsForSeries(pts, 160, 3_000_000, Z, (p) => ({ mspt: p.mspt }));
  assert.equal(busy.length, 160);
});

test('a card with no points anywhere says it is not reported on this host', () => {
  const t0 = Date.parse('2026-10-31T21:00:00Z');
  const samples = {
    tps: [{ t: new Date(t0).toISOString(), v: 20 }],
    mspt: [{ t: new Date(t0).toISOString(), v: 30 }],
  } as unknown as WireSamples;
  const v = buildLiveView({ samples, windowId: '1h', customRange: null, clockMs: t0 + 60_000 });
  // No activity on the host: the Disk slot is the space card (A4), and it says so when space is missing too.
  const disk = v.hostCards.find((c) => c.id === 'disk_space')!;
  assert.equal(disk.unavailableReason, 'Not reported on this host');
  assert.equal(v.hostCards.find((c) => c.id === 'disk_io'), undefined);
  assert.equal(v.hostCards.find((c) => c.id === 'disk_free'), undefined);
});

// ---- A11: window note ----
test('window note says how far back the history really goes', () => {
  const end = ms('2026-12-14T23:50:00Z');
  const start = end - 6 * 3600_000;
  const first = ms('2026-12-14T21:40:00Z');
  assert.equal(formatSpan(end - first), '2 h 10 m');
  assert.equal(windowCoverageNote(first, start, end, Z), 'Showing 2 h 10 m, all the history so far (since 21:40)');
  assert.equal(windowCoverageNote(start - 1000, start, end, Z), null);
  assert.equal(windowCoverageNote(null, start, end, Z), null);
  assert.equal(formatSpan(45 * 60_000), '45 m');
  assert.equal(formatSpan(27 * 3600_000), '1 d 3 h');
});

// ---- A12: Insights history banner ----
test('history banner shows under three days and hides after', () => {
  const now = ms('2026-12-14T12:00:00Z');
  assert.equal(
    historyBanner('2026-12-14T03:00:00Z', true, now),
    'WatchTower has 9 hours of history. Insights get useful after about 3 days.',
  );
  assert.equal(historyBanner('2026-12-14T11:30:00Z', true, now), 'WatchTower has less than an hour of history. Insights get useful after about 3 days.');
  assert.equal(historyBanner('2026-12-12T12:00:00Z', true, now), 'WatchTower has 2 days of history. Insights get useful after about 3 days.');
  assert.equal(historyBanner('2026-12-11T12:00:00Z', true, now), null);
  assert.equal(historyBanner('2026-12-14T03:00:00Z', false, now), null);
  assert.equal(historyBanner(undefined, true, now), 'WatchTower has less than an hour of history. Insights get useful after about 3 days.');
});

// ---- A13 ----
test('mod log lines are short and carry no resource names', () => {
  const m = {
    mod_id: 'railways',
    title: 'Create: Steam n Rails — 492 log errors (recipe format)',
    top_category: 'recipe_format',
  };
  assert.equal(modLogLine(m), 'railways: 492 data files failed to load');
  assert.equal(modLogLine({ mod_id: 'x', title: 'X — 1 log error (loot)', top_category: 'loot_parse' }), 'x: 1 data file failed to load');
  assert.equal(modLogLine({ mod_id: 'kube', title: 'KubeJS — 12 log errors (script)', top_category: 'kubejs_script' }), 'kube: 12 log errors, script errors');
  assert.equal(modLogLine({ mod_id: 'm', title: 'weird', top_category: 'logger_error' }), 'm: errors in the log');
});

// ---- A14 ----
test('an old crash gets no timeline and a "From" line', () => {
  const crash = ms('2026-11-25T07:44:00Z');
  const now = ms('2026-12-14T00:19:00Z');
  assert.equal(crashTimeline({ crashMs: crash, tz: Z, nowMs: now }), undefined);
  assert.equal(oldCrashMeta(crash, now, Z), 'From 25 Nov, not reviewed yet');
  assert.equal(oldCrashMeta(now - CRASH_TIMELINE_MS + 60_000, now, Z), undefined);
});

test('a recent crash with a later server start shows how long it was down', () => {
  const crash = ms('2026-12-14T00:10:00Z');
  const restart = ms('2026-12-14T00:19:00Z');
  const t = crashTimeline({ crashMs: crash, restartMs: restart, tz: Z, nowMs: ms('2026-12-14T00:30:00Z') })!;
  assert.equal(t.sub, 'Down for 9 minutes, until the restart at 00:19');
});

test('the raw exception line is not the action', () => {
  assert.equal(looksLikeExceptionLine('java.lang.IllegalStateException: Chunky is not loaded.'), true);
  assert.equal(looksLikeExceptionLine('Open it in Crashes and follow the steps there.'), false);
  assert.match(CRASH_ACTION, /^Open Crashes/);
});

// ---- A8 ----
test('the rail footer has no Help and docs link', () => {
  const f = railFooter({ authenticated: true, username: 'ella', role: 'owner', auth_required: true });
  assert.equal(JSON.stringify(f).includes('Help and docs'), false);
});

// ---- D1 ----
test('SQLite is preselected and Recommended when it can start, plain files otherwise', () => {
  assert.equal(defaultEngine(true), 'sqlite');
  assert.equal(defaultEngine(false), 'json');
  // A server already on plain files keeps them preselected; a fresh one (no engine yet, or sqlite) gets SQLite.
  assert.equal(defaultEngine(true, 'json'), 'json');
  assert.equal(defaultEngine(true, 'sqlite'), 'sqlite');
  assert.equal(defaultEngine(true, undefined), 'sqlite');
  assert.equal(tagFor('sqlite', 'Recommended', true), 'Recommended');
  assert.equal(tagFor('json', '', true), '');
  assert.equal(tagFor('sqlite', 'Recommended', false), '');
  assert.equal(tagFor('json', '', false), 'Default');
});

// ---- A9 ----
test('first check carries the Modrinth line only when the server reports it', () => {
  assert.equal(modrinthLine(undefined), undefined);
  assert.equal(modrinthLine('off'), undefined);
  const run = { phase: 'running' as const, stageIndex: 1, fails: 0, startedAt: 0 };
  const a = discoveryReducer(run, { type: 'poll', reply: { running: true, stage: 'collect' }, now: 1 });
  assert.equal('modrinth' in a, false);
  const b = discoveryReducer(run, { type: 'poll', reply: { running: true, stage: 'analyze', modrinth_scan: 'running' }, now: 1 });
  assert.equal(b.phase === 'running' && b.modrinth, 'running');
  const d = discoveryReducer(run, { type: 'poll', reply: { running: false, success: true, counts: {}, modrinth_scan: 'done' }, now: 1 });
  assert.equal(d.phase === 'done' && d.modrinth, 'done');
});
