import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireOpsCache, WirePerformanceDashboard } from '../src/api/wire.gen';
import {
  incidentBand,
  lagBandRows,
  lagTag,
  quietStretch,
  typicalDayBars,
} from '../src/pages/insights/boardTabs';
import { buildInsightsView, outlierReasonText } from '../src/pages/insights/view';

function loadMock<T>(file: string): T {
  return JSON.parse(readFileSync(new URL(`../mock/routes/${file}`, import.meta.url), 'utf8')) as T;
}
const dash = loadMock<WirePerformanceDashboard>('performance-dashboard.json');
const ops = loadMock<WireOpsCache>('ops-cache.json');
const vm = buildInsightsView(
  { dash, ops, windowRange: '7d', omitHeapFlags: false, configFilter: 'all', configQuery: '', worldQuery: '' },
  'UTC',
);

test('lagTag says still going only for a stretch that ended at the newest sample', () => {
  assert.deepEqual(lagTag('2026-10-31T21:46:00Z', '2026-10-31T21:46:30Z'), { text: 'Still going', tone: 'needs' });
  assert.deepEqual(lagTag('2026-10-29T20:38:00Z', '2026-10-31T21:46:30Z'), { text: 'Cleared on its own', tone: 'neutral' });
});

test('outlier reason codes become plain words', () => {
  assert.equal(outlierReasonText('high_mspt_idle'), 'Slow with nobody on the server.');
  assert.equal(outlierReasonText('high_mspt_vs_hour_median'), 'Far slower than this hour usually is.');
  assert.match(outlierReasonText('something_new'), /Slower than expected/);
  assert.equal(vm.incidents.outliers[0]?.reason, 'Far slower than this hour usually is.');
});

test('incident band matches the board: stretches, longest, crashes', () => {
  const band = incidentBand(vm.incidents.stickyLag, dash.generated_at, [
    { whenLabel: 'Fri 30 Oct, 07:44', detail: 'Create contraption' },
  ]);
  assert.deepEqual(band.map((k) => k.label), ['Lag stretches', 'Longest', 'Crashes']);
  assert.equal(band[0]?.value, '2');
  assert.match(band[0]?.note ?? '', /still going|cleared/i);
  assert.equal(band[1]?.value, '48 min');
  assert.equal(band[2]?.value, '1');
  assert.match(band[2]?.note ?? '', /07:44/);
});

test('incident band with no data stays honest', () => {
  const band = incidentBand([], dash.generated_at, []);
  assert.equal(band[0]?.value, '0');
  assert.equal(band[1]?.value, 'None');
  assert.equal(band[2]?.value, '0');
});

test('lagBandRows scales to the budget and flags bands over it', () => {
  const rows = lagBandRows(
    [
      { band: '0', bandLabel: 'Nobody on', msptAvg: 12, shareText: '9%', overBudget: false },
      { band: '21-31', bandLabel: '21 to 31', msptAvg: 56, shareText: '10%', overBudget: true },
    ],
    50,
  );
  assert.equal(rows.axisMax, 60);
  assert.equal(rows.budgetPct, Math.round((50 / 60) * 10000) / 100);
  assert.equal(rows.rows[0]?.avgPct, 20);
  assert.equal(rows.rows[1]?.over, true);
  assert.match(rows.rows[1]?.aria ?? '', /21 to 31.*56.*over/);
});

test('lagBandRows grows the axis when a band passes it', () => {
  const rows = lagBandRows([{ band: 'x', bandLabel: 'x', msptAvg: 90, shareText: '1%', overBudget: true }], 50);
  assert.ok(rows.axisMax >= 90);
});

test('quietStretch finds the long run of near-empty hours', () => {
  const players = Array.from({ length: 24 }, (_, h) => (h >= 3 && h < 7 ? 1.5 : h >= 18 ? 20 : 8));
  assert.deepEqual(quietStretch(players), { from: 3, to: 7 });
  assert.equal(quietStretch(Array(24).fill(5)), undefined);
});

test('typicalDayBars gives 24 bars with heights inside the plot and a budget flag', () => {
  const day = Array.from({ length: 24 }, (_, h) => ({
    hour: h,
    label: `${String(h).padStart(2, '0')}:00`,
    avgPlayers: h === 21 ? 30 : 2,
    avgMspt: h === 21 ? 55 : 20,
    overBudget: h === 21,
  }));
  const out = typicalDayBars(day, 50);
  assert.equal(out.bars.length, 24);
  assert.ok(out.bars.every((b) => b.playersPct >= 2 && b.playersPct <= 100));
  assert.equal(out.bars[21]?.over, true);
  assert.equal(out.bars[0]?.label, '00');
  assert.equal(out.bars[1]?.label, '');
  assert.equal(out.msptAxis, 60);
});

test('digest helpers read the tiles and the trigger', async () => {
  const { digestNums, digestMade } = await import('../src/pages/insights/boardTabs');
  const withDigest = buildInsightsView(
    { dash, ops, digest: loadMock('weekly-digest.json'), windowRange: '7d', omitHeapFlags: false, configFilter: 'all', configQuery: '', worldQuery: '' },
    'UTC',
  );
  const latest = withDigest.digest.latest;
  assert.ok(latest);
  const line = digestNums(latest.kpis);
  assert.equal(line.split(' · ').length, Math.min(3, latest.kpis.length));
  assert.equal(digestNums([]), '');
  assert.equal(digestMade('Sat 31 Oct, 06:00', 'schedule'), 'Made on schedule, Sat 31 Oct, 06:00');
  assert.equal(digestMade('Sat 31 Oct, 06:00', 'manual'), 'Made on request, Sat 31 Oct, 06:00');
});
