import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { freshnessTone, pickIso, secondsUntil } from './freshness';

describe('pickIso', () => {
  it('returns null when nothing parses', () => {
    assert.equal(pickIso(undefined, '', 'nope'), null);
  });

  it('returns the first valid ISO', () => {
    assert.equal(pickIso('bad', '2026-07-30T10:00:00Z'), '2026-07-30T10:00:00Z');
  });
});

describe('secondsUntil', () => {
  it('returns null without a last timestamp or interval', () => {
    assert.equal(secondsUntil(null, 60, Date.now()), null);
    assert.equal(secondsUntil('2026-07-30T10:00:00Z', 0, Date.now()), null);
  });
});

describe('freshnessTone', () => {
  it('is danger when iso is missing', () => {
    assert.equal(freshnessTone(null, 5), 'danger');
  });
});
