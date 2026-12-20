import { test, beforeEach, after } from 'node:test';
import assert from 'node:assert/strict';
import { resolveFrame, resolveFrameDetail, resolveLoggerFrame, resolveWord, useNamespaces } from './modResolver.js';
import { isFramework, useFramePrefixes } from './framePackages.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

const set = (...ids) => new Set(ids);

function useSample() {
  useNamespaces({
    'list.frames.namespaces': ['examplevendor examplemod otherexample'],
    'list.mods.library': ['examplelib'],
  });
}

beforeEach(useSample);
after(async () => {
  const b = await loadBuiltinBundle();
  useNamespaces(b.lists);
});

test('segment equals installed id names it', () => {
  assert.equal(resolveFrame('com.examplemod.block.Tile', set('examplemod')), 'examplemod');
});

test('io.github.author.mod at segment three', () => {
  assert.equal(resolveFrame('io.github.someauthor.examplemod.X', set('examplemod')), 'examplemod');
});

test('namespace hint maps to the one installed target', () => {
  assert.equal(resolveFrame('dev.examplevendor.core.X', set('examplemod')), 'examplemod');
});

test('namespace hint with two installed targets names none', () => {
  assert.equal(resolveFrame('dev.examplevendor.core.X', set('examplemod', 'otherexample')), null);
});

test('hint target not installed is dropped', () => {
  assert.equal(resolveFrame('dev.examplevendor.core.X', set('unrelated')), null);
});

test('two installed ids in one package name none', () => {
  assert.equal(resolveFrame('com.examplemod.compat.otherexample.X', set('examplemod', 'otherexample')), null);
});

test('library-only match names none', () => {
  assert.equal(resolveFrame('com.examplelib.X', set('examplelib')), null);
});

test('empty installed set names none', () => {
  assert.equal(resolveFrame('com.examplemod.X', set()), null);
});

test('direct segment beats hint targets', () => {
  assert.equal(resolveFrame('net.examplevendor.mods.examplemod.X', set('examplemod', 'otherexample')), 'examplemod');
});

test('installed ids match case-insensitively and the caller set is not changed', () => {
  const ids = set('ExampleMod');
  assert.equal(resolveFrame('com.examplemod.X', ids), 'examplemod');
  assert.equal(resolveWord('examplemod', ids), 'examplemod');
  assert.deepEqual([...ids], ['ExampleMod']);
});

test('class name is never a candidate without parens', () => {
  assert.equal(resolveFrame('com.other.examplemod', set('examplemod')), null);
  assert.equal(resolveFrame('com.examplemod.Thing', set('examplemod')), 'examplemod');
});

test('at prefix is stripped', () => {
  assert.equal(resolveFrame('\tat com.examplemod.Tick.run(Tick.java:5)', set('examplemod')), 'examplemod');
  assert.equal(resolveFrame('\tat examplemod.core.X.run(X.java:5)', set('examplemod')), null);
});

test('libraryDirectMatchBlocksHints', () => {
  useNamespaces({ 'list.frames.namespaces': ['examplevendor examplemod'], 'list.mods.library': ['examplelib'] });
  assert.equal(resolveFrame('dev.examplevendor.examplelib.X', set('examplelib', 'examplemod')), null);
});

test('segment zero is never a candidate', () => {
  assert.equal(resolveFrame('examplemod.core.X', set('examplemod')), null);
});

test('method part and inner class are dropped', () => {
  assert.equal(resolveFrame('com.examplemod.block.Tile$Inner.tick(Tile.java:12)', set('examplemod')), 'examplemod');
});

test('resolveWord installed id returns itself', () => {
  assert.equal(resolveWord('examplemod', set('examplemod')), 'examplemod');
});

test('resolveWord namespace returns mapping', () => {
  assert.equal(resolveWord('examplevendor', set('examplemod')), 'examplemod');
});

test('resolveWord unknown is null', () => {
  assert.equal(resolveWord('github', set('examplemod')), null);
});

test('built-in list loads and names sodium', async () => {
  const b = await loadBuiltinBundle();
  const items = b.lists['list.frames.namespaces'];
  assert.ok(Array.isArray(items) && items.length > 0);
  useNamespaces(b.lists);
  assert.equal(resolveFrame('net.caffeinemc.mods.sodium.client.X', set('sodium')), 'sodium');
});

test('a bad item is skipped', () => {
  useNamespaces({ 'list.frames.namespaces': ['Bad Item', 'onlyone', 'goodvendor goodmod'], 'list.mods.library': ['examplelib'] });
  assert.equal(resolveFrame('dev.goodvendor.core.X', set('goodmod')), 'goodmod');
  assert.equal(resolveFrame('com.examplelib.X', set('examplelib')), null);
});

test('installed may be an array', () => {
  assert.equal(resolveFrame('com.examplemod.X', ['examplemod']), 'examplemod');
  assert.equal(resolveWord('examplemod', ['examplemod']), 'examplemod');
});

test('a bundle with no namespace list clears the old hints', () => {
  useNamespaces({ 'list.frames.namespaces': ['examplevendor examplemod'] });
  assert.equal(resolveFrame('dev.examplevendor.core.X', new Set(['examplemod'])), 'examplemod');
  useNamespaces({});
  assert.equal(resolveFrame('dev.examplevendor.core.X', new Set(['examplemod'])), null);
});

test('a bundle with no library list clears the old library', () => {
  useNamespaces({ 'list.mods.library': ['examplelib'] });
  assert.equal(resolveFrame('com.examplelib.X', set('examplelib')), null);
  useNamespaces({});
  assert.equal(resolveFrame('com.examplelib.X', set('examplelib')), 'examplelib');
});

test('framework list comes from the bundle', () => {
  assert.equal(isFramework('com.examplelib.X'), false);
  useFramePrefixes({ 'list.frames.framework_prefixes': ['com.examplelib.'] });
  try {
    assert.equal(isFramework('com.examplelib.X'), true);
  } finally {
    useFramePrefixes(null);
  }
});

const withStops = () => useNamespaces({ 'list.frames.namespace_stops': ['compat'], 'list.mods.library': [] });

test('segmentAfterCompatIsNeverACandidate', () => {
  withStops();
  assert.equal(resolveFrame('com.othermod.compat.examplemod.X', set('examplemod')), null);
});

test('segmentBeforeCompatStillCounts', () => {
  withStops();
  assert.equal(resolveFrame('com.examplemod.compat.othermod.X', set('examplemod', 'othermod')), 'examplemod');
});

test('detailSaysAmbiguousForTwoDirectMatches', () => {
  useNamespaces({ 'list.mods.library': [] });
  const d = resolveFrameDetail('com.examplemod.block.otherexample.X', set('examplemod', 'otherexample'));
  assert.deepEqual(d, { id: null, ambiguous: true });
});

test('detailSaysNotAmbiguousForNoMatch', () => {
  useNamespaces({ 'list.mods.library': [] });
  assert.deepEqual(resolveFrameDetail('com.nothing.here.X', set('examplemod')), { id: null, ambiguous: false });
});

// Final fix I1: a logger word that is an installed library names that library; frames still do not.
test('resolveWordInstalledLibraryNamesIt', () => {
  assert.equal(resolveWord('examplelib', set('examplelib', 'examplemod')), 'examplelib');
  assert.equal(resolveFrame('com.examplelib.X', set('examplelib')), null);
});

// Final fix I2: spaces and hyphens fold to _, then one separator-free match.
test('resolveWordFoldsSpacesAndHyphens', () => {
  assert.equal(resolveWord('Example Mod', set('example_mod')), 'example_mod');
  assert.equal(resolveWord('example-mod', set('example_mod')), 'example_mod');
  assert.equal(resolveWord('examplemod', set('example_mod')), 'example_mod');
  assert.equal(resolveWord('example_mod', set('examplemod')), 'examplemod');
});

test('resolveWordTwoIdsThatFoldTheSameNameNone', () => {
  assert.equal(resolveWord('Example Mod', set('example_mod', 'examplemod')), null);
  assert.equal(resolveWord('examplemod', set('example_mod', 'examplemod')), 'examplemod');
});

// Final fix M2
test('loggerSegmentZeroNamesAnInstalledMod', () => {
  assert.equal(resolveLoggerFrame('examplemod.core.Thing', set('examplemod')), 'examplemod');
  assert.equal(resolveLoggerFrame('examplelib.core.Thing', set('examplelib')), null);
  assert.equal(resolveLoggerFrame('com.examplemod.Thing', set('examplemod')), 'examplemod');
  assert.equal(resolveLoggerFrame('examplemod.compat.otherexample.Thing', set('examplemod', 'otherexample')), 'otherexample');
});

test('a library in list.mods.server_library still loses blame, as one in list.mods.library does', () => {
  useNamespaces({ 'list.mods.library': [], 'list.mods.server_library': ['examplelib'] });
  assert.equal(resolveFrame('com.examplelib.X', set('examplelib')), null);
  useNamespaces({ 'list.mods.library': [] });
  assert.equal(resolveFrame('com.examplelib.X', set('examplelib')), 'examplelib');
});
