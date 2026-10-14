import { describe, it } from 'node:test';
import assert from 'node:assert/strict';

describe('isStaticDemo', () => {
  it('is exported and returns boolean', async () => {
    const mod = await import('./runtime.ts');
    assert.equal(typeof mod.isStaticDemo, 'function');
    assert.equal(typeof mod.isStaticDemo(), 'boolean');
  });

  it('exports isFixturePreview that returns boolean', async () => {
    const mod = await import('./runtime.ts');
    assert.equal(typeof mod.isFixturePreview, 'function');
    assert.equal(typeof mod.isFixturePreview(), 'boolean');
  });
});

describe('forcePreviewAuth', () => {
  it('forcePreviewAuth reads auth=1', async () => {
    const mod = await import('./runtime.ts');
    assert.equal(mod.forcePreviewAuth('?auth=1'), true);
    assert.equal(mod.forcePreviewAuth('auth=1'), true);
    assert.equal(mod.forcePreviewAuth('?role=viewer'), false);
    assert.equal(mod.forcePreviewAuth(''), false);
  });
});

describe('forcePreviewBind', () => {
  it('reads bind=1', async () => {
    const mod = await import('./runtime.ts');
    assert.equal(mod.forcePreviewBind('?bind=1'), true);
    assert.equal(mod.forcePreviewBind('bind=1'), true);
    assert.equal(mod.forcePreviewBind('?auth=1'), false);
    assert.equal(mod.forcePreviewBind(''), false);
  });
});
