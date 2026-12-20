import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireConfigAudit, WireOpsCache } from '../src/api/wire.gen';
import {
  STARTUP_PHASES,
  buildStartupView,
  lastStopBeforeBoot,
} from '../src/pages/startup/view';

const readJson = <T,>(name: string): T =>
  JSON.parse(readFileSync(new URL(`../mock/routes/${name}`, import.meta.url), 'utf8')) as T;

const mockOps = readJson<WireOpsCache>('ops-cache.json');
const mockAudit = readJson<WireConfigAudit>('config-audit.json');

function collectStrings(value: unknown): string[] {
  if (typeof value === 'string') return [value];
  if (Array.isArray(value)) return value.flatMap(collectStrings);
  if (value && typeof value === 'object') return Object.values(value).flatMap(collectStrings);
  return [];
}

function assertCleanCopy(value: unknown, label: string) {
  const strings = collectStrings(value);
  for (const text of strings) {
    assert.ok(!text.includes('\u2014') && !text.includes('\u2013'), `${label}: found em/en dash in "${text}"`);
    assert.ok(!text.includes('NaN'), `${label}: found NaN in "${text}"`);
    assert.ok(!text.includes('undefined'), `${label}: found undefined in "${text}"`);
  }
}

test('STARTUP_PHASES uses the exact 5-phase order with plain-English copy', () => {
  assert.deepEqual(
    STARTUP_PHASES.map((p) => p.id),
    ['construct', 'registry_freeze', 'common_setup', 'datapack_load', 'server_start'],
  );
  assertCleanCopy(STARTUP_PHASES, 'STARTUP_PHASES');
});

test('mock ops-cache builds 12 boots, selects latest by default, and computes median Usual excluding selected boot', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');

  assert.equal(view.hasData, true);
  assert.equal(view.bootCount, 12);
  assert.equal(view.latestBootIndex, 11);
  assert.equal(view.activeBootIndex, 11);
  assert.equal(view.isLatest, true);
  assert.equal(view.status, 'warnings');

  // Other 11 boots sorted totals:
  // 127.5, 127.9, 128.0, 128.4, 128.8, 129.0, 129.1, 130.0, 130.4, 131.2, 135.9
  // Median (index 5 of 11) is 129.0
  assert.equal(view.historyChart.usualTotalSec, 129.0);
  assert.equal(view.kpis.length, 4);
  assert.equal(view.kpis[0]!.label, 'Last start');
  assert.equal(view.kpis[0]!.value, '142.0');
  assert.equal(view.kpis[1]!.label, 'Usual');
  assert.equal(view.kpis[1]!.value, '129.0');
  assert.equal(view.kpis[2]!.label, 'Change');
  assert.equal(view.kpis[2]!.value, '+13.0');
  assert.equal(view.kpis[3]!.label, 'Warnings');
  assert.equal(view.kpis[3]!.value, '289');

  // The part that moved most opens first (datapack load, +12.3 s), as on DeskStartup. The slowest part is construct (41.6 s).
  assert.equal(view.breakdown.segments.length, 5);
  assert.equal(view.breakdown.selectedPart?.id, 'datapack_load');
  assert.equal(view.breakdown.selectedPart?.chart.bars.length, 12);
  assert.equal(view.breakdown.selectedPart?.logHref, '?tab=logs');
  assert.ok(view.doneNote && view.doneNote.includes('139.8'));
  assert.equal(view.modernFixNote, null);

  assertCleanCopy(view, 'default mock view');
});

test('boot_history caps at 12 boots when more than 12 are returned', () => {
  const manyBoots = Array.from({ length: 15 }, (_, i) => ({
    done_at: `2026-10-${String(10 + i).padStart(2, '0')}T06:00:00Z`,
    total_sec: 30 + i,
    status: 'ok',
    phases: [{ id: 'construct', label: 'Mod construction', sec: 10 }],
  }));
  const ops: WireOpsCache = {
    ...mockOps,
    startup_profile: {
      ...mockOps.startup_profile,
      boot_history: manyBoots,
    },
  };
  const view = buildStartupView({ ops }, 'UTC');
  assert.equal(view.bootCount, 12);
  assert.equal(view.activeBootIndex, 11);
  assert.equal(view.kpis[0]!.value, '44.0');
});

test('lastStopBeforeBoot classifies clean, unclean, and unknown stops accurately', () => {
  // Java writes server_start at the Done line (LogScanner.java:485-494), so the event carries done_at (07:47:12), not the boot start.
  const unclean = lastStopBeforeBoot(mockOps);
  assert.equal(unclean.kind, 'unclean');
  assert.equal(unclean.when, '2026-10-30T07:44:12Z');

  // Clean stop right before server_start
  const cleanOps: WireOpsCache = {
    ...mockOps,
    activity: {
      updated_at: '2026-10-31T08:00:00Z',
      new_count: 2,
      events: [
        { time: '2026-10-30T07:47:12Z', type: 'server_start', detail: 'Server started', source: 'log' },
        { time: '2026-10-30T07:44:30Z', type: 'clean_stop', detail: 'Stopped cleanly', source: 'scan' },
      ],
    },
  };
  const clean = lastStopBeforeBoot(cleanOps);
  assert.equal(clean.kind, 'clean');
  assert.equal(clean.when, '2026-10-30T07:44:30Z');

  // An event stamped at the boot start (142 s before Done) is not this boot's Done line -> unknown
  const atStartOps: WireOpsCache = {
    ...mockOps,
    activity: {
      updated_at: '2026-10-31T08:00:00Z',
      new_count: 2,
      events: [
        { time: '2026-10-30T07:44:50Z', type: 'server_start', detail: 'Server started', source: 'log' },
        { time: '2026-10-30T07:44:30Z', type: 'clean_stop', detail: 'Stopped', source: 'scan' },
      ],
    },
  };
  assert.equal(lastStopBeforeBoot(atStartOps).kind, 'unknown');

  // server_start outside 120s window -> unknown
  const staleOps: WireOpsCache = {
    ...mockOps,
    activity: {
      updated_at: '2026-10-31T08:00:00Z',
      new_count: 2,
      events: [
        { time: '2026-10-30T07:30:00Z', type: 'server_start', detail: 'Older boot', source: 'scan' },
        { time: '2026-10-30T07:28:00Z', type: 'clean_stop', detail: 'Stopped', source: 'scan' },
      ],
    },
  };
  assert.equal(lastStopBeforeBoot(staleOps).kind, 'unknown');

  // Missing events -> unknown
  assert.equal(lastStopBeforeBoot(undefined).kind, 'unknown');
});

test('live configAudit shows teaser when status is consider and hides when disabled', () => {
  const considerView = buildStartupView({ ops: mockOps, configAudit: mockAudit }, 'UTC');
  assert.ok(considerView.configLaunchAudit);
  assert.equal(considerView.configLaunchAudit.status, mockAudit.status);
  assert.equal(considerView.configLaunchAudit.href, '?tab=insights&view=configs');

  const disabledView = buildStartupView(
    { ops: mockOps, configAudit: { ...mockAudit, status: 'disabled' } },
    'UTC',
  );
  assert.equal(disabledView.configLaunchAudit, null);
});

test('selecting an older boot updates KPIs, breakdown, and marks warnings as latest start only', () => {
  // Index 4 is 2026-10-19T12:31:52Z, total_sec 128.4, status ok
  const view = buildStartupView({ ops: mockOps, selectedBootIndex: 4, selectedPhaseId: 'construct' }, 'UTC');

  assert.equal(view.isLatest, false);
  assert.equal(view.activeBootIndex, 4);
  assert.equal(view.kpis[0]!.label, 'This start');
  assert.equal(view.kpis[0]!.value, '128.4');
  assert.equal(view.kpis[3]!.label, 'Ended as');
  assert.equal(view.kpis[3]!.value, 'Clean');

  assert.equal(view.breakdown.selectedPart?.id, 'construct');
  assert.equal(view.breakdown.selectedPart?.stats[0]!.value, '41.0 s');

  assert.equal(view.warnings.showRows, false);
  assert.equal(view.warnings.countSummary, 'latest start only');
  assert.match(view.warnings.emptyMessage, /latest start only/i);
  assertCleanCopy(view, 'older boot view');
});

test('view excludes hardcoded FerriteCore/FastSuite tips, invented mod-update dates, and phase warning attribution', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  const joined = collectStrings(view).join('\n');

  assert.ok(!/FerriteCore/i.test(joined), 'must not contain hardcoded FerriteCore tip');
  assert.ok(!/FastSuite/i.test(joined), 'must not contain hardcoded FastSuite tip');
  assert.ok(!/updated on Wed 28 Oct|new since Thu 29 Oct|Wed 28 Oct/i.test(joined), 'must not invent mod-update regression dates');
  assert.ok(!/logged during this part/i.test(joined), 'must not invent per-phase warning attribution');
  assert.equal('warnings' in (view.breakdown.selectedPart ?? {}), false);
  // The server keeps 24 sample lines. The per-mod totals come from warning_mods, not from the samples.
  assert.equal(view.warnings.rows.length, 24);
  assert.ok(view.warnings.rows.every((r) => r.sample));
  assert.equal(view.warnings.modCount, 12);
});

test('surfaces blocking and non-blocking mod errors from startup_profile.errors[]', () => {
  const opsWithErrors: WireOpsCache = {
    ...mockOps,
    startup_profile: {
      ...mockOps.startup_profile,
      status: 'failed',
      errors: [
        {
          mod_id: 'create',
          kind: 'missing_dep',
          blocking: true,
          title: 'Create needs Flywheel 1.0+',
          detail: 'Missing required dependency flywheel.',
        },
        {
          mod_id: 'jei',
          kind: 'config_warn',
          blocking: false,
          title: 'JEI client config ignored',
          detail: 'Skipped client-only file.',
        },
      ],
    },
  };
  const view = buildStartupView({ ops: opsWithErrors }, 'UTC');
  assert.equal(view.statusTone, 'serious');
  assert.equal(view.errors.length, 2);
  assert.equal(view.errors[0]!.blocking, true);
  assert.equal(view.errors[1]!.blocking, false);
  assertCleanCopy(view, 'errors view');
});

test('stripped or empty startup_profile degrades calmly without throwing, NaN, undefined, or em/en dashes', () => {
  const emptyOps = { ...mockOps, startup_profile: undefined };
  const emptyView = buildStartupView({ ops: emptyOps }, 'UTC');
  assert.equal(emptyView.hasData, false);
  assert.equal(emptyView.bootCount, 0);
  assert.equal(emptyView.kpis.length, 4);
  assert.equal(emptyView.breakdown.segments.length, 0);
  assert.equal(emptyView.breakdown.selectedPart, null);
  assertCleanCopy(emptyView, 'empty startup_profile');

  const noInputsView = buildStartupView({}, 'UTC');
  assert.equal(noInputsView.hasData, false);
  assertCleanCopy(noInputsView, 'undefined inputs');
});

// DeskStartup board fidelity (F2 Task 6). Numbers come from mock/routes/ops-cache.json startup_profile.
test('board headline, subline and Change tile use the board wording', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  assert.equal(view.headline, 'The last start took 142 s, 13 s over the usual 129 s, mostly datapack and loot loading.');
  assert.equal(
    view.subline,
    'Datapack / loot load ran 12.3 s over its usual. 289 warnings logged across 12 mods, and no mod failed to load. Every other part is within a second of usual.',
  );
  const change = view.kpis[2]!;
  assert.equal(change.value, '+13.0');
  assert.equal(change.unit, 's');
  assert.equal(change.note, 'Mostly datapack / loot load');
  assert.equal(view.kpis[0]!.note, 'Done at 07:47, Fri 30 Oct');
  assert.equal(view.kpis[3]!.note, '12 mods, 0 mod errors');
});

test('the part picked first is the one that changed most, as on the board', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  assert.equal(view.breakdown.selectedPart?.id, 'datapack_load');
  assert.equal(view.breakdown.title, 'Where the 142.0 s went, Fri 30 Oct');
  assert.equal(view.breakdown.startClockLabel, '07:44:50 first log line');
  assert.equal(view.breakdown.doneClockLabel, 'Done at 07:47:12');
});

test('history columns: stacked parts, day and ending words, axis and usual line', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  const h = view.historyChart;
  assert.equal(h.heading, 'Last 12 starts');
  assert.equal(h.columns.length, 12);
  assert.equal(h.axis.top, 150);
  assert.deepEqual(h.axis.labels, ['150 s', '75 s', '0']);
  assert.equal(h.usualKey, 'Usual, 129.0 s');
  assert.ok(Math.abs((h.usualPct ?? 0) - (129 / 150) * 100) < 0.01);

  const first = h.columns[0]!;
  assert.equal(first.dayText, 'Sat 10');
  assert.equal(first.subText, 'clean');
  assert.equal(first.totalText, '131.2');
  assert.equal(first.parts.length, 5);
  assert.deepEqual(first.parts.map((p) => p.id), ['construct', 'registry_freeze', 'common_setup', 'datapack_load', 'server_start']);
  assert.ok(first.parts.every((p) => !('pattern' in p)), 'parts carry no hatch pattern');
  assert.equal(first.parts.filter((p) => p.picked).length, 1);
  assert.equal(first.parts.find((p) => p.picked)?.id, 'datapack_load');
  assert.equal(first.aria, 'Sat 10 Oct, done at 19:02, 131.2 seconds, clean. Datapack / loot load 21.2 s.');
  assert.ok(Math.abs(first.heightPct - (131.2 / 150) * 100) < 0.01);
  assert.equal(first.isSelected, false);

  const last = h.columns[11]!;
  assert.equal(last.dayText, 'Fri 30');
  assert.equal(last.subText, 'warnings');
  assert.equal(last.isSelected, true);
  assert.equal(h.columns[10]!.subText, 'warnings');
  assert.equal(
    h.ariaLabel,
    'Start times for the last 12 starts, in seconds: Sat 10 Oct 131.2, Tue 13 Oct 129.0, Thu 15 Oct 127.5, Sat 17 Oct 130.4, Mon 19 Oct 128.4, Tue 20 Oct 130.0, Thu 22 Oct 127.9, Sat 24 Oct 128.8, Mon 26 Oct 129.1, Tue 27 Oct 128.0, Thu 29 Oct 135.9, Fri 30 Oct 142.0. Datapack / loot load is highlighted.',
  );
});

test('history legend and table rows', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  const h = view.historyChart;
  assert.deepEqual(h.series.map((s) => s.label), ['Mod construct', 'Registry freeze', 'Common setup', 'Datapack / loot load', 'Server start']);
  assert.deepEqual(h.series.map((s) => s.picked), [false, false, false, true, false]);
  assert.equal(h.table.caption, 'Last 12 starts, seconds in each part');
  assert.deepEqual(h.table.heads, ['Start', 'Mod construct', 'Registry freeze', 'Common setup', 'Datapack / loot load', 'Server start', 'Total']);
  assert.equal(h.table.rows.length, 12);
  assert.deepEqual(h.table.rows[0], ['Sat 10 Oct', '41.9 s', '27.6 s', '23.1 s', '21.2 s', '17.4 s', '131.2 s']);
  assert.deepEqual(h.table.rows[11], ['Fri 30 Oct', '41.6 s', '27.3 s', '22.8 s', '33.1 s', '17.2 s', '142.0 s']);
});

test('the part dossier: window to the second, stats with dates, trend and the axis of its own chart', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  const p = view.breakdown.selectedPart!;
  assert.equal(p.rankLabel, '2nd longest of 5');
  assert.equal(p.windowText, 'Ran 07:46:22 to 07:46:55, from 91.7 s to 124.8 s into the start.');
  assert.equal(p.logLabel, 'Open the log at 07:46:22');
  assert.equal(p.markerNote, 'WatchTower spots this part by the first log line with ‘Loading datapacks’.');
  assert.deepEqual(p.stats.map((s) => [s.label, s.value, s.note]), [
    ['Last start', '33.1 s', 'Fri 30 Oct'],
    ['Usual', '20.8 s', '+12.3 s now'],
    ['Fastest', '20.6 s', 'Thu 15 Oct'],
    ['Slowest', '33.1 s', 'Fri 30 Oct'],
  ]);
  assert.equal(p.trend, 'Above its usual since Thu 29 Oct. It grew again on this start.');
  assert.equal(p.chart.top, 40);
  assert.deepEqual(p.chart.labels, ['40', '20', '0']);
  assert.equal(p.chart.bars.length, 12);
  assert.equal(p.chart.bars[11]!.picked, true);
  assert.equal(p.chart.bars[0]!.picked, false);
  assert.ok(Math.abs(p.chart.bars[11]!.heightPct - (33.1 / 40) * 100) < 0.01);
  assert.ok(Math.abs((p.chart.usualPct ?? 0) - (20.8 / 40) * 100) < 0.01);
  assert.deepEqual(p.chart.bars.map((b) => b.label).filter(Boolean), ['Sat 10 Oct', 'Fri 30 Oct']);
  assert.equal(p.chartTitle, 'Datapack / loot load, last 12 starts');
  assert.match(p.chart.aria, /^Datapack \/ loot load over the last 12 starts, in seconds: Sat 10 Oct 21\.2,/);
  assert.match(p.chart.aria, /Usual 20\.8 s\.$/);
});

test('a pinned part and an older start keep the dossier honest', () => {
  const view = buildStartupView({ ops: mockOps, selectedBootIndex: 4, selectedPhaseId: 'datapack_load' }, 'UTC');
  const p = view.breakdown.selectedPart!;
  assert.equal(p.stats[0]!.label, 'This start');
  assert.equal(p.stats[0]!.note, 'Mon 19 Oct');
  assert.equal(p.chart.bars[4]!.picked, true);
  assert.deepEqual(p.chart.bars.map((b) => b.label).filter(Boolean), ['Sat 10 Oct', 'Mon 19 Oct', 'Fri 30 Oct']);
  assert.equal(view.headline, 'The start on Monday 19 Oct took 128.4 s, about the same as the usual 129.1 s.');
  assert.equal(
    view.subline,
    'This start was clean. Pick another start in the chart below, or go back to the latest.',
  );
  assert.equal(
    view.warnings.emptyMessage,
    'WatchTower keeps the warning lines for the latest start only. This start ended as: clean.',
  );
  assert.equal(view.kpis[2]!.value, 'same');
  assert.equal(view.kpis[2]!.unit, '');
});

test('warnings footer says no mod failed only when no mod error was sent', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  assert.equal(view.warnings.footer, 'No mod failed to load.');
  const withErr: WireOpsCache = {
    ...mockOps,
    startup_profile: {
      ...mockOps.startup_profile,
      errors: [{ mod_id: 'create', kind: 'missing_dep', blocking: true, title: 'Create needs Flywheel', detail: 'Missing dependency.' }],
    },
  };
  assert.equal(buildStartupView({ ops: withErr }, 'UTC').warnings.footer, null);
});

test('the boot checks strip only shows what needs a look: an unclean stop, mod errors, a config worth checking', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  assert.equal(view.lastStop.kind, 'unclean');
  assert.equal(view.showLastStop, true);
  const cleanOps: WireOpsCache = {
    ...mockOps,
    activity: {
      updated_at: '2026-10-31T08:00:00Z',
      new_count: 2,
      events: [
        { time: '2026-10-30T07:47:12Z', type: 'server_start', detail: 'Server started', source: 'log' },
        { time: '2026-10-30T07:40:00Z', type: 'clean_stop', detail: 'Stopped cleanly', source: 'scan' },
      ],
    },
  };
  const clean = buildStartupView({ ops: cleanOps }, 'UTC');
  assert.equal(clean.lastStop.kind, 'clean');
  assert.equal(clean.showLastStop, false);
});

// Task 6.5: Startup has two tabs, "This start" and "Warnings (N)".
import { startupTabs, startupViewParam } from '../src/pages/startup/view';

test('startup view param: only warnings opens the second tab, anything else is This start', () => {
  assert.equal(startupViewParam('?tab=startup&view=warnings'), 'warnings');
  assert.equal(startupViewParam('?tab=startup&view=Warnings'), 'warnings');
  assert.equal(startupViewParam('?tab=startup'), 'start');
  assert.equal(startupViewParam('?tab=startup&view=nonsense'), 'start');
  assert.equal(startupViewParam(''), 'start');
});

test('startup tabs: the warnings tab carries the count, and none when there are none', () => {
  assert.deepEqual(startupTabs(289), [
    { id: 'start', label: 'This start' },
    { id: 'warnings', label: 'Warnings (289)' },
  ]);
  assert.equal(startupTabs(0)[1]!.label, 'Warnings');
  assert.equal(startupTabs(1234)[1]!.label, 'Warnings (1,234)');
});

test('the startup view reports the warning total the tab shows', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  assert.equal(typeof view.warnings.total, 'number');
  assert.equal(view.warnings.total, 289);
});
