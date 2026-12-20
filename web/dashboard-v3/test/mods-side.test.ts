// Beta.5 task 1.3: "Keep on the server" is a protection flag, not a side (maintainer, 15 Dec findings).
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { classifySide } from '../src/pages/mods/view';
import { packLineBoard, sideFact } from '../src/pages/mods/board';

test('a kept mod that runs on both sides reads Both, with the keep note', () => {
  const s = classifySide('both', undefined, true, ['ecosystem:create'], true);
  assert.equal(s.bucket, 'both');
  assert.equal(s.label, 'Both');
  assert.equal(s.summary.keepOnServer, true);
  assert.notEqual(s.label, 'Server only');
});

test('Modrinth server required and client unsupported reads Server only', () => {
  const s = classifySide('server_required', undefined, true, ['modrinth:server_required'], false);
  assert.equal(s.bucket, 'server');
  assert.equal(s.label, 'Server only');
  assert.equal(s.summary.keepOnServer, undefined);
});

test('a kept mod with no Modrinth data is Unknown plus the keep note', () => {
  const s = classifySide('', undefined, false, ['SERVER_REQUIRED_IDS'], true);
  assert.equal(s.bucket, 'unknown');
  assert.equal(s.label, 'Unknown');
  assert.equal(s.summary.keepOnServer, true);
  assert.match(s.summary.advice, /Keep this jar on the server/);
});

test('the side fact never says players do not need a kept mod unless it is server only', () => {
  assert.equal(sideFact('both', true), 'Both, keep it on the server');
  assert.equal(sideFact('unknown', true), 'Side unknown, keep it on the server');
  assert.equal(sideFact('server', true), 'Server, players don’t need it');
  assert.equal(sideFact('both'), 'Both, players need it too');
});

test('the header counts add up to the total', () => {
  const line = packLineBoard({ total: 10, server: 2, client: 1, unknown: 3 });
  assert.equal(line, '10 mods: 4 for both sides, 2 server only, 1 client only, 3 side unknown');
  const nums = [...line.split(':')[1].matchAll(/(\d+)/g)].map((m) => Number(m[1]));
  assert.equal(nums.reduce((a, b) => a + b, 0), 10);
  // No unknown count: the old line, unchanged.
  assert.equal(packLineBoard({ total: 1, server: 0, client: 0 }), '1 mod: 1 for both sides, 0 server only, 0 client only');
});
