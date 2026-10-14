import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { MODS_STRIP, parseModsView } from './mods-view';

describe('parseModsView', () => {
  it('parses known views and aliases', () => {
    assert.equal(parseModsView('tree'), 'mods'); // legacy → Mod Tree page
    assert.equal(parseModsView('overview'), 'mods');
    assert.equal(parseModsView('mod-detail'), 'mods');
    assert.equal(parseModsView('updates-manager'), 'updates');
    assert.equal(parseModsView('nope'), 'mods');
    assert.equal(parseModsView(undefined), 'mods');
  });
});

describe('MODS_STRIP', () => {
  it('orders tabs without Tree (Tree is a sidebar page)', () => {
    assert.deepEqual(
      MODS_STRIP.map((t) => t.id),
      ['mods', 'updates', 'conflicts', 'log-errors', 'changes', 'modrinth', 'forensics'],
    );
  });
});
