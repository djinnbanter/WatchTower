import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, it } from 'node:test';

const srcRoot = join(dirname(fileURLToPath(import.meta.url)), '..');

function walk(dir: string, acc: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, acc);
    else acc.push(p);
  }
  return acc;
}

describe('one tree', () => {
  it('features/register.ts is gone', () => {
    assert.equal(existsSync(join(srcRoot, 'features', 'register.ts')), false);
  });

  it('app/registry.ts is gone', () => {
    assert.equal(existsSync(join(srcRoot, 'app', 'registry.ts')), false);
  });

  it('src/state/session.ts is gone', () => {
    assert.equal(existsSync(join(srcRoot, 'state', 'session.ts')), false);
  });

  it('no features/**/view.tsx remains', () => {
    const features = join(srcRoot, 'features');
    const views = walk(features).filter((p) => p.replace(/\\/g, '/').endsWith('/view.tsx'));
    assert.deepEqual(views.map((p) => relative(srcRoot, p).replace(/\\/g, '/')), []);
  });

  it('unused spark tabs and support bundle builder are gone', () => {
    assert.equal(existsSync(join(srcRoot, 'features', 'spark', 'tabs.tsx')), false);
    assert.equal(
      existsSync(join(srcRoot, 'features', 'support', 'bundle-builder-modal.tsx')),
      false,
    );
  });

  it('fixtures.ts has no export const and no OVERVIEW', () => {
    const text = readFileSync(join(srcRoot, 'fixtures.ts'), 'utf8');
    assert.doesNotMatch(text, /export const/);
    assert.doesNotMatch(text, /\bOVERVIEW\b/);
  });
});
