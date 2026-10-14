import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { groupCrashes } from './groups.ts';

describe('groupCrashes', () => {
  it('empty rows yields zero groups and does not throw', () => {
    const out = groupCrashes([]);
    assert.deepEqual(out.groups, []);
    assert.equal(out.count, 0);
    assert.equal(out.unreviewed, 0);
    assert.equal(out.unreviewed_groups, 0);
  });

  it('nullish-looking empty list is safe', () => {
    const out = groupCrashes([] as never[]);
    assert.equal(out.groups.length, 0);
  });
});
