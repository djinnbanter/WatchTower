import assert from 'node:assert/strict';
import test from 'node:test';
import { ApiError } from '../src/api/client';
import { canViewResult, reopenFailure, requestFromHistoryEntry, resultRows } from '../src/pages/mods/mutateView';
import { parseModHistory } from '../src/pages/mods/view';

function entries(raw: Array<Record<string, unknown>>) {
  return parseModHistory({ entries: raw }, new Map()).entries;
}

const UPDATE = {
  id: 'mh-1',
  at: '2026-10-31T18:10:00Z',
  source: 'watchtower',
  action: 'batch_update',
  job_id: 'mut_1',
  summary: 'Updated 2 mods',
  items: [
    { kind: 'updated', mod_id: 'create', display_name: 'Create', jar: 'create-6.0.10.jar', version: '6.0.10' },
    { kind: 'updated', mod_id: 'jei', display_name: 'JEI', jar: 'jei-19.jar', version: '19' },
  ],
};

test('a WatchTower update row with a job id can be reopened', () => {
  const [e] = entries([UPDATE]);
  assert.equal(e!.jobId, 'mut_1');
  assert.equal(canViewResult(e!), true);
});

test('rows without a job id, by-hand rows and command-line undo rows cannot', () => {
  const list = entries([
    { ...UPDATE, id: 'a', job_id: undefined },
    { ...UPDATE, id: 'b', source: 'manual' },
    { ...UPDATE, id: 'c', action: 'undo', job_id: undefined, undone_batch_id: 'mut_0', summary: 'Put back 1 mod (undo from the command line)' },
    { ...UPDATE, id: 'd', action: 'install' },
  ]);
  assert.deepEqual(list.map(canViewResult), [false, false, false, false]);
});

test('the request is rebuilt from the stored row and result rows come from the stored job', () => {
  const [e] = entries([UPDATE]);
  const req = requestFromHistoryEntry(e!)!;
  assert.equal(req.kind, 'batch');
  assert.deepEqual(req.items.map((i) => i.modId), ['create', 'jei']);
  const rows = resultRows(
    req.kind,
    req.items,
    {
      state: 'done',
      steps: [
        { mod_id: 'create', state: 'done' },
        { mod_id: 'jei', state: 'failed', error: 'Hash did not match.' },
      ],
    },
    'done',
  );
  assert.deepEqual(rows.map((r) => r.outcome), ['updated', 'failed']);
  assert.equal(rows[1]!.why, 'Hash did not match.');
});

test('only a 404 means the result is not kept; other errors say try again', () => {
  assert.deepEqual(reopenFailure(new ApiError(404, '/api/mods/mutate/job/x')), { notKept: true, message: '' });
  const net = reopenFailure(new Error('network down'));
  assert.equal(net.notKept, false);
  assert.equal(net.message, 'Could not load the result, try again.');
  assert.equal(reopenFailure(new ApiError(500, '/api/mods/mutate/job/x')).notKept, false);
});
