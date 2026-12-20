import assert from 'node:assert/strict';
import { test } from 'node:test';
import { detailTabs, modTabFromSearch, modTabHref } from '../src/pages/mods/detailView';

const counts = { versions: 3, dependencies: 19, configs: 3 };

test('detailTabs lists the five tabs in order', () => {
  assert.deepEqual(
    detailTabs(counts).map((t) => t.id),
    ['overview', 'changelog', 'versions', 'dependencies', 'configs'],
  );
});

test('detailTabs puts counts in the labels', () => {
  const labels = detailTabs(counts).map((t) => t.label);
  assert.ok(labels.includes('Versions 3'));
  assert.ok(labels.includes('Dependencies 19'));
  assert.ok(labels.includes('Configs 3'));
  assert.ok(labels.includes('Overview'));
});

test('a zero count leaves the bare label', () => {
  const labels = detailTabs({ versions: 0, dependencies: 0, configs: 0 }).map((t) => t.label);
  assert.ok(labels.includes('Versions'));
  assert.ok(labels.includes('Configs'));
});

test('modTabFromSearch reads mtab, defaults to overview, ignores unknown values', () => {
  assert.equal(modTabFromSearch('?tab=mods&mod=create&mtab=versions'), 'versions');
  assert.equal(modTabFromSearch('?tab=mods&mod=create'), 'overview');
  assert.equal(modTabFromSearch('?tab=mods&mod=create&mtab=nope'), 'overview');
});

test('the old description tab falls back to overview', () => {
  assert.equal(modTabFromSearch('?tab=mods&mod=create&mtab=description'), 'overview');
});

test('modTabHref keeps the other params and drops mtab for overview', () => {
  assert.equal(modTabHref('?tab=mods&mod=create', 'changelog'), '?tab=mods&mod=create&mtab=changelog');
  assert.equal(modTabHref('?tab=mods&mod=create&mtab=changelog', 'overview'), '?tab=mods&mod=create');
  assert.equal(modTabHref('?tab=mods&mod=create&mtab=changelog&panel=config/x.toml', 'versions'), '?tab=mods&mod=create&mtab=versions');
});
