import assert from 'node:assert/strict';
import { test } from 'node:test';
import { COLLAPSE_KEY, readCollapsed, toggleCollapsed, writeCollapsed } from '../src/app/railCollapse';

function memory(start: Record<string, string> = {}) {
  const data = { ...start };
  return {
    data,
    getItem: (k: string) => (k in data ? data[k]! : null),
    setItem: (k: string, v: string) => { data[k] = v; },
  };
}

test('the key is the one the plan names', () => {
  assert.equal(COLLAPSE_KEY, 'wt.rail.collapsed');
});

test('readCollapsed is true only for the string 1', () => {
  assert.equal(readCollapsed(memory({ [COLLAPSE_KEY]: '1' })), true);
  assert.equal(readCollapsed(memory({ [COLLAPSE_KEY]: '0' })), false);
  assert.equal(readCollapsed(memory({ [COLLAPSE_KEY]: 'true' })), false);
  assert.equal(readCollapsed(memory({ [COLLAPSE_KEY]: '' })), false);
  assert.equal(readCollapsed(memory()), false);
});

test('readCollapsed survives a storage that throws or is missing', () => {
  const bad = { getItem: () => { throw new Error('blocked'); }, setItem: () => { throw new Error('blocked'); } };
  assert.equal(readCollapsed(bad), false);
  assert.equal(readCollapsed(null), false);
  assert.equal(readCollapsed(undefined), false);
});

test('writeCollapsed stores 1 or 0 and swallows a storage error', () => {
  const s = memory();
  writeCollapsed(s, true);
  assert.equal(s.data[COLLAPSE_KEY], '1');
  writeCollapsed(s, false);
  assert.equal(s.data[COLLAPSE_KEY], '0');
  const bad = { getItem: () => null, setItem: () => { throw new Error('full'); } };
  assert.doesNotThrow(() => writeCollapsed(bad, true));
  assert.doesNotThrow(() => writeCollapsed(null, true));
});

test('toggleCollapsed returns the new value after writing it, and it round trips', () => {
  const s = memory();
  assert.equal(toggleCollapsed(s, false), true);
  assert.equal(readCollapsed(s), true);
  assert.equal(toggleCollapsed(s, true), false);
  assert.equal(readCollapsed(s), false);
});
