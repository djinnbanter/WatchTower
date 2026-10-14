import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { pieLegendRows } from './pie-legend.ts';

describe('pieLegendRows', () => {
  it('maps empty segments to empty rows', () => {
    assert.deepEqual(pieLegendRows([]), []);
  });

  it('computes sharePct from values', () => {
    const rows = pieLegendRows([
      { name: 'Zombie', value: 10, fill: '#a' },
      { name: 'Pig', value: 10, fill: '#b' },
    ]);
    assert.equal(rows.length, 2);
    assert.equal(rows[0].sharePct, 50);
    assert.equal(rows[1].sharePct, 50);
  });

  it('uses 0 share when total is 0', () => {
    const rows = pieLegendRows([{ name: 'None', value: 0, fill: '#a' }]);
    assert.equal(rows[0].sharePct, 0);
  });
});
