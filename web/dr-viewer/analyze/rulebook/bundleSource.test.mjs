import test from 'node:test';
import assert from 'node:assert/strict';
import { gzipSync } from '../../vendor/fflate/fflate.esm.js';
import { parseBundleBytes, chooseRulebook } from './bundleSource.js';

const NEWER = 'This rulebook needs a newer WatchTower.';
const BAD = "'format' in the bundle must be a whole number, 1 or more.";
const ident = (b) => b;
const bytes = (obj) => new TextEncoder().encode(JSON.stringify(obj));
const bundle = (extra) => ({ id: 'watchtower-official', version: '2026.10.31', rules: [], ...extra });

test('missing format reads as 1', () => {
  assert.equal(parseBundleBytes(bytes(bundle({})), ident).version, '2026.10.31');
});

test('null format reads as 1', () => {
  assert.equal(parseBundleBytes(bytes(bundle({ format: null })), ident).version, '2026.10.31');
});

test('format 1 loads', () => {
  assert.equal(parseBundleBytes(bytes(bundle({ format: 1 })), ident).format, 1);
  assert.equal(parseBundleBytes(new TextEncoder().encode('{"version":"1","format":1.0,"rules":[]}'), ident).version, '1');
});

test('a higher format is refused', () => {
  assert.throws(() => parseBundleBytes(bytes(bundle({ format: 2 })), ident), { message: NEWER });
});

test('malformed formats are refused', () => {
  for (const f of [0, -1, 1.5, '1', true, [], {}]) {
    assert.throws(() => parseBundleBytes(bytes(bundle({ format: f })), ident), { message: BAD }, JSON.stringify(f));
  }
});

test('a pack copy with a newer format falls back to the built-in with a note', () => {
  const builtin = parseBundleBytes(bytes(bundle({ format: 1 })), ident);
  const packBytes = gzipSync(bytes(bundle({ version: '2027.01.01', format: 2 })));
  const picked = chooseRulebook(builtin, { bytes: packBytes, version: '2027.01.01' });
  assert.equal(picked.source, 'builtin');
  assert.ok(picked.notes[0].includes(NEWER));
});
