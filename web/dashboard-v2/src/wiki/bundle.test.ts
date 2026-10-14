import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { WIKI } from './content.js';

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

describe('wiki bundle', () => {
  it('bakes required sidebar slugs into pages', () => {
    for (const slug of REQUIRED) {
      assert.ok(WIKI.pages[slug], `missing page ${slug}`);
    }
  });

  it('lists Join Clinic, World Pressure, Accounts, Script Failed in NAV', () => {
    const slugs = navSlugs();
    assert.equal(slugs.includes('Join-Clinic'), true);
    assert.equal(slugs.includes('World-Pressure'), true);
    assert.equal(slugs.includes('Accounts-And-Audit-Log'), true);
    assert.equal(slugs.includes('Script-Failed-Silently'), true);
  });

  it('search over bodies finds 8787', () => {
    const hit = Object.values(WIKI.pages).some((p) => p.markdown.includes('8787'));
    assert.equal(hit, true);
  });
});
