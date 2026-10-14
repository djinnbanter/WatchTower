import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { activityHoursForRange, CHANGE_TYPES, parseActivityEvents, parseActivityPayload } from './events';

describe('parseActivityEvents', () => {
  it('returns empty when activity.events is missing', () => {
    assert.deepEqual(parseActivityEvents({}), []);
  });

  it('keeps type, detail, time, player, incident_id', () => {
    const rows = parseActivityEvents({
      activity: {
        events: [
          {
            type: 'lag_incident',
            detail: 'MSPT spike',
            time: '2026-07-30T10:00:00Z',
            player: null,
            incident_id: 'inc1',
          },
        ],
      },
    });
    assert.equal(rows.length, 1);
    assert.equal(rows[0].type, 'lag_incident');
    assert.equal(rows[0].incidentId, 'inc1');
  });

  it('treats jar/config types as changes', () => {
    assert.equal(CHANGE_TYPES.has('mod_jar_added'), true);
    assert.equal(CHANGE_TYPES.has('config_changed'), true);
    assert.equal(CHANGE_TYPES.has('settings_changed'), false);
  });
});

describe('activityHoursForRange', () => {
  it('maps desk ranges', () => {
    assert.equal(activityHoursForRange('24h'), 24);
    assert.equal(activityHoursForRange('7d'), 168);
    assert.equal(activityHoursForRange('all'), 720);
  });
});

describe('parseActivityPayload', () => {
  it('reads top-level events from GET /api/activity', () => {
    const rows = parseActivityPayload({
      events: [{ type: 'command', detail: 'op', time: '2026-07-30T10:00:00Z' }],
      hours: 24,
      count: 1,
    });
    assert.equal(rows.length, 1);
    assert.equal(rows[0].type, 'command');
  });
});
