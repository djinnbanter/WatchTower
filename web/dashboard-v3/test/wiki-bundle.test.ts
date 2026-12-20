import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { describe, it } from 'node:test';
import { WIKI } from '../src/docs/wiki-content.js';

const REQUIRED = [
  'Home',
  'Issues',
  'Disaster-Recovery',
  'Commands',
  'Join-Clinic',
  'World-Pressure',
  'Accounts-And-Audit-Log',
  'Script-Failed-Silently',
] as const;

function navSlugs(): string[] {
  return WIKI.nav.flatMap((cat) => cat.pages.map((p) => p.slug));
}

describe('wiki bundle (v3 output)', () => {
  it('bakes the required slugs into pages', () => {
    for (const slug of REQUIRED) assert.ok(WIKI.pages[slug], `missing page ${slug}`);
  });

  it('lists Join Clinic, World Pressure, Accounts and Script Failed in the menu', () => {
    const slugs = navSlugs();
    for (const s of ['Join-Clinic', 'World-Pressure', 'Accounts-And-Audit-Log', 'Script-Failed-Silently']) {
      assert.equal(slugs.includes(s), true, s);
    }
  });

  it('every menu entry has a page and a title', () => {
    for (const slug of navSlugs()) {
      assert.ok(WIKI.pages[slug], slug);
      assert.ok(WIKI.pages[slug].title.length > 0, slug);
    }
  });

  it('search over bodies finds 8787', () => {
    assert.equal(Object.values(WIKI.pages).some((p) => p.markdown.includes('8787')), true);
  });

  it('build-wiki --check exits 0 when the bundle matches docs/wiki', () => {
    const script = path.join(process.cwd(), 'scripts', 'build-wiki.mjs');
    const res = spawnSync(process.execPath, [script, '--check'], { encoding: 'utf8' });
    assert.equal(res.status, 0, res.stderr || res.stdout);
  });
});
