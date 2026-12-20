import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireIssuesAcks, WireLive, WireOpsCache, WireOverviewMeta, WireWeeklyDigest } from '../src/api/wire.gen';
import { issuesNow } from '../src/pages/issues/view';
import { buildWeek, overviewView, Q6_DEFAULT, watch } from '../src/pages/overview/view';

const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const meta = read('overview-meta.json') as WireOverviewMeta;
const live = read('live.json') as WireLive;
const ops = read('ops-cache.json') as WireOpsCache;
const digest = read('weekly-digest.json') as WireWeeklyDigest;
const acks = read('issues-acks.json') as WireIssuesAcks;
const NOW = new Date('2026-10-31T21:46:00Z');

function allStrings(v: unknown): string[] {
  if (typeof v === 'string') return [v];
  if (Array.isArray(v)) return v.flatMap(allStrings);
  if (v && typeof v === 'object') return Object.values(v).flatMap(allStrings);
  return [];
}

test('full mock: degraded headline, 4 vitals with tones, needs matches issuesNow, cards filled', () => {
  const out = overviewView({ meta, live, ops, digest, acks }, NOW, 'UTC');
  assert.equal(out.plate.tone, 'needs');
  assert.equal(out.plate.word, 'Degraded');
  assert.equal(out.plate.headline, meta.lag_tldr!.label);
  assert.equal(out.plate.showFix, true);
  assert.ok(out.plate.fixHref?.startsWith('?tab=issues'));

  assert.equal(out.vitals.length, 4);
  const byKey = new Map(out.vitals.map((v) => [v.key, v]));
  assert.equal(byKey.get('tps')!.tone, 'good'); // 18.8 is above the new 18 warn line (finding D10)
  assert.equal(byKey.get('tps')!.text, '18.8');
  assert.equal(byKey.get('mspt')!.tone, 'serious');
  assert.equal(byKey.get('mspt')!.text, '52 ms');
  assert.equal(byKey.get('players')!.tone, 'neutral');
  assert.equal(byKey.get('players')!.text, '27');
  assert.ok(!byKey.get('players')!.note.includes('of '), 'D1: no slot count');
  assert.equal(byKey.get('heap')!.text, '74%');

  const expectedNeeds = issuesNow(ops, acks).needs;
  assert.equal(out.needs.total, expectedNeeds.length);
  assert.equal(out.needs.cards.length, expectedNeeds.length);
  assert.equal(out.needs.cards[0]!.key, expectedNeeds[0]!.key);

  assert.ok(out.cards.storage);
  assert.equal(out.cards.storage.diskUsePct, 61);
  assert.equal(out.cards.storage.freeGb, 387);
  assert.ok(out.cards.backups);
  assert.equal(Math.round(out.cards.backups.ageHours! * 10) / 10, 18.8); // read from the newest file's time now, not meta.age_hours
  assert.ok(out.cards.thisWeek);
  assert.equal(out.cards.thisWeek.crashes, 1);
  assert.equal(out.cards.thisWeek.avgTickMs, 31);
  assert.equal(out.cards.thisWeek.modCount, 146);
  assert.ok(out.cards.pregen);
  assert.equal(out.cards.pregen.jobs.length, 2);
  assert.ok(out.cards.lastStart);
  assert.ok(out.cards.lastStart.totalSec != null && out.cards.lastStart.totalSec > 0);
});

test('pregen and startup_profile populate when Java sends them, and watch marks only non-fine cards', () => {
  const richLive: WireLive = {
    ...live,
    chunky_pregen: { pregen_active: true, last: { dimension: 'minecraft:overworld', pct: 43.5, eta: '176:00:00' } },
    dh_pregen: { pregen_active: true, last: { pct: 21.8, eta: '5h 12m' } },
  };
  const richOps: WireOpsCache = {
    ...ops,
    startup_profile: {
      total_sec: 142,
      status: 'warnings',
      phases: [
        { id: 'mod_construct', label: 'Mod construct', sec: 41.6 },
        { id: 'registry', label: 'Registry freeze', sec: 27.3 },
      ],
      slowest: [{ phase: 'mod_construct', sec: 41.6 }],
    },
  };
  const out = overviewView({ meta, live: richLive, ops: richOps, digest, acks }, NOW, 'UTC');
  assert.ok(out.cards.pregen);
  assert.equal(out.cards.pregen.jobs.length, 2);
  assert.equal(out.cards.pregen.jobs[0]!.pct, 43.5);
  assert.equal(watch(out.cards.pregen), false);

  assert.ok(out.cards.lastStart);
  assert.equal(out.cards.lastStart.totalSec, 142);
  assert.equal(out.cards.lastStart.slowest?.label, 'Mod construct');
  assert.equal(watch(out.cards.lastStart), true);
  assert.equal(watch(out.cards.storage), false);
  assert.equal(watch(out.cards.backups), false);
  assert.equal(watch(out.cards.thisWeek), true);
  assert.equal(watch(null), false);
});

test('stripped meta and live never throw and show Not reported for missing vitals (Review Focus 3)', () => {
  const minMeta = {
    backup_mode: 'none',
    backup_nudge: { active: false, domain: 'backups' },
    backup_poll_active: false,
    disk_nudge: { active: false, domain: 'disk' },
    environment: meta.environment,
    mod_restart_nudge: { active: false, jars: [] },
    ops_log_scan_active: false,
    ops_poll_active: false,
    restart_hygiene: { active: false, checked_at: '2026-10-31T21:46:00Z' },
    rss_hint: { show: false },
    safe_restart: {
      checked_at: '2026-10-31T21:46:00Z',
      context: { disk_use_pct: 0, players_online: 0, pregen_active: false },
      headline: '',
      reasons: [],
      summary: '',
      verdict: 'ok',
    },
    scorecard: {
      crashes: { unreviewed: 0 },
      grade: 'degraded',
      grade_reasons: [],
      grade_word: 'Degraded',
      headline: 'NEVER USE THIS',
      performance: { low_tps_minutes_24h: 0, low_tps_minutes_7d: 0, save_pulse_minutes_24h: 0, subtitle: '' },
    },
    stale: false,
    status: {
      computed_at: '2026-10-31T21:46:00Z',
      grade: 'degraded',
      grade_word: 'Degraded',
      open_issue_count: 0,
      reasons: [{ code: 'no_rollup_history', message: 'Waiting for first minute rollup', severity: 'warning', tab: 'insights' }],
      status: 'warning',
      unreviewed_crashes: 0,
    },
    uptime: {},
  } as unknown as WireOverviewMeta;
  const minLive = { hostname: 'ironvale-mc', latest: {}, retention_hours: 24, sample_interval_sec: 30, schema: 1 } as WireLive;

  const out = overviewView({ meta: minMeta, live: minLive }, NOW, 'UTC');
  assert.equal(out.plate.headline, 'Waiting for first minute rollup');
  assert.notEqual(out.plate.headline, 'NEVER USE THIS');
  assert.equal(out.plate.showFix, false);
  for (const v of out.vitals) assert.equal(v.text, 'Not reported');
  assert.equal(out.cards.storage, null);
  assert.equal(out.cards.pregen, null);
  // backup_mode none is a real state (no backup folder set), so the card says so instead of hiding.
  assert.equal(out.cards.backups?.state, 'not_set_up');
  assert.equal(out.cards.backups?.answer, 'No backup folder is set up.');
  assert.equal(out.cards.lastStart, null);
});

test('healthy meta gives All clear and showFix false, and never reads scorecard.headline', () => {
  const okMeta = {
    ...meta,
    lag_tldr: undefined,
    scorecard: { ...meta.scorecard, headline: 'Should never show' },
    status: {
      computed_at: '2026-10-31T21:46:00Z',
      grade: 'healthy',
      grade_word: 'Healthy',
      open_issue_count: 0,
      reasons: [],
      status: 'ok',
      unreviewed_crashes: 0,
    },
  } as unknown as WireOverviewMeta;
  const out = overviewView({ meta: okMeta, live, ops: { ...ops, issues_list: [] } as WireOpsCache, acks }, NOW, 'UTC');
  assert.equal(out.plate.tone, 'good');
  assert.equal(out.plate.headline, 'All clear. The server is running well.');
  assert.equal(out.plate.detail, 'Up 37h 59m with 27 players on. Last checked 21:46.');
  assert.equal(out.plate.showFix, false);
});

test('drivers are deduped and capped at 3', () => {
  const dupMeta = {
    ...meta,
    status: {
      ...meta.status,
      reasons: [
        { code: 'a', message: 'Slow ticks from dropped items', severity: 'warning', tab: 'issues' },
        { code: 'b', message: 'slow ticks from dropped items', severity: 'warning', tab: 'issues' },
        { code: 'c', message: 'Low memory headroom', severity: 'warning', tab: 'session' },
      ],
    },
    spark_tldr: { label: 'Spark profile ready' },
    log_stale_tldr: { active: true, gap_minutes: 20 },
  } as unknown as WireOverviewMeta;
  const out = overviewView({ meta: dupMeta, live, ops, acks }, NOW, 'UTC');
  assert.equal(out.drivers.length, 3);
  assert.deepEqual(out.drivers.map((d) => d.message), [
    'Slow ticks from dropped items',
    'Low memory headroom',
    'Friday 07:44, a Create contraption stopped the tick',
  ]);
  assert.equal(out.drivers[1]!.href, '?tab=players');
});

test('no output string has undefined, NaN, or em or en dashes', () => {
  const out = overviewView({ meta, live, ops, digest, acks }, NOW, 'UTC');
  for (const s of allStrings(out)) {
    assert.ok(!/undefined|NaN|[–—]/.test(s), `bad string: ${s}`);
  }
});

test('the Overview TPS fallbacks are 18 and 16 when the limits route is missing keys', () => {
  assert.equal(Q6_DEFAULT['limit.band.tps.warn'], 18);
  assert.equal(Q6_DEFAULT['limit.band.tps.danger'], 16);
});

// Task 4.1: "This week" reads one source.
const series = (values: number[], start = '2026-12-09') =>
  values.map((v, i) => {
    const d = new Date(Date.parse(`${start}T00:00:00Z`) + i * 86_400_000).toISOString().slice(0, 10);
    return { date: d, minutes: 1440, players_peak: 10, mspt_avg: v, mspt_p95: v * 1.5, tps_avg: 20, low_tps_minutes: 0 };
  });
const weekInput = (values: number[], extra: Record<string, unknown> = {}): Parameters<typeof buildWeek>[0] =>
  ({
    meta: { running_mod_count: 117, scorecard: { crashes: { unreviewed: 0 } } },
    digest: { history: [{ mods: { added: 2, changed: 3, removed: 0 }, crashes: { count: 0 } }] },
    perf: { mspt_warn: 50, daily_series: series(values) },
    ...extra,
  }) as unknown as Parameters<typeof buildWeek>[0];
const NOW_DEC = new Date('2026-12-16T09:00:00Z');

test('buildWeek: average and busiest day come from the same days, busiest is never below the average', () => {
  let seed = 7;
  const rnd = () => ((seed = (seed * 1664525 + 1013904223) % 4294967296) / 4294967296);
  for (let n = 0; n < 50; n++) {
    const vals = Array.from({ length: 3 + Math.floor(rnd() * 5) }, () => Math.round((0.5 + rnd() * 60) * 100) / 100);
    const w = buildWeek(weekInput(vals), Q6_DEFAULT, NOW_DEC, 'UTC');
    const avg = Number(w.stats.find((s) => s.label === 'Average tick')!.value.replace(' ms', ''));
    const top = Number(w.stats.find((s) => s.label === 'Busiest day')!.value.replace(' ms', ''));
    assert.ok(top >= avg, `busiest ${top} >= average ${avg} for ${vals.join(',')}`);
    const shown = vals.slice(-7);
    assert.ok(Math.abs(w.avgTickMs! - shown.reduce((a, b) => a + b, 0) / shown.length) < 1e-9);
  }
});

test('buildWeek: a saved digest average cannot disagree with the days', () => {
  const input = weekInput([2, 3, 4, 2, 3, 4, 3], { digest: { history: [{ performance: { mspt_avg: 9 }, mods: {} }] } });
  const w = buildWeek(input, Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(w.stats.find((s) => s.label === 'Average tick')!.value, '3 ms');
  assert.equal(w.stats.find((s) => s.label === 'Busiest day')!.value, '4 ms');
});

test('buildWeek: two days of history means no chart and a plain note', () => {
  const w = buildWeek(weekInput([2.1, 3.4]), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(w.chart, null);
  assert.equal(w.historyNote, 'Charts start after 3 days of history. 2 days so far.');
});

test('buildWeek: yMax is the top day times 1.25 up to a nice step, and the budget line only shows past 25 ms', () => {
  const calm = buildWeek(weekInput([1.2, 3.1, 4.8, 2.2, 2.9, 3.3, 2.5]), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(calm.chart!.yMax, 6);
  assert.equal(calm.chart!.showBudget, false);
  assert.equal(calm.chart!.days.length, 7);
  const busy = buildWeek(weekInput([28, 30, 29, 31, 33, 29, 37]), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(busy.chart!.yMax, 50);
  assert.equal(busy.chart!.showBudget, true);
});

test('buildWeek: the Mods stat says first week on a baseline digest, or what changed', () => {
  const base = buildWeek(
    weekInput([2, 3, 4], { digest: { history: [{ mods: { added: 120, baseline: true, changed: 0, removed: 0 } }] } }),
    Q6_DEFAULT, NOW_DEC, 'UTC',
  );
  const mods = base.stats.find((s) => s.label === 'Mods')!;
  assert.equal(mods.value, '117');
  assert.equal(mods.note, 'First week, nothing to compare yet');
  // An older digest without the baseline flag that says "120 added" for 117 running mods is the same first scan.
  const old = buildWeek(weekInput([2, 3, 4], { digest: { history: [{ mods: { added: 120, changed: 0 } }] } }), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(old.stats.find((s) => s.label === 'Mods')!.note, 'First week, nothing to compare yet');
  const normal = buildWeek(weekInput([2, 3, 4]), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(normal.stats.find((s) => s.label === 'Mods')!.note, '2 added, 3 updated');
});

test('buildWeek: three unreviewed crash reports are serious and lead the verdict; a calm week says so', () => {
  const bad = buildWeek(weekInput([2, 3, 4], { meta: { running_mod_count: 117, scorecard: { crashes: { unreviewed: 3 } } } }), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(bad.tone, 'serious');
  assert.equal(bad.verdict, '3 crash reports need a look');
  assert.equal(bad.statusWord, 'Critical');
  const calm = buildWeek(weekInput([2, 3, 4, 2, 3, 4, 3]), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(calm.tone, 'ok');
  assert.equal(calm.verdict, 'A calm week. Tick time stayed well under budget.');
  assert.equal(calm.statusWord, 'Good');
  const hot = buildWeek(weekInput([20, 30, 61]), Q6_DEFAULT, NOW_DEC, 'UTC');
  assert.equal(hot.tone, 'needs');
  assert.equal(hot.statusWord, 'Watch');
  assert.match(hot.verdict, /over the 50 ms budget/);
});
