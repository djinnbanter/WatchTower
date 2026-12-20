import assert from 'node:assert/strict';
import { test } from 'node:test';
import { dismissRecord, setupReminder } from '../src/pages/overview/setupReminder';

const owner = { role: 'owner', totp_enabled: false } as never;
const rec = (o: object) => ({ completed: true, completedAt: 99, ...o });
const off = { backup_tracking_enabled: false } as never;

test('nothing deferred shows nothing', () => {
  assert.deepEqual(setupReminder(rec({}), off, owner), { show: false, items: [] });
});

test('backups deferred and still off names backups', () => {
  const r = setupReminder(rec({ backupsDeferred: true }), off, owner);
  assert.equal(r.show, true);
  assert.equal(r.items.length, 1);
  assert.match(r.items[0]!.href, /tab=backups/);
});

test('backups deferred but since turned on shows nothing', () => {
  assert.equal(setupReminder(rec({ backupsDeferred: true }), { backup_tracking_enabled: true } as never, owner).show, false);
});

test('two-step deferred and still off names two-step', () => {
  const r = setupReminder(rec({ totpDeferred: true }), off, owner);
  assert.equal(r.items.length, 1);
  assert.match(r.items[0]!.href, /tab=settings&panel=security/);
});

test('two-step deferred but now on shows nothing', () => {
  assert.equal(setupReminder(rec({ totpDeferred: true }), off, { role: 'owner', totp_enabled: true } as never).show, false);
});

test('both deferred lists both', () => {
  const r = setupReminder(rec({ backupsDeferred: true, totpDeferred: true }), off, owner);
  assert.equal(r.items.length, 2);
});

test('dismissed hides it', () => {
  assert.equal(setupReminder(rec({ backupsDeferred: true, reminderDismissed: true }), off, owner).show, false);
});

test('non-owner never sees it', () => {
  for (const role of ['admin', 'viewer']) {
    assert.equal(setupReminder(rec({ backupsDeferred: true }), off, { role, totp_enabled: false } as never).show, false);
  }
});

test('no record or settings yet shows nothing', () => {
  assert.equal(setupReminder(undefined, off, owner).show, false);
  assert.equal(setupReminder(rec({ backupsDeferred: true }), undefined, owner).show, false);
});

test('dismissRecord keeps completedAt and other keys', () => {
  const out = dismissRecord({ saved: true, state: rec({ backupsDeferred: true, stepId: 'review', extra: 1 }) })!;
  assert.equal(out.reminderDismissed, true);
  assert.equal(out.completedAt, 99);
  assert.equal(out.completed, true);
  assert.equal(out.backupsDeferred, true);
  assert.equal(out.extra, 1);
});

test('dismissRecord writes nothing for a damaged, unsaved or missing record', () => {
  assert.equal(dismissRecord(undefined), null);
  assert.equal(dismissRecord({ saved: false, state: {} }), null);
  assert.equal(dismissRecord({ saved: true, damaged: true, state: {} }), null);
  assert.equal(dismissRecord({ saved: true, state: null }), null);
  assert.equal(dismissRecord({ saved: true, state: [] }), null);
});
