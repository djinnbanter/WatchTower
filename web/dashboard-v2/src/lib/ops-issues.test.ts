import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { openIssueCount, openIssuesLive } from './ops-issues.ts';

describe('openIssuesLive', () => {
  it('keeps only status open', () => {
    const rows = openIssuesLive({
      issues_live: [
        { id: 'a', status: 'open', message: 'one' },
        { id: 'b', status: 'resolved', message: 'two' },
        { id: 'c', status: 'OPEN', message: 'three' },
      ],
    });
    assert.deepEqual(
      rows.map((r) => r.id),
      ['a', 'c'],
    );
  });

  it('treats missing status as open', () => {
    assert.equal(openIssueCount({ issues_live: [{ id: 'x' }] }), 1);
  });

  it('returns empty for missing payload', () => {
    assert.deepEqual(openIssuesLive(null), []);
    assert.equal(openIssueCount({}), 0);
  });
});
