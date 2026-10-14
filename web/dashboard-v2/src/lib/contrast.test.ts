import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { contrastRatio } from './contrast';

/** Pairs must match src/styles.css after any token bump in this task. */
const DARK_BG = '#141416';
const LIGHT_BG = '#f4f4f5';

describe('theme tones vs background', () => {
  it('dark ok/warn/danger vs bg0 are at least 4.5', () => {
    assert.ok(contrastRatio('#34d399', DARK_BG) >= 4.5);
    assert.ok(contrastRatio('#f97316', DARK_BG) >= 4.5);
    assert.ok(contrastRatio('#f53030', DARK_BG) >= 4.5);
  });

  it('light ok/warn/danger vs bg0 are at least 4.5', () => {
    assert.ok(contrastRatio('#15803d', LIGHT_BG) >= 4.5);
    assert.ok(contrastRatio('#c2410c', LIGHT_BG) >= 4.5);
    assert.ok(contrastRatio('#c41e1e', LIGHT_BG) >= 4.5);
  });
});
