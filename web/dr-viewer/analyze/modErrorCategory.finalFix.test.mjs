// MN1 final fix: loggers that are libraries, spelled with spaces or hyphens, or dotted from the mod id.
import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import { classifyModErrorLine } from './modErrorCategory.js';
import { useNamespaces } from './modResolver.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

before(() => useNamespaces({ 'list.mods.library': ['examplelib'] }));
after(async () => useNamespaces((await loadBuiltinBundle()).lists));

const line = (logger) => `[12:00:01] [Server thread/ERROR] [${logger}/]: boom`;
const mod = (logger, ...ids) => classifyModErrorLine(line(logger), new Set(ids))?.primaryMod ?? null;

test('an installed library logging under its own name gets a row', () => {
  assert.equal(mod('examplelib', 'examplelib', 'examplemod'), 'examplelib');
});

test('display name and hyphen loggers name the underscore id', () => {
  assert.equal(mod('Example Mod', 'example_mod'), 'example_mod');
  assert.equal(mod('example-mod', 'example_mod'), 'example_mod');
});

test('two ids that fold the same name none', () => {
  assert.equal(mod('Example Mod', 'example_mod', 'examplemod'), null);
});

test('a dotted logger whose first segment is the mod id is named', () => {
  assert.equal(mod('examplemod.core.Thing', 'examplemod'), 'examplemod');
});
