import assert from 'node:assert/strict';
import { test } from 'node:test';
import { scrollKey } from '../src/app/pages';

test('filters and search terms do not change the scroll key', () => {
  assert.equal(scrollKey('?tab=mods&view=updates&q=create'), scrollKey('?tab=mods&view=updates&q=rails'));
  assert.equal(scrollKey('?tab=mods&view=updates&mod=create'), scrollKey('?tab=mods&view=updates&mod=quark'));
});

test('a new tab changes the scroll key', () => {
  assert.notEqual(scrollKey('?tab=mods&view=problems'), scrollKey('?tab=mods&view=updates'));
  assert.notEqual(scrollKey('?tab=mods'), scrollKey('?tab=logs'));
});

test('the look-back window is not part of the key', () => {
  assert.equal(scrollKey('?tab=insights&view=load&window=30d'), scrollKey('?tab=insights&view=load&window=7d'));
});

test('docs guides and settings panels have their own keys', () => {
  assert.notEqual(scrollKey('?tab=docs&wiki=Logs'), scrollKey('?tab=docs&wiki=Spark'));
  assert.notEqual(scrollKey('?tab=settings&panel=alerts'), scrollKey('?tab=settings&panel=about'));
});

test('the overview with no query has a stable key', () => {
  assert.equal(scrollKey(''), scrollKey('?'));
});

test('changing a mod page tab is a new page for scroll', () => {
  assert.notEqual(scrollKey('?tab=mods&mod=create&mtab=overview'), scrollKey('?tab=mods&mod=create&mtab=versions'));
});
