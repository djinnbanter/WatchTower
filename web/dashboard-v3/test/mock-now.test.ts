import assert from 'node:assert/strict';
import { test } from 'node:test';
import { FIXTURE_NOW, shiftDoc, shiftsPath } from '../scripts/mock-now';

const HOUR = 3600_000;

test('ISO times and mtime seconds move by the same span', () => {
  const doc = { updated_at: '2026-10-31T21:45:48Z', inventory: [{ mtime: 1793415600, file: 'a.zip', age_hours: 18.8 }], note: 'plain text', n: 5 };
  const out = JSON.parse(shiftDoc(JSON.stringify(doc), 3 * HOUR));
  assert.equal(out.updated_at, '2026-11-01T00:45:48Z');
  assert.equal(out.inventory[0].mtime, 1793415600 + 3 * 3600);
  assert.equal(out.inventory[0].file, 'a.zip');
  assert.equal(out.inventory[0].age_hours, 18.8);
  assert.equal(out.note, 'plain text');
  assert.equal(out.n, 5);
});

test('a zero span leaves the text alone and bad JSON passes through', () => {
  assert.equal(shiftDoc('{"a":"2026-10-31T21:45:48Z"}', 0), '{"a":"2026-10-31T21:45:48Z"}');
  assert.equal(shiftDoc('not json', HOUR), 'not json');
});

test('only the time bearing routes are shifted', () => {
  for (const p of ['/api/ops-cache', '/api/overview/meta', '/api/data-sources', '/api/health/jobs', '/api/modrinth/status', '/api/mods/tree', '/api/backups/dirs', '/api/backups/scan', '/api/performance/dashboard']) assert.ok(shiftsPath(p), p);
  for (const p of ['/api/live', '/api/settings', '/api/crashes']) assert.ok(!shiftsPath(p), p);
  assert.equal(FIXTURE_NOW, Date.parse('2026-10-31T21:46:00Z'));
});
