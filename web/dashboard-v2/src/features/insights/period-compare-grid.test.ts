import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  bucketDailyIntoWeeks,
  formatCompareLabel,
  invertDeltaKey,
  periodCompareWindowCopy,
  weekSeriesForKey,
} from './period-compare-utils.ts';

describe('period compare helpers', () => {
  it('formats metric keys as plain labels', () => {
    assert.equal(formatCompareLabel('mspt_avg'), 'MSPT avg');
    assert.equal(formatCompareLabel('low_tps_minutes'), 'Low-TPS minutes');
  });

  it('inverts delta tone for lower-is-better metrics', () => {
    assert.equal(invertDeltaKey('mspt_avg'), true);
    assert.equal(invertDeltaKey('low_tps_minutes'), true);
    assert.equal(invertDeltaKey('players_peak'), false);
    assert.equal(invertDeltaKey('tps_avg'), false);
  });

  it('labels 30d as four weeks', () => {
    assert.equal(periodCompareWindowCopy('30d').section, 'Past 4 Weeks');
    assert.equal(periodCompareWindowCopy('30d').now, 'This 4w');
    assert.equal(periodCompareWindowCopy('7d').section, 'Past 7 Days');
  });

  it('buckets the last 28 days into four weeks', () => {
    const rows = Array.from({ length: 30 }, (_, i) => {
      const day = String(i + 1).padStart(2, '0');
      return {
        date: `2026-08-${day}`,
        mspt: 10 + i,
        lowTps: i,
        playersPeak: i + 1,
      };
    });
    const weeks = bucketDailyIntoWeeks(rows);
    assert.equal(weeks.length, 4);
    assert.equal(weeks[0]?.start, '2026-08-03');
    assert.equal(weeks[3]?.start, '2026-08-24');
    const mspt = weekSeriesForKey('mspt_avg', weeks);
    const lowTps = weekSeriesForKey('low_tps_minutes', weeks);
    const peaks = weekSeriesForKey('players_peak', weeks);
    assert.equal(mspt?.length, 4);
    assert.equal(lowTps?.length, 4);
    assert.equal(peaks?.length, 4);
    assert.equal(weekSeriesForKey('outlier_count', weeks), null);
  });
});
