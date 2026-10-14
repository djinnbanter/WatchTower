import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  includesForPreset,
  estimateCatalogBytes,
  composePayloadFromIncludes,
  qualityWarningFromGate,
  discordSummaryLines,
} from './desk-support-jobs.ts';

const catalog = {
  logs: [
    { name: 'latest.log', size: 120000 },
    { name: 'debug.log', size: 80000 },
  ],
  crashes: [{ file: 'crash-a.txt', size: 12000 }],
  spark: [{ path: 'a.spark', size: 1800000 }],
  stores: {
    ops_cache: { present: true, size: 50000 },
    watchtower_conf: { present: true, size: 2000 },
    live_history: { present: false, size: 999 },
  },
};

describe('includesForPreset', () => {
  it('Quick is logs + stores only', () => {
    assert.deepEqual(includesForPreset('QUICK'), {
      includeLogs: true,
      includeCrashes: false,
      includeSpark: false,
      includeStores: true,
    });
  });

  it('WatchTower bug is logs + crashes + stores, no Spark', () => {
    assert.deepEqual(includesForPreset('WATCHTOWER_BUG'), {
      includeLogs: true,
      includeCrashes: true,
      includeSpark: false,
      includeStores: true,
    });
  });

  it('Server issue and Full evidence include all four', () => {
    assert.deepEqual(includesForPreset('SERVER_TRIAGE').includeSpark, true);
    assert.deepEqual(includesForPreset('FULL_EVIDENCE').includeCrashes, true);
  });
});

describe('estimateCatalogBytes', () => {
  it('returns null when catalog is missing', () => {
    assert.equal(estimateCatalogBytes(null, includesForPreset('QUICK')), null);
  });

  it('sums finite sizes for checked categories only', () => {
    const n = estimateCatalogBytes(catalog, includesForPreset('QUICK'));
    assert.equal(n, 120000 + 80000 + 50000 + 2000);
  });

  it('omits missing sizes instead of inventing 0 or 20_000', () => {
    const n = estimateCatalogBytes(
      { logs: [{ name: 'x.log' }], stores: {} },
      { includeLogs: true, includeCrashes: false, includeSpark: false, includeStores: false },
    );
    assert.equal(n, 0);
  });

  it('ignores stores that are not present', () => {
    const n = estimateCatalogBytes(catalog, {
      includeLogs: false,
      includeCrashes: false,
      includeSpark: false,
      includeStores: true,
    });
    assert.equal(n, 52000);
  });
});

describe('composePayloadFromIncludes', () => {
  it('maps toggles to include_* flags and category', () => {
    const p = composePayloadFromIncludes('QUICK', includesForPreset('QUICK'), catalog);
    assert.equal(p.preset, 'QUICK');
    assert.equal(p.include_logs, true);
    assert.equal(p.include_crashes, false);
    assert.equal(p.include_spark, false);
    assert.equal(p.include_ops, true);
    assert.equal(p.include_settings, true);
    assert.equal(p.log_mode, 'tail');
    assert.equal(p.category, 'other');
  });

  it('Full evidence uses log_mode full', () => {
    const p = composePayloadFromIncludes(
      'FULL_EVIDENCE',
      includesForPreset('FULL_EVIDENCE'),
      catalog,
    );
    assert.equal(p.log_mode, 'full');
    assert.equal(p.category, 'server_lag');
  });
});

describe('qualityWarningFromGate', () => {
  it('returns the first warn message', () => {
    assert.equal(
      qualityWarningFromGate({
        checks: [
          { status: 'pass', message: 'ok' },
          { status: 'warn', message: 'Need a crash report' },
        ],
      }),
      'Need a crash report',
    );
  });

  it('returns null when there is no warn', () => {
    assert.equal(qualityWarningFromGate({ checks: [{ status: 'pass' }] }), null);
    assert.equal(qualityWarningFromGate(null), null);
  });
});

describe('discordSummaryLines', () => {
  it('does not invent NeoForge when identity is empty', () => {
    const text = discordSummaryLines('QUICK', includesForPreset('QUICK'), 252000, {});
    assert.equal(text.includes('NeoForge 1.21'), false);
    assert.equal(text.includes('QUICK'), true);
  });
});
