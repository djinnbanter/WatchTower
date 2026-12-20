import assert from 'node:assert/strict';
import { test } from 'node:test';
import { shouldOpenSetup } from '../src/pages/setup/setupView';
import { bootDecision, recordNeedsSetup, cleanSetupSearch, isDocsTab, setupReadEnabled } from '../src/auth/setupGate';

const fresh = { saved: false, state: {} } as never;
const done = { saved: true, state: { completed: true, completedAt: 5 } } as never;
const damaged = { saved: true, damaged: true, message: 'The setup file is damaged.', state: {} } as never;
const base = { role: 'owner', reply: undefined, pending: false, failed: false, search: '', latched: false, dismissed: false };

test('owner with no saved record opens the wizard', () => {
  assert.deepEqual(bootDecision({ ...base, reply: fresh }), { screen: 'wizard' });
});

test('owner with a finished record gets the desk', () => {
  assert.deepEqual(bootDecision({ ...base, reply: done }), { screen: 'desk' });
});

test('a damaged record opens the wizard', () => {
  assert.deepEqual(bootDecision({ ...base, reply: damaged }), { screen: 'wizard' });
});

test('a failed read opens the desk', () => {
  assert.deepEqual(bootDecision({ ...base, failed: true }), { screen: 'desk' });
});

test('a pending owner read waits on the boot screen', () => {
  assert.deepEqual(bootDecision({ ...base, pending: true }), { screen: 'wait' });
});

test('admin and viewer never wait and never open', () => {
  for (const role of ['admin', 'viewer', undefined]) {
    assert.deepEqual(bootDecision({ ...base, role, pending: true, reply: fresh, search: '?setup=1' }), { screen: 'desk' });
    assert.equal(setupReadEnabled(role, ''), false);
  }
  assert.equal(setupReadEnabled('owner', ''), true);
});

test('setup=1 opens without waiting for the read', () => {
  assert.deepEqual(bootDecision({ ...base, pending: true, search: '?setup=1' }), { screen: 'wizard' });
  assert.deepEqual(bootDecision({ ...base, reply: done, search: '?tab=wizard' }), { screen: 'wizard' });
});

test('tab=docs never opens setup and never reads the record', () => {
  assert.equal(isDocsTab('?tab=docs&wiki=Home'), true);
  assert.equal(isDocsTab('?tab=overview'), false);
  assert.deepEqual(bootDecision({ ...base, reply: fresh, search: '?tab=docs' }), { screen: 'desk' });
  assert.deepEqual(bootDecision({ ...base, pending: true, search: '?tab=docs&setup=1' }), { screen: 'desk' });
  assert.equal(setupReadEnabled('owner', '?tab=docs'), false);
});

test('a latched wizard stays open when the record now says completed', () => {
  assert.deepEqual(bootDecision({ ...base, reply: done, latched: true }), { screen: 'wizard' });
});

test('after Open the desk the desk stays, even on a stale unfinished record', () => {
  assert.deepEqual(bootDecision({ ...base, reply: fresh, latched: true, dismissed: true }), { screen: 'desk' });
});

test('setup=1 reopens after the desk was dismissed (Run setup again)', () => {
  assert.deepEqual(bootDecision({ ...base, reply: fresh, dismissed: true, search: '?setup=1' }), { screen: 'wizard' });
});

test('cleanSetupSearch drops setup=1 and tab=wizard and keeps the rest', () => {
  assert.equal(cleanSetupSearch('?setup=1'), '');
  assert.equal(cleanSetupSearch('?tab=wizard'), '');
  assert.equal(cleanSetupSearch('?setup=1&tab=settings&panel=about'), '?tab=settings&panel=about');
  assert.equal(cleanSetupSearch('?tab=wizard&x=1'), '?x=1');
  assert.equal(cleanSetupSearch('?tab=issues'), '?tab=issues');
});

test('recordNeedsSetup agrees with shouldOpenSetup for an owner', () => {
  const replies = [undefined, fresh, done, damaged, { saved: true, state: { completed: false } } as never];
  for (const reply of replies) {
    for (const failed of [false, true]) {
      assert.equal(recordNeedsSetup(reply, failed), shouldOpenSetup('owner', reply, failed, { open: false }).open);
    }
  }
});
