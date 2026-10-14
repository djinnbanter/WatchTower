import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  ACT_I_STEPS,
  ACT_II_STEPS,
  actForStep,
  canAdvanceDiscovery,
  discoveryPrevDisabled,
  footerPrimaryLabel,
  nextStep,
  parseOnboardingStepId,
  prevStep,
  showActIISkip,
} from './steps.ts';

describe('onboarding steps', () => {
  it('parses unknown as server', () => {
    assert.equal(parseOnboardingStepId(undefined), 'server');
    assert.equal(parseOnboardingStepId('nope'), 'server');
  });

  it('walks Act I then Act II', () => {
    assert.equal(ACT_I_STEPS.length, 6);
    assert.equal(ACT_II_STEPS.length, 4);
    assert.equal(actForStep('server'), 1);
    assert.equal(actForStep('open'), 2);
    assert.equal(nextStep('totp'), 'map-overview');
    assert.equal(nextStep('open'), null);
    assert.equal(prevStep('server'), null);
    assert.equal(prevStep('map-overview'), 'totp');
  });

  it('only lets discovery advance on success', () => {
    assert.equal(canAdvanceDiscovery('ok', false), true);
    assert.equal(canAdvanceDiscovery('ok', true), false);
    assert.equal(canAdvanceDiscovery('pending', false), false);
    assert.equal(canAdvanceDiscovery('failed', false), false);
    assert.equal(canAdvanceDiscovery('skipped', false), false);
  });

  it('footer and skip rules', () => {
    assert.equal(footerPrimaryLabel('open'), 'Open the desk');
    assert.equal(footerPrimaryLabel('server'), 'Next');
    assert.equal(showActIISkip('map-overview'), true);
    assert.equal(showActIISkip('totp'), false);
    assert.equal(discoveryPrevDisabled(true), true);
  });
});
