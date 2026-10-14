import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  SPARK_TREE_MAX_NODES,
  normalizeSparkView,
  pickDefaultSparkPath,
  sparkProfileMissing,
} from './desk-route.ts';

describe('desk-route', () => {
  it('normalizes unknown view to overview', () => {
    assert.equal(normalizeSparkView(undefined), 'overview');
    assert.equal(normalizeSparkView('calls'), 'calls');
    assert.equal(normalizeSparkView('not-a-tab'), 'overview');
  });

  it('picks report path when ready, else first ready', () => {
    const ready = ['watchtower/spark-upload/a.sparkprofile', 'watchtower/spark-upload/b.sparkprofile'];
    assert.equal(pickDefaultSparkPath(ready[1], ready), ready[1]);
    assert.equal(pickDefaultSparkPath('missing', ready), ready[0]);
    assert.equal(pickDefaultSparkPath('', []), '');
  });

  it('treats a requested path not in the list as missing', () => {
    assert.equal(sparkProfileMissing('x', ['a', 'b']), true);
    assert.equal(sparkProfileMissing('a', ['a']), false);
    assert.equal(sparkProfileMissing('', ['a']), false);
  });

  it('exports tree max nodes 250000', () => {
    assert.equal(SPARK_TREE_MAX_NODES, 250000);
  });
});
