import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import {
  areaAxis,
  areaPoints,
  ariaDayColumns,
  ariaSegments,
  ariaTickBars,
  barHeight,
  budgetY,
  dayColumnPct,
  dayGap,
  fmtNum,
  segmentWidths,
  tickScale,
  toneVar,
} from '../src/kit/charts/boardChartsView';

const sum = (xs: number[]) => xs.reduce((a, b) => a + b, 0);

test('fmtNum keeps one decimal at most and drops a trailing zero', () => {
  assert.equal(fmtNum(28), '28');
  assert.equal(fmtNum(41.6), '41.6');
  assert.equal(fmtNum(27.04), '27');
  assert.equal(fmtNum(0.25), '0.3');
  assert.equal(fmtNum(1000), '1,000');
});

test('segmentWidths sum to 100 and follow the values', () => {
  const w = segmentWidths([41.6, 27.3, 22.8, 33.1, 17.2]);
  assert.ok(Math.abs(sum(w) - 100) < 1e-9);
  assert.ok(Math.abs(w[0] - 29.29) < 0.01);
  assert.deepEqual(segmentWidths([]), []);
  assert.deepEqual(segmentWidths([0, 0]), [0, 0]);
});

test('segmentWidths: negatives and NaN count as zero', () => {
  const w = segmentWidths([10, -4, Number.NaN, 10]);
  assert.deepEqual(w, [50, 0, 0, 50]);
});

test('segmentWidths: a tiny segment gets the 3 px minimum, the rest give way', () => {
  // 400 px track, 3 gaps of 3 px leaves 391 px. 3 px of 391 is about 0.767 percent.
  const w = segmentWidths([1000, 1000, 1000, 1], { trackPx: 400, gapPx: 3, minPx: 3 });
  assert.ok(Math.abs(sum(w) - 100) < 1e-9);
  assert.ok(Math.abs(w[3] - (3 / 391) * 100) < 1e-9);
  assert.ok(w[0] < 33.33 && w[0] > 33);
  // a zero stays zero, it is not drawn
  const z = segmentWidths([5, 0, 5], { trackPx: 300, gapPx: 3, minPx: 3 });
  assert.equal(z[1], 0);
  assert.ok(Math.abs(sum(z) - 100) < 1e-9);
});

test('tickScale: board domain is 60 ms for a 50 ms budget and a 37 ms peak', () => {
  assert.equal(tickScale([28, 30, 29, 31, 33, 29, 37], 50).max, 60);
  assert.equal(tickScale([28, 30], undefined).max, 40);
  assert.equal(tickScale([80, 20], 50).max, 100);
  assert.equal(tickScale([], undefined).max, 1);
  assert.equal(tickScale([0, 0], undefined).max, 1);
});

test('barHeight follows the board: 28 ms is 70 px, 37 ms is 92.5 px of a 150 px plot', () => {
  assert.equal(barHeight(28, 60, 150), 70);
  assert.equal(barHeight(30, 60, 150), 75);
  assert.equal(barHeight(37, 60, 150), 92.5);
  assert.equal(barHeight(-3, 60, 150), 0);
  assert.equal(barHeight(90, 60, 150), 150);
});

test('budgetY sits at the true value (R1), not above it', () => {
  assert.equal(budgetY(50, 60, 150), 125);
  assert.equal(budgetY(50, 50, 150), 150);
  assert.equal(budgetY(70, 60, 150), 150);
  assert.equal(budgetY(0, 60, 150), 0);
  assert.equal(budgetY(50, 0, 150), 0);
});

test('ariaTickBars repeats the board phrasing', () => {
  const pts = [
    { label: 'Sun', value: 28 },
    { label: 'Mon', value: 30 },
    { label: 'Tue', value: 29 },
    { label: 'Wed', value: 31 },
    { label: 'Thu', value: 33 },
    { label: 'Fri', value: 29, flag: 'Crash on Friday' },
    { label: 'Sat', value: 37 },
  ];
  assert.equal(
    ariaTickBars('Average tick time per day in ms', pts, { value: 50, unit: 'ms' }),
    'Average tick time per day in ms: Sun 28, Mon 30, Tue 29, Wed 31, Thu 33, Fri 29, Sat 37. The budget is 50 ms. Crash on Friday.',
  );
  assert.equal(
    ariaTickBars('Average tick time per day in ms', pts.slice(0, 2).map((p) => ({ ...p })), { value: 50, unit: 'ms' }),
    'Average tick time per day in ms: Sun 28, Mon 30. The budget is 50 ms.',
  );
  assert.equal(ariaTickBars('Players per hour', [{ label: '09:00', value: 4 }]), 'Players per hour: 09:00 4.');
});

test('ariaSegments repeats the board phrasing', () => {
  assert.equal(
    ariaSegments('Start took 142 seconds', [
      { label: 'Mod construct', value: 41.6 },
      { label: 'Registry freeze', value: 27.3 },
      { label: 'Common setup', value: 22.8 },
      { label: 'Datapack and loot load', value: 33.1 },
      { label: 'Server start', value: 17.2 },
    ]),
    'Start took 142 seconds: mod construct 41.6, registry freeze 27.3, common setup 22.8, datapack and loot load 33.1, server start 17.2',
  );
  assert.equal(ariaSegments('Nothing here', []), 'Nothing here');
});

test('dayColumnPct scales to the busiest day and gives a quiet day nothing', () => {
  assert.equal(dayColumnPct(5, 10), 50);
  assert.equal(dayColumnPct(10, 10), 100);
  assert.equal(dayColumnPct(0, 10), 0);
  assert.equal(dayColumnPct(3, 0), 0);
});

test('dayGap: 10 px for a week, 3 px for a month', () => {
  assert.equal(dayGap(7), 10);
  assert.equal(dayGap(10), 10);
  assert.equal(dayGap(30), 3);
});

test('ariaDayColumns names each day with its parts', () => {
  assert.equal(
    ariaDayColumns('Events per day, oldest first', [
      { label: 'Fri 30', total: 3 },
      { label: 'Sat 31', total: 0 },
    ]),
    'Events per day, oldest first: Fri 30 3, Sat 31 0.',
  );
});

test('areaPoints spreads x over the width and flips y: the budget line sits where the board puts it', () => {
  const p = areaPoints([0, 30, 60], { max: 60, width: 600, height: 220 });
  assert.equal(p.line, '0,220 300,110 600,0');
  assert.equal(p.area, 'M0,220 L300,110 L600,0 L600,220 L0,220 Z');
  assert.equal(p.budget(50), 36.67);
  assert.equal(p.budget(0), 220);
  assert.equal(p.budget(90), 0);
});

test('areaPoints: one point is a flat line, none is empty, NaN is skipped', () => {
  const one = areaPoints([30], { max: 60, width: 600, height: 220 });
  assert.equal(one.line, '0,110 600,110');
  assert.equal(areaPoints([], { max: 60, width: 600, height: 220 }).line, '');
  const gap = areaPoints([0, Number.NaN, 60], { max: 60, width: 600, height: 220 });
  assert.equal(gap.line, '0,220 600,0');
});

test('areaAxis gives top, middle and zero, as the Live board labels them', () => {
  assert.deepEqual(areaAxis(60), ['60', '30', '0']);
  assert.deepEqual(areaAxis(40), ['40', '20', '0']);
  assert.deepEqual(areaAxis(1), ['1', '0.5', '0']);
});

test('board chart files hold no literal colour, no dash characters and no .tsx imports in the view', () => {
  const view = readFileSync(new URL('../src/kit/charts/boardChartsView.ts', import.meta.url), 'utf8');
  const css = readFileSync(new URL('../src/kit/charts/boardCharts.css', import.meta.url), 'utf8');
  const tsx = readFileSync(new URL('../src/kit/charts/boardCharts.tsx', import.meta.url), 'utf8');
  for (const text of [view, css, tsx]) {
    assert.ok(!/[–—]/.test(text));
    assert.ok(!/#[0-9a-fA-F]{3,8}\b/.test(text));
  }
  assert.ok(!/from '\.\/.*\.tsx?'|\.css/.test(view));
});

test('board charts respect reduced motion in CSS', () => {
  const css = readFileSync(new URL('../src/kit/charts/boardCharts.css', import.meta.url), 'utf8');
  assert.match(css, /prefers-reduced-motion: reduce/);
  assert.match(css, /preserveAspectRatio|bc-area/);
});

test('toneVar paints a token, never a literal', () => {
  assert.equal(toneVar('ch-disk'), 'var(--ch-disk)');
  assert.equal(toneVar('needs-fill'), 'var(--needs-fill)');
  assert.equal(toneVar(undefined), 'var(--ink)');
});
