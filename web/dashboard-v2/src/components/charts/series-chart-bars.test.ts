import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { barCategoryGapForPoints, barMaxSizeForPoints } from './series-bar-size.ts';

describe('sparse bar sizing', () => {
  it('thickens bars when there are only a couple of samples', () => {
    assert.equal(barMaxSizeForPoints(2), 64);
    assert.equal(barMaxSizeForPoints(4), 40);
    assert.ok(barMaxSizeForPoints(2) > barMaxSizeForPoints(60));
  });

  it('thickens 5m / 15m live windows', () => {
    assert.equal(barMaxSizeForPoints(11), 28);
    assert.equal(barMaxSizeForPoints(11, 1, 5 * 60_000), 28);
    assert.equal(barMaxSizeForPoints(24, 1, 15 * 60_000), 16);
  });

  it('keeps dense live charts thin', () => {
    assert.equal(barMaxSizeForPoints(60), 10);
    assert.equal(barMaxSizeForPoints(8, 2), 6);
  });

  it('widens category slots for short series', () => {
    assert.equal(barCategoryGapForPoints(2), '24%');
    assert.equal(barCategoryGapForPoints(11), '12%');
    assert.equal(barCategoryGapForPoints(60), '8%');
  });
});
