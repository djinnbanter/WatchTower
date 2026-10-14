import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { showLibraryBadges, tileLabel, zoomTier } from './zoom-tier.ts';

describe('zoom tiers', () => {
  it('splits zoom into far / middle / near', () => {
    assert.equal(zoomTier(0.2), 'far');
    assert.equal(zoomTier(0.45), 'middle');
    assert.equal(zoomTier(0.99), 'middle');
    assert.equal(zoomTier(1), 'near');
  });

  it('hides plain labels when far, shortens them in the middle', () => {
    assert.equal(tileLabel('Create: Dragons Plus', 'far', false), null);
    assert.equal(tileLabel('Create: Dragons Plus', 'far', true), 'Create: Drago…');
    assert.equal(tileLabel('Create: Dragons Plus', 'middle', false), 'Create: Dr…');
    assert.equal(tileLabel('Create', 'middle', false), 'Create');
    assert.equal(tileLabel('Create: Dragons Plus', 'near', false), 'Create: Drago…');
  });

  it('shows library badges only up close', () => {
    assert.equal(showLibraryBadges('near'), true);
    assert.equal(showLibraryBadges('middle'), false);
  });
});
