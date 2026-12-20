import { test } from 'node:test';
import assert from 'node:assert/strict';
import { zipSync, strToU8 } from '../vendor/fflate/fflate.esm.js';
import { ingestZip } from './ingest.js';
import { resolveLimits } from './rulebook/limits.js';

const book = {
  limits: { 'limit.band.disk_pct.danger': 85 },
  limitMeta: { 'limit.band.disk_pct.danger': { conf: 'DISK_WARN_PCT', min: 50, max: 99, display: true } },
};

function zip(entries) {
  const files = {};
  for (const [name, text] of Object.entries(entries)) files[name] = strToU8(text);
  const u8 = zipSync(files);
  return u8.buffer.slice(u8.byteOffset, u8.byteOffset + u8.byteLength);
}

test('a support pack conf-redacted.conf reaches the disk limit', async () => {
  const bundle = await ingestZip(zip({ 'watchtower/conf-redacted.conf': 'DISK_WARN_PCT=95\nDASHBOARD_PASSWORD=<redacted>\n' }));
  assert.equal(resolveLimits(book, bundle.confText)['limit.band.disk_pct.danger'], 95);
});

test('a real watchtower.conf beats the redacted copy in either order', async () => {
  const a = await ingestZip(zip({ 'watchtower/watchtower.conf': 'DISK_WARN_PCT=90\n', 'watchtower/conf-redacted.conf': 'DISK_WARN_PCT=95\n' }));
  const b = await ingestZip(zip({ 'watchtower/conf-redacted.conf': 'DISK_WARN_PCT=95\n', 'watchtower/watchtower.conf': 'DISK_WARN_PCT=90\n' }));
  assert.equal(resolveLimits(book, a.confText)['limit.band.disk_pct.danger'], 90);
  assert.equal(resolveLimits(book, b.confText)['limit.band.disk_pct.danger'], 90);
});

test('a pack with no conf keeps the book value', async () => {
  const bundle = await ingestZip(zip({ 'logs/latest.log': 'x\n' }));
  assert.equal(resolveLimits(book, bundle.confText)['limit.band.disk_pct.danger'], 85);
});
