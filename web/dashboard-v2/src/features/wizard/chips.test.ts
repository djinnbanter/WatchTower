import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { parseDismissedChips, visibleOnboardingChips } from './chips.ts';

describe('visibleOnboardingChips', () => {
  it('shows nothing for invited roles', () => {
    assert.deepEqual(
      visibleOnboardingChips({
        role: 'admin',
        backupsDeferred: true,
        totpDeferred: true,
        totpEnabled: false,
        backupsConfigured: false,
        dismissed: [],
      }),
      [],
    );
  });

  it('hides backups chip when not deferred; hides totp when enrolled', () => {
    assert.deepEqual(
      visibleOnboardingChips({
        role: 'owner',
        backupsDeferred: false,
        totpDeferred: true,
        totpEnabled: true,
        backupsConfigured: false,
        dismissed: [],
      }),
      [],
    );
    assert.deepEqual(
      visibleOnboardingChips({
        role: 'owner',
        backupsDeferred: true,
        totpDeferred: true,
        totpEnabled: false,
        backupsConfigured: false,
        dismissed: ['backups'],
      }),
      ['totp'],
    );
  });

  it('parses dismissed ids', () => {
    assert.deepEqual(parseDismissedChips(['backups', 'nope']), ['backups']);
  });
});
