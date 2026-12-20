import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildFacts } from './drFactsBuilder.js';

// LL4 #2/#3 through the real entry point: a crash whose suspect mod has only the quiet access transformer row
// gets no fix row and no link to it.
test('a crash suspect with only the quiet access transformer row gets no mod_fix and no link', () => {
  const staging = {
    meta: {},
    minecraft: {
      log_had_activity_in_window: true,
      new_crash_reports: [
        { id: 'crash-1', time: '2026-11-30T10:00:00Z', suspect_mod_id: 'pride', exception: 'java.lang.NullPointerException', stack_frames: ['pride.Thing.load'] },
      ],
    },
    optional: {
      mod_log_errors: [
        { mod_id: 'pride', total: 1, by_category: { mod_version_mismatch: 1 } },
      ],
    },
  };
  const facts = buildFacts(staging, { decide: (c) => ({ classification: { category: 'mod', suspect_mod_id: c.suspect_mod_id } }), text: {} });
  assert.ok(facts, 'buildFacts returned facts');
  const rec = staging.optional.mod_recommendations.find((r) => r.mod_id === 'pride');
  assert.ok(rec, 'the quiet row exists');
  assert.equal(rec.action, undefined, 'the quiet row has no action');
  const row = staging.optional.crash_summaries[0];
  assert.equal(row.suspect_mod_id, 'pride');
  assert.equal('mod_fix' in row, false, JSON.stringify(row));
  assert.equal('linked_mod_id' in row, false, JSON.stringify(row));
});
