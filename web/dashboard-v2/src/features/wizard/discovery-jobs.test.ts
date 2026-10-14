import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { discoveryStagesFromStatus } from './discovery-jobs.ts';

describe('discoveryStagesFromStatus', () => {
  it('returns empty when status is missing or has no stage', () => {
    assert.deepEqual(discoveryStagesFromStatus(null), []);
    assert.deepEqual(discoveryStagesFromStatus({ running: false, success: null, stage: null }), []);
    assert.deepEqual(discoveryStagesFromStatus({}), []);
  });

  it('does not invent a percent when stages are missing', () => {
    const rows = discoveryStagesFromStatus({ running: true });
    assert.equal(rows.length, 0);
  });

  it('marks stages before current as done', () => {
    const rows = discoveryStagesFromStatus({
      stage: 'analyze',
      stage_label: 'Analyzing health and crashes',
    });
    assert.equal(rows.length, 7);
    assert.equal(rows[0]?.id, 'window');
    assert.equal(rows[0]?.state, 'done');
    assert.equal(rows[2]?.id, 'analyze');
    assert.equal(rows[2]?.state, 'current');
    assert.equal(rows[2]?.label, 'Analyzing health and crashes');
    assert.equal(rows[3]?.state, 'pending');
  });
});
