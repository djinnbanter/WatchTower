import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import type { ResolvedRole } from './permissions';
import {
  canManageAccounts,
  canMutateMods,
  canWrite,
  roleFromSession,
  roleLabel,
  usernameFromSession,
} from './permissions';

const CASES: Array<[unknown, ResolvedRole]> = [
  [{ role: 'owner' }, 'owner'],
  [{ role: 'admin' }, 'admin'],
  [{ role: 'viewer' }, 'viewer'],
  [{ role: 'VIEWER' }, 'viewer'],
  [{ role: 'superuser' }, 'unknown'],
  [{ role: '' }, 'unknown'],
  [{}, 'unknown'],
  [null, 'unknown'],
  [undefined, 'unknown'],
];

describe('roleFromSession', () => {
  for (const [input, expected] of CASES) {
    it(`${JSON.stringify(input)} → ${expected}`, () => {
      assert.equal(
        roleFromSession(input as Record<string, unknown> | null | undefined),
        expected,
      );
    });
  }

  it('keeps fixture preview usable as owner', () => {
    assert.equal(roleFromSession({ preview: true, role: 'owner' }), 'owner');
  });
});

describe('capabilities', () => {
  it('lets owner and admin write', () => {
    assert.equal(canWrite('owner'), true);
    assert.equal(canWrite('admin'), true);
    assert.equal(canWrite('viewer'), false);
  });

  it('limits account management to owner', () => {
    assert.equal(canManageAccounts('owner'), true);
    assert.equal(canManageAccounts('admin'), false);
    assert.equal(canManageAccounts('viewer'), false);
  });
});

describe('roleLabel', () => {
  it('maps roles to display labels', () => {
    assert.equal(roleLabel('owner'), 'Owner');
    assert.equal(roleLabel('admin'), 'Admin');
    assert.equal(roleLabel('viewer'), 'Viewer');
  });
});

describe('usernameFromSession', () => {
  it('reads a trimmed username or falls back', () => {
    assert.equal(usernameFromSession({ username: 'ella' }), 'ella');
    assert.equal(usernameFromSession({ username: '  ella  ' }), 'ella');
    assert.equal(usernameFromSession({}), 'Signed in');
    assert.equal(usernameFromSession({ username: '   ' }), 'Signed in');
    assert.equal(usernameFromSession(null), 'Signed in');
  });
});
