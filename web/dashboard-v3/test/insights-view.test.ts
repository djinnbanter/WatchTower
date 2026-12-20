import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type {
  WireConfigAudit,
  WireLive,
  WireOpsCache,
  WirePerformanceDashboard,
  WirePerformanceRollups,
  WireRulebookLimits,
  WireWeeklyDigest,
} from '../src/api/wire.gen';
import { buildStorageTree, computeOtherDiskGb, squarifyLayout } from '../src/pages/insights/storageTree';
import {
  COMPARE_WAIT_TEXT,
  OMIT_HEAP_STORAGE_KEY,
  aggregateDailyFreeSpace,
  buildDigestMarkdown,
  buildInsightsView,
  digestLayout,
  buildLoadCsv,
  stripHeapFlags,
  windowToggleState,
} from '../src/pages/insights/view';

function loadMock<T>(file: string): T {
  return JSON.parse(readFileSync(new URL(`../mock/routes/${file}`, import.meta.url), 'utf8')) as T;
}

const dash = loadMock<WirePerformanceDashboard>('performance-dashboard.json');
const rollups = loadMock<WirePerformanceRollups>('performance-rollups.json');
const ops = loadMock<WireOpsCache>('ops-cache.json');
const digest = loadMock<WireWeeklyDigest>('weekly-digest.json');
const live = loadMock<WireLive>('live.json');
const configAudit = loadMock<WireConfigAudit>('config-audit.json');
const limits = loadMock<WireRulebookLimits>('rulebook-limits.json');

const NO_DASH_RE = /[\u2013\u2014]/;

test('stripHeapFlags removes -Xms and -Xmx tokens and preserves GC flags', () => {
  assert.equal(OMIT_HEAP_STORAGE_KEY, 'wt.insights.omitHeapFlags');
  const raw = '-Xms14G -Xmx14G -XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200';
  assert.equal(stripHeapFlags(raw), '-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200');
  assert.equal(stripHeapFlags('-xms4096m  -XX:+UseZGC  -xmx8G'), '-XX:+UseZGC');
  assert.equal(stripHeapFlags(''), '');
});

test('aggregateDailyFreeSpace builds up to 14 daily bars from rollups disk_free_gb_avg', () => {
  const days = aggregateDailyFreeSpace(rollups, 'UTC');
  assert.equal(days.length, 14);
  assert.equal(days[0]?.date, '2026-10-18');
  assert.equal(days[0]?.freeGb, 490);
  assert.equal(days[0]?.isLatest, false);
  assert.equal(days[13]?.date, '2026-10-31');
  assert.equal(days[13]?.freeGb, 387);
  assert.equal(days[13]?.isLatest, true);

  assert.deepEqual(aggregateDailyFreeSpace(undefined, 'UTC'), []);
  assert.deepEqual(aggregateDailyFreeSpace({ enabled: false, hours: 336, rows: [], summary: { sample_minutes: 0 } }, 'UTC'), []);
});

test('squarifyLayout fills container with non-overlapping positive rectangles', () => {
  const items = [
    { id: 'backups', value: 128.4 },
    { id: 'world', value: 38.4 },
    { id: 'other', value: 9.0 },
    { id: 'mods', value: 0.42 },
    { id: 'logs', value: 0.38 },
  ];
  const width = 600;
  const height = 340;
  const tiles = squarifyLayout(items, width, height);
  assert.equal(tiles.length, 5);

  let areaSum = 0;
  for (let i = 0; i < tiles.length; i++) {
    const a = tiles[i]!;
    assert.ok(a.w > 0 && a.h > 0, `${a.id} has positive size`);
    assert.ok(a.x >= -1e-6 && a.y >= -1e-6, `${a.id} inside origin`);
    assert.ok(a.x + a.w <= width + 1e-4, `${a.id} inside width`);
    assert.ok(a.y + a.h <= height + 1e-4, `${a.id} inside height`);
    areaSum += a.w * a.h;
    for (let j = i + 1; j < tiles.length; j++) {
      const b = tiles[j]!;
      const overlapX = Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x);
      const overlapY = Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y);
      assert.ok(overlapX <= 1e-4 || overlapY <= 1e-4, `${a.id} and ${b.id} must not overlap`);
    }
  }
  assert.ok(Math.abs(areaSum - width * height) < 0.5, `area sum ${areaSum} matches ${width * height}`);

  assert.deepEqual(squarifyLayout([], 600, 340), []);
  assert.deepEqual(squarifyLayout([{ id: 'zero', value: 0 }], 600, 340), []);
});

test('buildStorageTree derives Other files on the disk only when all three disk fields are finite and never invents file counts', () => {
  const full = buildStorageTree({ live, ops, includeBackups: true });
  assert.ok(full.root);
  assert.equal(typeof full.otherOnDiskGb, 'number');
  // 1000 - 387 - 53.6 - 158.9 = 400.5
  assert.ok(Math.abs((full.otherOnDiskGb ?? 0) - 400.5) < 0.2);
  assert.ok(full.diskSegments.some((s) => s.label === 'Other files on the disk'));

  const worldNode = full.root.children?.find((c) => c.id === 'world');
  assert.ok(worldNode);
  assert.equal(worldNode.fileCount, undefined);
  for (const child of worldNode.children ?? []) {
    assert.equal(child.fileCount, undefined);
  }
  const backupsNode = full.root.children?.find((c) => c.id === 'backups');
  assert.ok(backupsNode);
  assert.equal(backupsNode.fileCount, 14);

  const noBackups = buildStorageTree({ live, ops, includeBackups: false });
  assert.ok(!noBackups.root?.children?.some((c) => c.id === 'backups'));

  // Missing disk_total_gb / disk_free_gb / server_dir_gb -> must NOT derive "Other files on the disk"
  const liveMissingDisk: WireLive = {
    ...live,
    latest: { ...live.latest, disk_total_gb: undefined },
    storage: { ...live.storage, total_gb: undefined },
  };
  assert.equal(computeOtherDiskGb(undefined, 387, 48.2, 128.4), undefined);
  assert.equal(computeOtherDiskGb(1000, undefined, 48.2, 128.4), undefined);
  assert.equal(computeOtherDiskGb(1000, 387, undefined, 128.4), undefined);
  const withoutDiskTotal = buildStorageTree({ live: liveMissingDisk, ops, includeBackups: true });
  assert.equal(withoutDiskTotal.otherOnDiskGb, undefined);
  assert.ok(!withoutDiskTotal.diskSegments.some((s) => s.label === 'Other files on the disk'));
});

test('buildInsightsView load shapes player_bins with sharePct and omits unbacked p95/heap/cpu/outliers and correlation r', () => {
  const view = buildInsightsView(
    {
      dash,
      rollups,
      ops,
      digest,
      live,
      configAudit,
      limits,
      windowRange: '7d',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: '',
    },
    'UTC',
  );

  assert.equal(view.load.playerBins.length, 4);
  const totalShare = view.load.playerBins.reduce((s, b) => s + b.sharePct, 0);
  assert.ok(Math.abs(totalShare - 100) < 0.5);
  for (const bin of view.load.playerBins) {
    assert.ok(!('mspt_p95' in bin));
    assert.ok(!('heap_avg' in bin));
    assert.ok(!('cpu_avg' in bin));
    assert.ok(!('outliers' in bin));
  }

  assert.equal(view.load.correlations.length, 2);
  for (const corr of view.load.correlations) {
    assert.ok(!('r' in corr));
  }

  const csv = buildLoadCsv(view.load.playerBins);
  assert.match(csv, /^players_band,minutes,share_pct,mspt_avg,tps_avg\n/);
  assert.match(csv, /21-31,850,/);
});

test('buildInsightsView localizes hour_of_week heatmap and typicalDay to dashboard timeZone', () => {
  const utcView = buildInsightsView(
    {
      dash,
      windowRange: '7d',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: '',
    },
    'UTC',
  );
  const nyView = buildInsightsView(
    {
      dash,
      windowRange: '7d',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: '',
    },
    'America/New_York',
  );

  assert.equal(utcView.load.heatmap.rows.length, 7);
  assert.equal(utcView.load.heatmap.rows[0]?.cells.length, 24);
  assert.equal(utcView.load.typicalDay.length, 24);
  // Sat 21:00 UTC (dow 6, hour 21) has 32 players and 52 mspt in mock; in New York (EDT UTC-4 on Oct 31) it shifts earlier.
  const sat21Utc = utcView.load.heatmap.rows[6]?.cells[21];
  const sat21Ny = nyView.load.heatmap.rows[6]?.cells[21];
  assert.equal(sat21Utc?.avgMspt, 52);
  assert.notEqual(sat21Ny?.avgMspt, 52);
});

test('buildInsightsView world handles learning state, omits dropped-item pile segment, and filters entity types', () => {
  const ready = buildInsightsView(
    {
      dash,
      rollups,
      ops,
      live,
      windowRange: '7d',
      selectedDimId: 'minecraft:overworld',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: 'item',
    },
    'UTC',
  );

  assert.equal(ready.world.selectedDim?.id, 'minecraft:overworld');
  assert.equal(ready.world.entityTypes.length, 1);
  assert.equal(ready.world.entityTypes[0]?.type, 'minecraft:item');
  assert.equal(ready.world.compare.ready, true);
  assert.equal(ready.world.compare.rows.length, 4);
  // No invented chunk coordinates on classifiers if server didn't send them
  assert.ok(!ready.world.classifiers[0]?.headline.includes('-22,73'));

  const learningOps: WireOpsCache = {
    ...ops,
    world_pressure: {
      ...ops.world_pressure!,
      learning: true,
    },
  };
  const learning = buildInsightsView(
    {
      dash,
      ops: learningOps,
      windowRange: '7d',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: '',
    },
    'UTC',
  );
  assert.equal(learning.world.compare.ready, false);
  assert.equal(learning.world.compare.waitText, COMPARE_WAIT_TEXT.learning);
});

test('buildInsightsView configs filters server.properties and strips heap flags when omitHeapFlags is true', () => {
  const view = buildInsightsView(
    {
      dash,
      ops,
      live,
      configAudit,
      windowRange: '7d',
      omitHeapFlags: true,
      configFilter: 'fine', // sync-chunk-writes=true is fine now (finding D1)
      configQuery: 'sync-chunk',
      worldQuery: '',
    },
    'UTC',
  );

  assert.equal(view.configs.properties.length, 1);
  assert.equal(view.configs.properties[0]?.key, 'sync-chunk-writes');
  assert.ok(!view.configs.javaFlags.current.includes('-Xmx'));
  assert.ok(!view.configs.javaFlags.current.includes('-Xms'));
  assert.ok(!view.configs.javaFlags.recommended.includes('-Xmx'));
  assert.ok(!view.configs.javaFlags.zgc.includes('-Xmx'));
  assert.ok(view.configs.javaFlags.current.includes('-XX:+UseG1GC'));
});

test('buildInsightsView digest handles top_action: null safely and formats markdown', () => {
  const nullActionDigest: WireWeeklyDigest = {
    updated_at: '2026-10-31T21:46:00Z',
    history: [
      {
        ...digest.history[0]!,
        top_action: null as unknown as WireWeeklyDigest['history'][number]['top_action'],
      },
      digest.history[1]!,
    ],
  };

  const view = buildInsightsView(
    {
      digest: nullActionDigest,
      windowRange: '7d',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: '',
    },
    'UTC',
  );

  assert.ok(view.digest.latest);
  assert.equal(view.digest.latest.topAction, null);
  assert.equal(view.digest.earlier.length, 1);
  assert.equal(view.digest.earlier[0]?.topAction, null);

  const md = buildDigestMarkdown(view.digest.latest);
  assert.match(md, /Weekly digest/i);
  assert.doesNotMatch(md, NO_DASH_RE);
});

test('buildInsightsView degrades calmly on empty or stripped payloads with zero NaN, undefined, or em/en dashes', () => {
  const emptyView = buildInsightsView(
    {
      windowRange: '7d',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: '',
    },
    'UTC',
  );
  const fullView = buildInsightsView(
    {
      dash,
      rollups,
      ops,
      digest,
      live,
      configAudit,
      limits,
      windowRange: '30d',
      omitHeapFlags: false,
      configFilter: 'all',
      configQuery: '',
      worldQuery: '',
    },
    'UTC',
  );

  for (const v of [emptyView, fullView]) {
    const serialized = JSON.stringify(v);
    assert.doesNotMatch(serialized, /\bNaN\b/);
    assert.doesNotMatch(serialized, /"undefined"/);
    assert.doesNotMatch(serialized, NO_DASH_RE);
  }
});

test('digest card: the headline, one line per area and one "Do this", copied for Discord without repeats', () => {
  const view = buildInsightsView(
    { digest, windowRange: '7d', omitHeapFlags: false, configFilter: 'all', configQuery: '', worldQuery: '' },
    'UTC',
  );
  const latest = view.digest.latest!;
  assert.equal(
    latest.summary,
    '1 crash report from 30 Oct still needs a look, so the server grade is Degraded. 1 new crash this week.',
  );
  assert.deepEqual(latest.lines.map((l) => l.label), ['Crashes', 'Startup', 'Mod errors', 'Performance', 'Disk', 'Mods']);
  assert.equal(latest.lines[1]!.number, 289);

  const md = buildDigestMarkdown(latest);
  assert.match(md, /^# Weekly digest/);
  assert.match(md, /- Crashes: 1 not reviewed yet/);
  assert.match(md, /- Startup: 289 warnings while the server started, from 12 mods/);
  assert.equal(md.match(/Do this:/g)?.length, 1);
  assert.doesNotMatch(md, /Do this first|Do this next/);
  assert.equal(md.split(latest.topAction!.message).length - 1, 1, 'the action is said once');
  // The headline already says Degraded, so no separate grade line.
  assert.doesNotMatch(md, /^Grade:/m);
  assert.doesNotMatch(md, /\d{4}-\d{2}-\d{2}/);
});

test('digest card from an older build has no lines and keeps its count tiles in the copy', () => {
  const old = JSON.parse(JSON.stringify(digest)) as WireWeeklyDigest;
  delete old.history[1]!.lines;
  delete old.history[1]!.headline;
  const view = buildInsightsView(
    { digest: old, windowRange: '7d', omitHeapFlags: false, configFilter: 'all', configQuery: '', worldQuery: '' },
    'UTC',
  );
  const earlier = view.digest.earlier[0]!;
  assert.equal(earlier.lines.length, 0);
  assert.match(buildDigestMarkdown(earlier), /- Average tick:/);
});

test('digest made time uses the server display zone', () => {
  const entry = { ...digest.history[0]!, generated_at: '2026-12-13T23:31:00Z', trigger: 'schedule' };
  const input = { digest: { ...digest, history: [entry] }, windowRange: '7d' as const, omitHeapFlags: false, configFilter: 'all' as const, configQuery: '', worldQuery: '' };
  const london = buildInsightsView(input, 'Europe/London').digest.latest!;
  const newYork = buildInsightsView(input, 'America/New_York').digest.latest!;
  assert.equal(london.generatedAt, 'Sun 13 Dec, 23:31');
  assert.equal(newYork.generatedAt, 'Sun 13 Dec, 18:31');
});

test('old digest text with UTC is not shown with a UTC we add ourselves', () => {
  const entry = { ...digest.history[0]!, generated_at: '2026-12-13T23:31:00Z', headline: 'Grade at digest (Sun 23:31 UTC): Degraded' };
  delete (entry as { made_by?: string }).made_by;
  const view = buildInsightsView(
    { digest: { ...digest, history: [entry] }, windowRange: '7d', omitHeapFlags: false, configFilter: 'all', configQuery: '', worldQuery: '' },
    'Europe/London',
  );
  const latest = view.digest.latest!;
  assert.doesNotMatch(latest.generatedAt, /UTC/);
  assert.doesNotMatch(latest.periodLabel, /UTC/);
  assert.doesNotMatch(JSON.stringify(latest.kpis), /UTC/);
});

test('windowToggleState: enabled on the four windowed tabs, greyed with a note elsewhere', () => {
  for (const v of ['overview', 'incidents', 'load', 'schedule'] as const) {
    assert.deepEqual(windowToggleState(v), { enabled: true });
  }
  assert.deepEqual(windowToggleState('world'), { enabled: false, note: 'World always shows the last 14 days.' });
  assert.deepEqual(windowToggleState('configs'), { enabled: false, note: "These settings don't change with the time range." });
  assert.deepEqual(windowToggleState('digest'), { enabled: false, note: 'The digest always covers one week.' });
});

// Task 4.2: digest tiles and labels.
const digestInput = (entry: Record<string, unknown>) => ({
  digest: { ...digest, history: [{ ...digest.history[0]!, ...entry }] } as WireWeeklyDigest,
  windowRange: '7d' as const,
  omitHeapFlags: false,
  configFilter: 'all' as const,
  configQuery: '',
  worldQuery: '',
});

test('digest tiles: the low-TPS tile says what it counts, with the limit the page has', () => {
  const tiles = buildInsightsView(digestInput({}), 'UTC').digest.latest!.kpis;
  assert.ok(!tiles.some((k) => k.label === 'Low-TPS min'));
  const t = tiles.find((k) => k.label === 'Minutes under 18 TPS');
  assert.ok(t);
  assert.equal(t!.value, '48');
  const tuned = buildInsightsView({ ...digestInput({}), limits: { limits: [{ name: 'limit.band.tps.warn', value: 19 }] } as never }, 'UTC');
  assert.ok(tuned.digest.latest!.kpis.some((k) => k.label === 'Minutes under 19 TPS'));
});

test('digest tiles: a first-scan digest shows jars, never "added"', () => {
  const tiles = buildInsightsView(
    digestInput({ mods: { added: 120, tracked: 120, changed: 0, removed: 0, baseline: true } }),
    'UTC',
  ).digest.latest!.kpis;
  const mods = tiles.find((k) => k.label === 'Mod changes')!;
  assert.equal(mods.value, '120 jars');
  assert.equal(mods.note, 'First scan');
  assert.doesNotMatch(JSON.stringify(tiles), /added/);
});

test('digest tiles: no disk runway tile when the digest did not report one, and no raw mod ids', () => {
  const tiles = buildInsightsView(digestInput({ disk: undefined, crashes: { count: 2, top_mod_id: 'cold_sweat', top_mod_count: 2 } }), 'UTC').digest.latest!.kpis;
  assert.ok(!tiles.some((k) => k.label === 'Disk runway'));
  const crashes = tiles.find((k) => k.label === 'Crashes')!;
  assert.doesNotMatch(crashes.note, /cold_sweat/);
  assert.match(crashes.note, /Cold Sweat/);
});

// Task 4.3: digestLayout says things once and notes where an entry came from.
const layoutOf = (entry: Record<string, unknown>, idx = 0) => {
  const hist = [{ ...digest.history[0]! }, { ...digest.history[1]! }];
  hist[idx] = { ...hist[idx]!, ...entry } as (typeof hist)[number];
  const v = buildInsightsView({ ...digestInput({}), digest: { ...digest, history: hist } as WireWeeklyDigest }, 'UTC');
  return digestLayout(idx === 0 ? v.digest.latest! : v.digest.earlier[0]!);
};

test('digestLayout: the action is said once, in the Do this box', () => {
  const action = { code: 'x', severity: 'warning', message: 'Review the 3 crash reports on the Crashes page.', tab_link: 'crashes' };
  // Old digests wrote the action into the headline and a line too.
  const l = layoutOf({
    top_action: action,
    headline: '3 crash reports from 25 Nov still need a look. Review the 3 crash reports on the Crashes page.',
    lines: [
      { area: 'crashes', text: 'Review the 3 crash reports on the Crashes page.', number: 3 },
      { area: 'startup', text: '289 warnings while the server started, from 12 mods', number: 289 },
    ],
  });
  assert.equal(l.headline, '3 crash reports from 25 Nov still need a look.');
  assert.deepEqual(l.lines.map((x) => x.area), ['startup']);
  assert.equal(l.action!.message, action.message);
  const all = JSON.stringify([l.headline, l.lines, l.action]);
  assert.equal(all.split('Review the 3 crash reports').length - 1, 1);
});

test('digestLayout: when the headline is the action itself, keep the headline and drop the box', () => {
  const l = layoutOf({
    top_action: { code: 'x', severity: 'warning', message: 'Review the crash report on the Crashes page.', tab_link: 'crashes' },
    headline: 'Review the crash report on the Crashes page.',
  });
  assert.equal(l.headline, 'Review the crash report on the Crashes page.');
  assert.equal(l.action, null);
});

test('digestLayout: notes say which build made an entry and warn about thin weeks', () => {
  const none = layoutOf({ made_by: undefined }, 1);
  assert.deepEqual(none.notes, ['Made by an older version']);
  const beta2 = layoutOf({ made_by: { jar: '1.0.0-beta.2', rulebook: '2026.12.10' } }, 1);
  assert.deepEqual(beta2.notes, ['Made by WatchTower 1.0.0-beta.2']);
  // The newest entry's own build is the current one, so it carries no note.
  assert.deepEqual(layoutOf({}).notes, []);
  const days = (n: number) => Array.from({ length: 7 }, (_, i) => ({ date: `2026-12-0${i + 1}`, mspt_avg: i < n ? 2.5 : null, low_tps_minutes: 0, crashes: 0 }));
  const thin = layoutOf({ trigger: 'manual', days: days(1) });
  assert.deepEqual(thin.notes, ['Only 1 day of history so far, so this week is thin.']);
  assert.deepEqual(layoutOf({ trigger: 'manual', days: days(5) }).notes, []);
  assert.deepEqual(layoutOf({ trigger: 'schedule', days: days(1) }).notes, []);
});

test('buildDigestMarkdown on an AMP-like entry: short, action once, no notes in the copy', () => {
  const entry = {
    grade: 'critical',
    grade_word: 'Critical',
    headline: '3 crash reports from 25 Nov still need a look. No new crashes this week.',
    summary: undefined,
    crashes: { count: 0 },
    top_action: { code: 'crash.unreviewed', severity: 'critical', message: 'Review the 3 crash reports on the Crashes page.', tab_link: 'crashes' },
    lines: [
      { area: 'crashes', text: '3 not reviewed yet, none new this week', number: 3 },
      { area: 'startup', text: '289 warnings while the server started, from 12 mods', number: 289 },
      { area: 'performance', text: 'Tick time averaged 2.4 ms, 0 slow minutes', number: 2.4 },
      { area: 'mods', text: '117 mods running, first scan', number: 117 },
    ],
  };
  const v = buildInsightsView(digestInput(entry), 'UTC');
  const md = buildDigestMarkdown(v.digest.latest!);
  assert.ok(md.length < 900, `length ${md.length}`);
  assert.equal(md.split('Review the 3 crash reports').length - 1, 1);
  assert.equal(md.match(/Do this:/g)?.length, 1);
  assert.doesNotMatch(md, /Made by/);
});
