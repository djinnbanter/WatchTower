import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireDataSources, WireHealthJobs, WireOpsCache, WireOverviewMeta, WireRulebook, WireRulebookRules, WireSettings } from '../src/api/wire.gen';
import { buildSources, jobsForOwner, spanText, wantsHealthJobs } from '../src/pages/sources/view';

// Sat 31 Oct 2026 21:46:12 UTC, the SAMPLE.md moment.
const NOW = Date.parse('2026-10-31T21:46:12Z');

const ds = (over: Record<string, unknown> = {}) =>
  ({
    live_at: '2026-10-31T21:46:10Z',
    ops_scan_at: '2026-10-31T21:45:48Z',
    issues_live_at: '2026-10-31T21:45:48Z',
    support_compose_at: '2026-10-29T18:12:40Z',
    full_report_at: '2026-10-31T10:28:00Z',
    next_scheduled_minutes: 74,
    ops_log_scan_sec: 30,
    ops_poll_sec: 30,
    ...over,
  }) as unknown as WireDataSources;
const meta = (over: Record<string, unknown> = {}) =>
  ({
    activity_scanned_at: '2026-10-31T21:45:50Z',
    backups_scanned_at: '2026-10-31T21:33:00Z',
    mods_scanned_at: '2026-10-30T07:47:00Z',
    ops_poll_active: true,
    ops_log_scan_active: true,
    backup_poll_active: true,
    running_mod_count: 146,
    ...over,
  }) as unknown as WireOverviewMeta;
const settings = { live_sample_interval_seconds: 1, backup_poll_min: 15, backup_dir: '/srv/backups/ironvale', ops_poll_sec: 30, ops_log_scan_sec: 30 } as unknown as WireSettings;
const ops = {
  activity: { updated_at: '2026-10-31T21:45:50Z' },
  backups_live: { updated_at: '2026-10-31T21:33:00Z' },
  modrinth_scan: { running: false, last_run: { finished_at: '2026-10-31T15:40:00Z' } },
} as unknown as WireOpsCache;

const build = (over: Record<string, unknown> = {}) =>
  buildSources({ dataSources: ds(), meta: meta(), ops, settings, now: NOW, zone: 'UTC', ...over });
const rowOf = (v: ReturnType<typeof build>, id: string) => v.groups.flatMap((g) => g.rows).find((r) => r.id === id)!;

test('everything on time gives the all on time lead', () => {
  const v = build();
  assert.match(v.lead, /^All 5 timed jobs are on time\. The last ran at 21:46\./);
  assert.match(v.lead, /The other 4 run on a timer or when needed\./);
  assert.deepEqual(v.groups.map((g) => g.id), ['always', 'dashboard', 'timer', 'needed']);
  assert.equal(v.ownerDetail, false);
});

test('howOften comes from the poll settings and last ran from the timestamps', () => {
  const v = build();
  assert.equal(rowOf(v, 'live').howOften, 'every 1 s');
  assert.equal(rowOf(v, 'activity').howOften, 'every 30 s');
  assert.equal(rowOf(v, 'backups').howOften, 'every 15 min');
  assert.equal(rowOf(v, 'live').lastRan, '21:46:10');
  assert.equal(rowOf(v, 'backups').lastRan, '21:33');
  assert.equal(rowOf(v, 'support').lastRan, 'Thu 29 Oct, 18:12');
});

test('next is the last run plus the interval, only when both are known', () => {
  const v = build();
  assert.equal(rowOf(v, 'ops-cache').next, 'in 6 s');
  assert.equal(rowOf(v, 'backups').next, 'in 2 min');
  assert.equal(rowOf(v, 'timer-full').next, 'in 1 h 14 min');
  assert.equal(rowOf(v, 'mods').next, 'on change');
  const none = build({ settings: { ...settings, live_sample_interval_seconds: 0 } });
  assert.equal(rowOf(none, 'live').next, null);
});

test('a late job is named and explained from its own timestamps', () => {
  const v = build({ dataSources: ds({ issues_live_at: '2026-10-31T21:39:13Z' }), meta: meta({ activity_scanned_at: '2026-10-31T21:39:12Z' }), ops: { ...ops, activity: { updated_at: '2026-10-31T21:39:12Z' } } });
  const log = rowOf(v, 'activity');
  assert.equal(log.state, 'late');
  assert.equal(log.next, 'overdue');
  assert.match(log.lateNote ?? '', /^Late by 7 min\. It should run every 30 s, and WatchTower marks it late after 5 min without a run\.$/);
  assert.match(v.lead, /^2 of 5 timed jobs are late: Log scan, Issue checks\. The last run was at 21:46\./);
});

test('a missing timestamp reads Not yet, with no NaN or undefined anywhere', () => {
  const v = buildSources({ dataSources: {} as WireDataSources, meta: {} as WireOverviewMeta, now: NOW });
  const text = JSON.stringify(v);
  assert.equal(rowOf(v, 'live').lastRan, 'Not yet');
  assert.equal(rowOf(v, 'backups').lastRan, 'Not yet');
  assert.ok(!/NaN|undefined/.test(text));
  assert.match(v.lead, /has not reported/);
  const empty = buildSources({ now: NOW });
  assert.ok(empty.groups.length > 0);
  assert.ok(!/NaN|undefined/.test(JSON.stringify(empty)));
});

test('a poller that is switched off is idle and not counted as timed', () => {
  const v = build({ meta: meta({ ops_poll_active: false }) });
  const row = rowOf(v, 'ops-cache');
  assert.equal(row.state, 'idle');
  assert.equal(row.next, 'when someone opens the dashboard');
  assert.match(v.lead, /^All 4 timed jobs/);
});

test('Modrinth and the mod index are ready, not timed', () => {
  const v = build();
  assert.equal(rowOf(v, 'modrinth').state, 'ready');
  assert.equal(rowOf(v, 'modrinth').lastRan, '15:40');
  assert.equal(rowOf(v, 'mods').reads, 'mods/, 146 mods');
  const running = build({ ops: { ...ops, modrinth_scan: { running: true } } });
  assert.equal(rowOf(running, 'modrinth').stateLabel, 'Running now');
});

test('no fixed ops-cache path and no dashes in anything the page can show', () => {
  const text = JSON.stringify(build({ jobs: JOBS, rules: RULES, rulebook: RULEBOOK }));
  assert.ok(!/ops-cache\.json|\u2013|\u2014/.test(text));
});

const JOBS = {
  all_running: false,
  dropped_line: '',
  failed_count: 1,
  storage_dropped_rollups: 0,
  summary: '1 job has failed since start.',
  jobs: [
    { name: 'log-scan', label: 'Log scan', owner: 'world', kind: 'periodic', state: 'waiting', runs: 20, failures: 0, last_ok_at: '2026-10-31T21:45:50Z' },
    { name: 'mods-deep', label: 'Mod deep scan', owner: 'server', kind: 'single_flight', state: 'waiting', runs: 2, failures: 2, last_error_at: '2026-10-31T20:00:00Z', line: 'Mod deep scan failed 2 times.' },
    { name: 'http', label: 'Dashboard server', owner: 'server', kind: 'pool', state: 'running', runs: 1, failures: 0 },
    { name: 'startup', label: 'Startup timing', owner: 'server', kind: 'once', state: 'stopped', runs: 1, failures: 0, last_ok_at: '2026-10-30T07:48:00Z' },
  ],
} as unknown as WireHealthJobs;

test('owner job detail maps the Java states and flags failures', () => {
  const j = jobsForOwner(JOBS, NOW, 'UTC');
  assert.equal(j.summary, '1 job has failed since start.');
  assert.equal(j.failed, 1);
  assert.deepEqual(j.rows.map((r) => [r.name, r.group, r.state]), [
    ['log-scan', 'Runs on a timer', 'waiting'],
    ['mods-deep', 'Runs when needed', 'failed'],
    ['http', 'Runs all the time', 'running'],
    ['startup', 'Runs once each start', 'stopped'],
  ]);
  assert.equal(j.rows[1].line, 'Mod deep scan failed 2 times.');
  assert.equal(j.rows[0].lastOk, '21:45');
  assert.equal(j.rows[3].lastOk, 'Fri 30 Oct, 07:48');
  assert.equal(j.rows[2].lastOk, 'Not yet');
  assert.equal(jobsForOwner(undefined).rows.length, 0);
});

test('with job detail the page is in owner mode and a failure shows in the lead', () => {
  const v = build({ jobs: JOBS });
  assert.equal(v.ownerDetail, true);
  assert.match(v.lead, /1 background job failed since start\.$/);
  assert.equal(v.jobs.rows.length, 4);
});

test('only an owner asks for the health jobs route', () => {
  assert.equal(wantsHealthJobs('owner'), true);
  assert.equal(wantsHealthJobs('admin'), false);
  assert.equal(wantsHealthJobs('viewer'), false);
  assert.equal(wantsHealthJobs(undefined), false);
});

const RULES = {
  rules: [
    ...Array.from({ length: 29 }, (_, i) => ({ id: `r${i}`, on: true, needs_newer: false, source: i < 24 ? 'builtin' : 'official' })),
    { id: 'off1', on: false, needs_newer: false, source: 'builtin' },
    { id: 'off2', on: false, needs_newer: false, source: 'builtin' },
    { id: 'new1', on: true, needs_newer: true, source: 'official' },
  ],
} as unknown as WireRulebookRules;
const RULEBOOK = {
  merged_version: '2026.10.29 + 2026.10.30',
  switched_off: 2,
  needs_newer: 1,
  paused: 0,
  sources: [
    { source: 'builtin', version: '2026.10.29', rules: 24, diagnostics: 0, messages: [] },
    { source: 'official', version: '2026.10.30', rules: 4, diagnostics: 1, messages: ['issue.world.chunk-save-backlog needs a fact this WatchTower does not have yet.'] },
  ],
} as unknown as WireRulebook;

test('rulebook counts running, switched off and needs-newer rules', () => {
  const r = build({ rules: RULES, rulebook: RULEBOOK }).rulebook;
  assert.equal(r.totalCount, 32);
  assert.equal(r.runningCount, 29);
  assert.equal(r.headline, '29 of 32 rules running');
  assert.equal(r.version, '2026.10.29 + 2026.10.30');
  assert.equal(r.stateLine, 'By state: 29 running, 2 switched off, 1 needs a newer WatchTower.');
  assert.deepEqual(r.sources.map((s) => [s.title, s.rules, s.messages.length]), [['Built in', 24, 0], ['Official', 4, 1]]);
});

test('rulebook with nothing loaded is calm', () => {
  const r = build().rulebook;
  assert.equal(r.totalCount, 0);
  assert.equal(r.headline, 'No rulebook data yet');
  assert.deepEqual(r.sources, []);
  const fromBook = build({ rulebook: RULEBOOK }).rulebook;
  assert.equal(fromBook.totalCount, 28);
  assert.equal(fromBook.runningCount, 25);
});

test('spanText rounds to a plain unit', () => {
  assert.equal(spanText(5), '5 s');
  assert.equal(spanText(300), '5 min');
  assert.equal(spanText(7200), '2 h');
  assert.equal(spanText(4440), '1 h 14 min');
  assert.equal(spanText(-3), '0 s');
});

test('spanText counts days once a span passes 24 hours', () => {
  assert.equal(spanText(86400), '1 day');
  assert.equal(spanText(172800), '2 days');
  assert.equal(spanText(93600), '1 day 2 h');
  assert.equal(spanText(82800), '23 h');
});

test('a job late by more than a day says so in days', () => {
  const v = build({ meta: meta({ backups_scanned_at: '2026-10-29T21:33:00Z' }), ops: { ...ops, backups_live: { updated_at: '2026-10-29T21:33:00Z' } } });
  assert.match(rowOf(v, 'backups').lateNote ?? '', /^Late by 2 days\. It should run every 15 min, and WatchTower marks it late after 1 h without a run\.$/);
});

test('the Background jobs section has one summary line and no per group sub line', () => {
  const ok = build();
  assert.equal(ok.jobsLine, '9 data feeds, none late.');
  for (const g of ok.groups) assert.ok(!('note' in g) && !('sub' in g));
  assert.deepEqual(ok.groups.map((g) => g.rows.length), [4, 1, 1, 3]);
  const late = build({ dataSources: ds({ issues_live_at: '2026-10-31T21:39:13Z' }), meta: meta({ activity_scanned_at: '2026-10-31T21:39:12Z' }), ops: { ...ops, activity: { updated_at: '2026-10-31T21:39:12Z' } } });
  assert.equal(late.jobsLine, '9 data feeds, 2 late.');
});

test('every job carries the words for its How this is collected card', () => {
  const v = build();
  const live = rowOf(v, 'live');
  assert.equal(live.info.feeds, 'Live, Overview, Insights');
  assert.equal(live.info.setting, 'live_sample_interval_seconds');
  for (const r of v.groups.flatMap((g) => g.rows)) {
    assert.ok(r.info.does.length > 10, r.id);
    assert.ok(r.info.feeds.length > 0, r.id);
  }
  const text = JSON.stringify(v);
  assert.ok(!/Last 24 hours/.test(text));
});

test('rulebook says how many rules each source holds and flags sources with notices', () => {
  const r = build({ rules: RULES, rulebook: RULEBOOK }).rulebook;
  assert.equal(r.sourceLine, 'By source: 24 built in, 4 official.');
  assert.deepEqual(r.sources.map((s) => s.flagged), [false, true]);
  assert.equal(build().rulebook.sourceLine, '');
});

// F1-11: the board's fold rows lead with a 14 px chevron that turns when the fold opens.
test('fold rows draw the board chevron and turn it when open', async () => {
  const { readFileSync } = await import('node:fs');
  const css = readFileSync(new URL('../src/pages/sources/sources.css', import.meta.url), 'utf8');
  const tsx = readFileSync(new URL('../src/pages/sources/SourcesPage.tsx', import.meta.url), 'utf8');
  assert.match(css, /\.sr-chev\s*\{[^}]*flex:\s*0 0 auto/);
  assert.match(css, /details\[open\]\s*>\s*summary\s+\.sr-chev\s*\{[^}]*rotate\(90deg\)/);
  assert.equal((tsx.match(/<Chev \/>/g) ?? []).length, 2, 'technical job list fold, rulebook source fold');
  assert.match(tsx, /d="M6 3l5 5-5 5"/);
});

test('the mod index says "1 mod", not "1 mods"', () => {
  const v = build({ meta: meta({ running_mod_count: 1 }) });
  assert.equal(rowOf(v, 'mods').reads, 'mods/, 1 mod');
});

test('every one of the 9 feeds shows a state word, so the page can tag them all', () => {
  const rows = build().groups.flatMap((g) => g.rows);
  assert.equal(rows.length, 9);
  for (const r of rows) assert.ok(r.stateLabel.length > 0, r.id);
});

test('the Sources page has no card for your own rules', () => {
  const r = build({ rules: RULES, rulebook: RULEBOOK }).rulebook;
  assert.deepEqual(r.sources.map((s) => s.title), ['Built in', 'Official']);
  assert.ok(!/Your rules|yours|config\/watchtower\/rules/.test(JSON.stringify(r)));
});
