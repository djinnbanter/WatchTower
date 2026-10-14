import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { markTransitiveShortcuts } from './prune.ts';

describe('pack-tree prune', () => {
  it('marks steam_rails → fabric-api as transitive when path goes through create', () => {
    const edges = [
      { from: 'steam_rails', to: 'create', mandatory: true },
      { from: 'steam_rails', to: 'fabric-api', mandatory: true },
      { from: 'create', to: 'fabric-api', mandatory: true },
    ];
    const marked = markTransitiveShortcuts(
      edges,
      new Set(['steam_rails', 'create', 'fabric-api']),
    );
    const shortcut = marked.find((e) => e.from === 'steam_rails' && e.to === 'fabric-api');
    const direct = marked.find((e) => e.from === 'steam_rails' && e.to === 'create');
    assert.ok(shortcut?.transitiveShortcut);
    assert.equal(direct?.transitiveShortcut, false);
  });
});
