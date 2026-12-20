import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireSupportCatalog } from '../src/api/wire.gen';
import { ESTIMATE_NOTE, NO_FILTER, pickerFiles, visibleFiles } from '../src/pages/support/picker';
import { MB, buildCatalog, presetLabel } from '../src/pages/support/view';

const cat = buildCatalog({
  bundle_version: 3, soft_budget_bytes: 25 * MB, hard_budget_bytes: 100 * MB, hangs: [], rulebook: [], presets: [],
  logs: [
    { name: 'latest.log', size: 6 * MB, mtime: 5, gz: false },
    { name: '2026-11-24-1.log.gz', size: 1 * MB, mtime: 1, gz: true },
  ],
  crashes: [
    { file: 'crash-a-server.txt', label: 'Crash A', mtime: 3, size: 100000 },
    { file: 'crash-b-server.txt', label: 'Crash B', mtime: 2, size: 120000 },
  ],
  spark: [], stores: {},
} as unknown as WireSupportCatalog);

test('the picker opened for crashes lists only crash files, newest first', () => {
  const files = pickerFiles(cat, 'crash');
  assert.deepEqual(files.map((f) => f.name), ['crash-a-server.txt', 'crash-b-server.txt']);
  assert.ok(files.every((f) => f.kind === 'crash'));
  assert.equal(visibleFiles(files, NO_FILTER, 100).length, 2);
});

test('the picker opened for logs lists only logs; with no kind it lists both', () => {
  assert.deepEqual(pickerFiles(cat, 'log').map((f) => f.name), ['latest.log', '2026-11-24-1.log.gz']);
  assert.equal(pickerFiles(cat).length, 4);
});

test('the footer sentence is exact', () => {
  assert.equal(ESTIMATE_NOTE, 'An estimate. Plain logs count at about a tenth of their size once zipped; .gz logs count at their own size.');
});

test('picking Custom gives the label Custom', () => {
  assert.equal(presetLabel('CUSTOM'), 'Custom');
});
