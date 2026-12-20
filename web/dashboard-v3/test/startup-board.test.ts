import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  axisTop,
  changeText,
  columnAria,
  historyAria,
  miniAxisTop,
  miniChartAria,
  rn,
  sayPart,
  trendText,
} from '../src/pages/startup/board';

const DASH = /[–—]/;

test('axisTop rounds the tallest start up to a 50 s mark, like the 150 s axis on DeskStartup', () => {
  assert.equal(axisTop(142), 150);
  assert.equal(axisTop(150), 150);
  assert.equal(axisTop(150.1), 200);
  assert.equal(axisTop(12), 50);
  assert.equal(axisTop(0), 50);
  assert.equal(axisTop(Number.NaN), 50);
});

test('miniAxisTop gives even marks: 0, half, top, never under 20', () => {
  assert.equal(miniAxisTop(33.1), 40);
  assert.equal(miniAxisTop(41.9), 60);
  assert.equal(miniAxisTop(3), 20);
  assert.equal(miniAxisTop(20), 20);
});

test('changeText follows the board: about the same under 1 s, a real minus sign otherwise', () => {
  assert.equal(changeText(12.3), '+12.3 s');
  assert.equal(changeText(-4.1), '−4.1 s');
  assert.equal(changeText(0.6), 'about the same');
  assert.equal(changeText(-0.9), 'about the same');
  assert.equal(changeText(1), '+1.0 s');
  assert.equal(changeText(null), 'Not reported');
  assert.ok(!DASH.test(changeText(-4.1)));
});

test('rn drops a trailing zero and sayPart reads the datapack part as a phrase', () => {
  assert.equal(rn(142), '142');
  assert.equal(rn(13.04), '13');
  assert.equal(rn(129.46), '129.5');
  assert.equal(sayPart('datapack_load', 'Datapack / loot load'), 'datapack and loot loading');
  assert.equal(sayPart('construct', 'Mod construct'), 'mod construct');
});

const LABELS = ['Sat 10 Oct', 'Tue 13 Oct', 'Thu 15 Oct', 'Sat 17 Oct', 'Mon 19 Oct', 'Tue 20 Oct', 'Thu 22 Oct', 'Sat 24 Oct', 'Mon 26 Oct', 'Tue 27 Oct', 'Thu 29 Oct', 'Fri 30 Oct'];
const DATAPACK = [21.2, 20.8, 20.6, 21.1, 20.8, 21.0, 20.7, 20.8, 20.8, 20.6, 27.4, 33.1];

test('trendText: a streak above the usual names the first start of the streak and says it grew', () => {
  const t = trendText({ values: DATAPACK, labels: LABELS, active: 11, usual: 20.8 });
  assert.equal(t, 'Above its usual since Thu 29 Oct. It grew again on this start.');
});

test('trendText: a streak that did not grow on the last start does not say it grew', () => {
  const values = [...DATAPACK];
  values[11] = 27.0;
  const t = trendText({ values, labels: LABELS, active: 11, usual: 20.8 });
  assert.equal(t, 'Above its usual since Thu 29 Oct.');
});

test('trendText: a quiet part gives its normal range', () => {
  const t = trendText({ values: [41.9, 41.2, 40.6, 41.7, 41.0, 41.5, 40.9, 41.2, 41.3, 40.9, 41.4, 41.6], labels: LABELS, active: 11, usual: 41.2 });
  assert.equal(t, 'About usual on this start. Its normal range is 40.6 to 41.9 s.');
});

test('trendText: a little slower or faster than usual', () => {
  const slow = trendText({ values: [20, 20, 20, 20, 21.5], labels: LABELS, active: 4, usual: 20 });
  assert.equal(slow, 'A little slower than usual on this start, inside its normal range of 20.0 to 21.5 s.');
  const fast = trendText({ values: [20, 20, 20, 20, 18.8], labels: LABELS, active: 4, usual: 20 });
  assert.equal(fast, 'A little faster than usual on this start, inside its normal range of 18.8 to 20.0 s.');
});

test('trendText: an older start picked in a streak names where the streak began, no growth claim', () => {
  const t = trendText({ values: DATAPACK, labels: LABELS, active: 10, usual: 20.8 });
  assert.equal(t, 'Above its usual since Thu 29 Oct.');
});

test('trendText: outliers earlier in the history are named, and a missing value for the picked start gives nothing', () => {
  const values = [21, 21, 21, 29, 21, 21, 21, 21];
  const t = trendText({ values, labels: LABELS, active: 7, usual: 21 });
  assert.equal(t, 'About usual on this start. Its normal range is 21.0 to 21.0 s. It ran longer on Sat 17 Oct.');
  assert.equal(trendText({ values: [21, null, 21], labels: LABELS, active: 1, usual: 21 }), '');
});

test('spoken labels match the board strings', () => {
  assert.equal(
    columnAria({ label: 'Sat 10 Oct', doneClock: '19:02', total: 131.2, status: 'ok', partLabel: 'Datapack / loot load', partSec: 21.2 }),
    'Sat 10 Oct, done at 19:02, 131.2 seconds, clean. Datapack / loot load 21.2 s.',
  );
  assert.equal(
    columnAria({ label: 'Fri 30 Oct', doneClock: '07:47', total: 142, status: 'warnings', partLabel: 'Datapack / loot load', partSec: 33.1 }),
    'Fri 30 Oct, done at 07:47, 142.0 seconds, with warnings. Datapack / loot load 33.1 s.',
  );
  assert.equal(
    columnAria({ label: 'Mon 12 Oct', doneClock: '', total: 90, status: 'failed', partLabel: null, partSec: null }),
    'Mon 12 Oct, 90.0 seconds, failed.',
  );
  assert.equal(
    historyAria([{ label: 'Sat 10 Oct', total: 131.2 }, { label: 'Fri 30 Oct', total: 142 }], 'Datapack / loot load'),
    'Start times for the last 2 starts, in seconds: Sat 10 Oct 131.2, Fri 30 Oct 142.0. Datapack / loot load is highlighted.',
  );
  assert.equal(
    miniChartAria('Datapack / loot load', [{ label: 'Sat 10 Oct', sec: 21.2 }, { label: 'Fri 30 Oct', sec: 33.1 }], 20.8),
    'Datapack / loot load over the last 2 starts, in seconds: Sat 10 Oct 21.2, Fri 30 Oct 33.1. Usual 20.8 s.',
  );
  assert.equal(
    miniChartAria('Mod construct', [{ label: 'Sat 10 Oct', sec: 41.9 }], null),
    'Mod construct over the last 1 start, in seconds: Sat 10 Oct 41.9.',
  );
});
