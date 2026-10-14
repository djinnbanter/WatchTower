import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { pickPrimaryCategory, categoryDisplayName } from './categories.ts';

describe('pack-tree categories', () => {
  it('pickPrimaryCategory prefers technology over utility', () => {
    assert.equal(pickPrimaryCategory(['utility', 'technology']), 'technology');
  });

  it('pickPrimaryCategory returns null for empty or unknown-only', () => {
    assert.equal(pickPrimaryCategory([]), null);
    assert.equal(pickPrimaryCategory(['not-a-real-tag']), null);
  });

  it('categoryDisplayName title-cases known ids', () => {
    assert.equal(categoryDisplayName('game-mechanics'), 'Game mechanics');
  });
});
