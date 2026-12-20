import { test } from 'node:test';
import assert from 'node:assert/strict';
import { resolveLimits, parseConf, parseJavaInt, parseJavaDouble } from './limits.js';

const bundle = {
  limits: { 'limit.band.disk_pct.danger': 85, 'limit.backup.stale_hours': 24, 'limit.band.tps.warn': 19.5 },
  limitMeta: {
    'limit.band.disk_pct.danger': { conf: 'DISK_WARN_PCT', min: 50, max: 99, display: true },
    'limit.backup.stale_hours': { conf: 'BACKUP_STALE_HOURS', min: 1, max: 720 },
    'limit.band.tps.warn': { conf: 'TPS_WARN' },
  },
};

test('conf key from limitMeta beats the bundle', () => {
  assert.equal(resolveLimits(bundle, 'DISK_WARN_PCT=95\n')['limit.band.disk_pct.danger'], 95);
});

test('null or missing conf keeps the bundle value', () => {
  assert.equal(resolveLimits(bundle, null)['limit.band.disk_pct.danger'], 85);
  assert.equal(resolveLimits(bundle)['limit.band.disk_pct.danger'], 85);
  assert.equal(resolveLimits(bundle, 'OTHER=1')['limit.band.disk_pct.danger'], 85);
});

test('conf is clamped by min and max', () => {
  assert.equal(resolveLimits(bundle, 'BACKUP_STALE_HOURS=5000')['limit.backup.stale_hours'], 720);
  assert.equal(resolveLimits(bundle, 'BACKUP_STALE_HOURS=0')['limit.backup.stale_hours'], 1);
  assert.equal(resolveLimits(bundle, 'DISK_WARN_PCT=10')['limit.band.disk_pct.danger'], 50);
});

test('blank and bad values are unset', () => {
  for (const v of ['', '   ', 'abc', 'NaN', 'Infinity']) {
    assert.equal(resolveLimits(bundle, `DISK_WARN_PCT=${v}`)['limit.band.disk_pct.danger'], 85, v);
  }
});

test('old dotted-to-underscore form is the fallback', () => {
  assert.equal(resolveLimits(bundle, 'band_disk_pct_danger=70')['limit.band.disk_pct.danger'], 70);
  // the new name wins when both are present
  assert.equal(resolveLimits(bundle, 'band_disk_pct_danger=70\nDISK_WARN_PCT=90')['limit.band.disk_pct.danger'], 90);
});

test('a bad ConfKeys value is unset and does not fall back to the old form', () => {
  assert.equal(resolveLimits(bundle, 'DISK_WARN_PCT=abc\nband_disk_pct_danger=70')['limit.band.disk_pct.danger'], 85);
});

test('limits without a limitMeta entry take the old forms', () => {
  assert.equal(resolveLimits({ limits: { mspt_limit: 90 } }, 'mspt_limit=80')['mspt_limit'], 80);
});

test('conf is read like WatchtowerConf: own-line comments only, spaces around = fine', () => {
  assert.equal(resolveLimits(bundle, '# x\nTPS_WARN = 18.5\n')['limit.band.tps.warn'], 18.5);
  // Java keeps "# note" in the value, so the number is bad and the book value stays
  assert.equal(resolveLimits(bundle, 'TPS_WARN = 18.5 # note\n')['limit.band.tps.warn'], 19.5);
});

test('parseConf mirrors WatchtowerConf.parse', () => {
  const m = parseConf('﻿A=1\r\nb=2\nC_1 = "x y" \n# D=4\nE=\'q\'\nF="a"b"\nA=9\n lower=1\n');
  assert.equal(m.get('A'), '9');
  assert.equal(m.get('C_1'), 'x y');
  assert.equal(m.get('E'), 'q');
  assert.equal(m.get('F'), '"a"b"');
  assert.equal(m.has('b'), false);
  assert.equal(m.has('D'), false);
  assert.equal(m.has('lower'), false);
});

test('quotes and + sign are accepted like Java', () => {
  assert.equal(resolveLimits(bundle, 'DISK_WARN_PCT="95"')['limit.band.disk_pct.danger'], 95);
  assert.equal(resolveLimits(bundle, 'DISK_WARN_PCT=+95')['limit.band.disk_pct.danger'], 95);
});

test('Java int and double grammar', () => {
  assert.equal(parseJavaInt('+95'), 95);
  assert.equal(parseJavaInt('-3'), -3);
  assert.equal(parseJavaInt('2147483647'), 2147483647);
  for (const bad of ['99999999999', '2147483648', '0x10', '95.0', '', ' ', '1e2', '95d']) {
    assert.equal(parseJavaInt(bad), null, bad);
  }
  assert.equal(parseJavaDouble('+95'), 95);
  assert.equal(parseJavaDouble('95d'), 95);
  assert.equal(parseJavaDouble('95F'), 95);
  assert.equal(parseJavaDouble('.5'), 0.5);
  assert.equal(parseJavaDouble('5.'), 5);
  assert.equal(parseJavaDouble('1e2'), 100);
  assert.equal(parseJavaDouble('0x1p3'), 8);
  assert.equal(parseJavaDouble('0x1.8p1'), 3);
  for (const bad of ['0x10', 'NaN', 'Infinity', '-Infinity', '1e999', '', 'abc', '1_0', '1,5', 'e5']) {
    assert.equal(parseJavaDouble(bad), null, bad);
  }
});

test('an int key takes whole numbers only', () => {
  const b = { limits: { 'limit.band.disk_pct.danger': 85 },
    limitMeta: { 'limit.band.disk_pct.danger': { conf: 'DISK_WARN_PCT', int: true } } };
  assert.equal(resolveLimits(b, 'DISK_WARN_PCT=95.5')['limit.band.disk_pct.danger'], 85);
  assert.equal(resolveLimits(b, 'DISK_WARN_PCT= 95 ')['limit.band.disk_pct.danger'], 95);
  assert.equal(resolveLimits(bundle, 'TPS_WARN=18.5')['limit.band.tps.warn'], 18.5);
});
