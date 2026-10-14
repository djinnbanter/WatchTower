import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { parseUpdateCheck, updateCheckSentence } from './update-check';

describe('parseUpdateCheck', () => {
  it('reads a newer build', () => {
    const v = parseUpdateCheck({
      enabled: true,
      current: '1.2.0-beta.1',
      update_available: true,
      latest_version: '1.2.1',
      modrinth_url: 'https://modrinth.com/mod/watchtower',
    });
    assert.equal(v.enabled, true);
    assert.equal(v.available, true);
    assert.equal(v.current, '1.2.0-beta.1');
    assert.equal(v.latest, '1.2.1');
    assert.equal(v.modrinthUrl, 'https://modrinth.com/mod/watchtower');
    assert.equal(v.error, null);
  });

  it('prefers current then current_version', () => {
    const v = parseUpdateCheck({ enabled: true, current_version: '1.0.0', update_available: false });
    assert.equal(v.current, '1.0.0');
  });

  it('reads enabled false', () => {
    const v = parseUpdateCheck({ enabled: false, current: '1.2.0-beta.1' });
    assert.equal(v.enabled, false);
    assert.equal(v.available, false);
  });

  it('reads error', () => {
    const v = parseUpdateCheck({ enabled: true, current: '1.2.0-beta.1', error: 'check_failed' });
    assert.equal(v.error, 'check_failed');
  });
});

describe('updateCheckSentence', () => {
  it('covers off / newer / same / error', () => {
    assert.equal(
      updateCheckSentence({ enabled: false, current: '1.0', latest: null, available: false, error: null, modrinthUrl: null }),
      'Update check is off in Settings.',
    );
    assert.match(
      updateCheckSentence({
        enabled: true,
        current: '1.0',
        latest: '1.1',
        available: true,
        error: null,
        modrinthUrl: 'https://modrinth.com/mod/watchtower',
      }),
      /newer build is on Modrinth/,
    );
    assert.match(
      updateCheckSentence({
        enabled: true,
        current: '1.2.0-beta.1',
        latest: '1.2.0-beta.1',
        available: false,
        error: null,
        modrinthUrl: null,
      }),
      /matches the latest check/,
    );
    assert.match(
      updateCheckSentence({
        enabled: true,
        current: '1.0',
        latest: null,
        available: false,
        error: 'no_release',
        modrinthUrl: null,
      }),
      /Could not reach GitHub\/Modrinth/,
    );
  });
});
