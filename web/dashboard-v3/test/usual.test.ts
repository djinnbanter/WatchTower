import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { median, usualStartSec } from '../src/pages/startup/usual';

test('median: odd list gives the middle, even list the mean of the middle two, rounded to 0.1', () => {
  assert.equal(median([3, 1, 2]), 2);
  assert.equal(median([4, 1, 2, 3]), 2.5);
  assert.equal(median([129.04, 129.06]), 129.1);
});

test('median: empty or non finite input gives null', () => {
  assert.equal(median([]), null);
  assert.equal(median([Number.NaN]), null);
  assert.equal(median([Number.NaN, 5]), 5);
});

test('usualStartSec: needs three starts, never counts the latest one', () => {
  assert.equal(usualStartSec([]), null);
  assert.equal(usualStartSec([120]), null);
  assert.equal(usualStartSec([120, 140]), null);
  assert.equal(usualStartSec([100, 110, 999]), 105);
  assert.equal(usualStartSec([100, 120, 140, 999]), 120);
});

test('usualStartSec on the preview history is 129.0, the Startup board number', () => {
  const ops = JSON.parse(readFileSync(new URL('../mock/routes/ops-cache.json', import.meta.url), 'utf8'));
  const totals = (ops.startup_profile.boot_history as { total_sec: number }[]).map((b) => b.total_sec);
  assert.equal(totals.length, 12);
  assert.equal(usualStartSec(totals), 129);
});
