import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { normalizeProfile } from './profile';

describe('normalizeProfile', () => {
  it('returns null for empty input', () => {
    assert.equal(normalizeProfile({}), null);
    assert.equal(normalizeProfile(null), null);
  });

  it('reads phase id, label, and seconds', () => {
    const p = normalizeProfile({
      total_sec: 10,
      status: 'ok',
      phases: [{ id: 'mod_init', label: 'Mod init', sec: 4.2 }],
    });
    assert.ok(p);
    assert.equal(p.phases.length, 1);
    assert.equal(p.phases[0].id, 'mod_init');
    assert.equal(p.phases[0].label, 'Mod init');
    assert.equal(p.phases[0].sec, 4.2);
    assert.equal(p.status, 'ok');
  });
});
