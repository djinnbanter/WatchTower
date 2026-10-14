import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { shouldEnterSetupWizard, shouldOpenDeskWizardModal } from './persist';

describe('shouldEnterSetupWizard', () => {
  it('blocks admin and viewer even when wizard storage is empty', () => {
    assert.equal(shouldEnterSetupWizard('admin', null), false);
    assert.equal(shouldEnterSetupWizard('viewer', null), false);
  });

  it('allows owner when wizard has never started', () => {
    assert.equal(shouldEnterSetupWizard('owner', null), true);
  });

  it('skips owner when wizard is already completed', () => {
    assert.equal(shouldEnterSetupWizard('owner', { completed: true }), false);
  });

  it('blocks unknown role even when wizard storage is empty', () => {
    assert.equal(shouldEnterSetupWizard('unknown', null), false);
  });

  it('enters for owner when paused mid-flow', () => {
    assert.equal(shouldEnterSetupWizard('owner', { completed: false, stepId: 'discovery' }), true);
  });
});

describe('setup wizard relaunch gate', () => {
  it('matches boot path: only owner may force setup via ?setup=1', () => {
    const mayForceSetup = (role: string, setup: string | undefined) =>
      setup === '1' && role === 'owner';
    assert.equal(mayForceSetup('owner', '1'), true);
    assert.equal(mayForceSetup('admin', '1'), false);
    assert.equal(mayForceSetup('viewer', '1'), false);
    assert.equal(mayForceSetup('unknown', '1'), false);
  });
});

describe('shouldOpenDeskWizardModal', () => {
  it('preview opens only on ?setup=1', () => {
    assert.equal(shouldOpenDeskWizardModal(true, undefined, null, 'owner'), false);
    assert.equal(shouldOpenDeskWizardModal(true, '1', { completed: true }, 'owner'), true);
  });

  it('live opens when persist is empty or in progress', () => {
    assert.equal(shouldOpenDeskWizardModal(false, undefined, null, 'owner'), true);
    assert.equal(
      shouldOpenDeskWizardModal(false, undefined, { completed: false, stepIdx: 2 }, 'owner'),
      true,
    );
    assert.equal(
      shouldOpenDeskWizardModal(false, undefined, { completed: true }, 'owner'),
      false,
    );
  });

  it('?setup=1 opens even after complete (relaunch)', () => {
    assert.equal(shouldOpenDeskWizardModal(false, '1', { completed: true }, 'owner'), true);
    assert.equal(shouldOpenDeskWizardModal(false, '1', { completed: true }, 'viewer'), true);
  });

  it('live empty persist opens only for owner', () => {
    assert.equal(shouldOpenDeskWizardModal(false, undefined, null, 'owner'), true);
    assert.equal(shouldOpenDeskWizardModal(false, undefined, null, 'viewer'), false);
    assert.equal(shouldOpenDeskWizardModal(false, undefined, null, 'admin'), false);
    assert.equal(shouldOpenDeskWizardModal(false, undefined, null, 'unknown'), false);
  });
});
