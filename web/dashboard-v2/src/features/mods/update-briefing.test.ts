import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  bandBadgeLabel,
  briefingCounts,
  briefingLead,
  briefingSectionTitle,
  collapseSafeByDefault,
} from './update-briefing.ts';

describe('briefingLead', () => {
  it('puts breaks first', () => {
    const lead = briefingLead({ total: 84, safe: 45, caution: 13, breaking: 3, unknown: 23 });
    assert.match(lead, /84 newer jars/);
    assert.match(lead, /3 would break this pack/);
    assert.ok(lead.includes('start there'));
  });

  it('does not pretend Safe when only unknown remains', () => {
    const lead = briefingLead({ total: 10, safe: 0, caution: 0, breaking: 0, unknown: 10 });
    assert.match(lead, /could not judge pack impact/);
    assert.doesNotMatch(lead, /did not find pack blockers/);
  });

  it('is quiet when everything is Safe', () => {
    assert.equal(
      briefingLead({ total: 12, safe: 12, caution: 0, breaking: 0, unknown: 0 }),
      '12 newer jars. WatchTower did not find pack blockers.',
    );
  });
});

describe('briefingCounts / labels', () => {
  it('counts bands', () => {
    const c = briefingCounts([
      { band: 'safe' },
      { band: 'safe' },
      { band: 'caution' },
      { band: 'breaking' },
      { band: 'unknown' },
    ]);
    assert.deepEqual(c, { total: 5, safe: 2, caution: 1, breaking: 1, unknown: 1 });
  });

  it('uses Caution not Paired', () => {
    assert.equal(bandBadgeLabel('caution'), 'Caution');
    assert.equal(briefingSectionTitle('caution', 13), 'Look before you swap (13)');
  });

  it('collapses a large Safe pile when something needs attention', () => {
    assert.equal(
      collapseSafeByDefault({ total: 50, safe: 45, caution: 5, breaking: 0, unknown: 0 }),
      true,
    );
    assert.equal(
      collapseSafeByDefault({ total: 5, safe: 5, caution: 0, breaking: 0, unknown: 0 }),
      false,
    );
  });
});
