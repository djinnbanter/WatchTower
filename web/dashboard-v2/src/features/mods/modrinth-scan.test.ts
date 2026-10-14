import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { formatEta, pct, stageStatus, bandStatus, MODRINTH_STAGE_BANDS, scanRowTitle, scanRowId, classifyScanRows, modrinthLookupLead } from './modrinth-scan.ts';

describe('stageStatus', () => {
  it('marks all stages done when the scan succeeded', () => {
    assert.equal(stageStatus('hash', 'compat', false, true), 'done');
    assert.equal(stageStatus('done', 'done', false, true), 'done');
  });

  it('marks the current running stage active and later ones pending', () => {
    assert.equal(stageStatus('prepare', 'hash', true, null), 'done');
    assert.equal(stageStatus('hash', 'hash', true, null), 'active');
    assert.equal(stageStatus('projects', 'hash', true, null), 'pending');
  });

  it('on failure marks up to the active stage done', () => {
    assert.equal(stageStatus('hash', 'projects', false, false), 'done');
    assert.equal(stageStatus('compat', 'projects', false, false), 'pending');
  });
});

describe('formatEta / pct', () => {
  it('formats seconds and percents', () => {
    assert.equal(formatEta(12), '~12s');
    assert.equal(formatEta(90), '~1m 30s');
    assert.equal(formatEta(null), null);
    assert.equal(pct(41.2), '41%');
    assert.equal(pct(null), '—');
  });
});

describe('stage bands', () => {
  it('rolls nine stages into four desk bands', () => {
    assert.equal(bandStatus(MODRINTH_STAGE_BANDS[0], 'hash', true, null), 'active');
    assert.equal(bandStatus(MODRINTH_STAGE_BANDS[1], 'hash', true, null), 'pending');
    assert.equal(bandStatus(MODRINTH_STAGE_BANDS[0], 'projects', true, null), 'done');
    assert.equal(bandStatus(MODRINTH_STAGE_BANDS[3], 'done', false, true), 'done');
  });
});

describe('scan rows / lead', () => {
  it('prefers Modrinth titles over filename ids', () => {
    assert.equal(
      scanRowTitle({ id: '_neoforge_ctov', display_name: 'Ctov', modrinth_title: 'CTOV' }),
      'CTOV',
    );
  });

  it('splits matched, unmatched, and outdated', () => {
    const c = classifyScanRows([
      { id: 'a', modrinth_project_id: 'x', modrinth_outdated: true, modrinth_title: 'A' },
      { id: 'b', modrinth_slug: 'jei' },
      { id: 'c', display_name: 'Loose jar' },
    ]);
    assert.equal(c.matched.length, 2);
    assert.equal(c.outdated.length, 1);
    assert.equal(c.unmatched.map(scanRowId).join(), 'c');
  });

  it('treats summary-only top_outdated as newer jars', () => {
    const c = classifyScanRows([{ mod_id: 'a', title: 'Aeroworks' }]);
    assert.equal(c.outdated.length, 1);
    assert.equal(scanRowTitle(c.outdated[0]), 'Aeroworks');
  });

  it('writes a coverage lead after a scan', () => {
    assert.match(
      modrinthLookupLead({
        coverage: 98,
        matched: 231,
        jars: 235,
        outdated: 85,
        unmatched: 4,
        scanned: true,
      }),
      /98% of this pack is on Modrinth/,
    );
    assert.match(
      modrinthLookupLead({
        coverage: null,
        matched: null,
        jars: null,
        outdated: null,
        unmatched: null,
        scanned: false,
      }),
      /never downloads/,
    );
  });
});
