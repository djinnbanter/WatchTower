import assert from 'node:assert/strict';
import { test } from 'node:test';
import { WIKI } from '../src/docs/wiki-content.js';
import {
  anchorFromWikiLink,
  categoryChips,
  docsLead,
  filterPages,
  guideCount,
  headingId,
  parseBlocks,
  parseInline,
  resolvePage,
  safeHref,
  slugFromWikiLink,
  type WikiBundle,
} from '../src/pages/docs/wikiView';

const SMALL: WikiBundle = {
  version: 1,
  nav: [
    { id: 'a', label: 'Start here', pages: [{ slug: 'Home', title: 'Home' }, { slug: 'Install', title: 'Installing it' }] },
    { id: 'b', label: 'Fixing', pages: [{ slug: 'Crashes', title: 'Crashes' }] },
  ],
  pages: {
    Crashes: { slug: 'Crashes', title: 'Crashes', markdown: '# Crashes\nA crash report names the mod.' },
    Home: { slug: 'Home', title: 'Home', markdown: '# Home\nWelcome. Port 8787 is the dashboard.' },
    Install: { slug: 'Install', title: 'Installing it', markdown: '# Installing it\nDrop the jar in mods.' },
    Loose: { slug: 'Loose', title: 'Not in the menu', markdown: '# Not in the menu\nOrphan page.' },
  },
};

test('guideCount counts every page and the lead is plain', () => {
  assert.equal(guideCount(SMALL), 4);
  assert.equal(docsLead(4), '4 guides, built into this jar.');
  assert.equal(docsLead(1), '1 guide, built into this jar.');
  assert.equal(docsLead(0), 'No guides are built into this jar.');
});

test('category chips carry counts, All topics first', () => {
  assert.deepEqual(categoryChips(SMALL), [
    { id: 'all', label: 'All topics', count: 4 },
    { id: 'a', label: 'Start here', count: 2 },
    { id: 'b', label: 'Fixing', count: 1 },
  ]);
});

test('filterPages lists menu order first, then pages not in the menu', () => {
  assert.deepEqual(filterPages(SMALL, 'all', '').map((p) => p.slug), ['Home', 'Install', 'Crashes', 'Loose']);
});

test('filterPages narrows by category', () => {
  assert.deepEqual(filterPages(SMALL, 'b', '').map((p) => p.slug), ['Crashes']);
  assert.deepEqual(filterPages(SMALL, 'nope', '').map((p) => p.slug), []);
});

test('search matches title or body, ignores case and outer spaces', () => {
  assert.deepEqual(filterPages(SMALL, 'all', '  INSTALLING ').map((p) => p.slug), ['Install']);
  assert.deepEqual(filterPages(SMALL, 'all', '8787').map((p) => p.slug), ['Home']);
  assert.deepEqual(filterPages(SMALL, 'a', 'crash').map((p) => p.slug), []);
  assert.deepEqual(filterPages(SMALL, 'all', 'zzz').map((p) => p.slug), []);
});

test('resolvePage finds a slug, names a missing one, and falls back to Home', () => {
  const hit = resolvePage(SMALL, 'Crashes');
  assert.equal(hit.kind, 'page');
  assert.equal(hit.kind === 'page' && hit.page.title, 'Crashes');
  assert.deepEqual(resolvePage(SMALL, 'Nope'), { kind: 'missing', slug: 'Nope' });
  assert.equal(resolvePage(SMALL, 'Home').kind, 'page');
  assert.equal(resolvePage(SMALL, '').kind, 'page');
  assert.deepEqual(resolvePage({ version: 1, nav: [], pages: {} }, 'Home'), { kind: 'empty' });
});

test('Home missing falls back to the first page instead of a not found state', () => {
  const noHome: WikiBundle = { ...SMALL, pages: { Crashes: SMALL.pages.Crashes } };
  const got = resolvePage(noHome, 'Home');
  assert.equal(got.kind === 'page' && got.page.slug, 'Crashes');
});

test('wiki link parsing: slug, spaces to dashes, anchor cut off', () => {
  assert.equal(slugFromWikiLink('Join Clinic#Fixes'), 'Join-Clinic');
  assert.equal(slugFromWikiLink('  Issues '), 'Issues');
  assert.equal(anchorFromWikiLink('Join Clinic#Fixes'), 'Fixes');
  assert.equal(anchorFromWikiLink('Issues'), null);
});

test('heading ids are lower case words joined by dashes', () => {
  assert.equal(headingId('Forgot password?'), 'forgot-password');
  assert.equal(headingId('  The database has a problem '), 'the-database-has-a-problem');
});

test('safeHref allows web, mail and in-page links only', () => {
  assert.equal(safeHref('https://modrinth.com/mod/watchtower'), 'https://modrinth.com/mod/watchtower');
  assert.equal(safeHref('#forgot-password'), '#forgot-password');
  assert.equal(safeHref('mailto:a@b.c'), 'mailto:a@b.c');
  assert.equal(safeHref('javascript:alert(1)'), null);
  assert.equal(safeHref('../CHANGELOG.md'), null);
});

test('inline parsing: wiki link, code, bold, italic, external and anchor links', () => {
  const got = parseInline('See [[Join Clinic#Fixes|the clinic]], run `/stop`, **never** *ever* [site](https://x.test) [up](#top)');
  assert.deepEqual(got, [
    { t: 'text', text: 'See ' },
    { t: 'wiki', slug: 'Join-Clinic', anchor: 'Fixes', label: 'the clinic' },
    { t: 'text', text: ', run ' },
    { t: 'code', text: '/stop' },
    { t: 'text', text: ', ' },
    { t: 'strong', text: 'never' },
    { t: 'text', text: ' ' },
    { t: 'em', text: 'ever' },
    { t: 'text', text: ' ' },
    { t: 'link', href: 'https://x.test', label: 'site', external: true },
    { t: 'text', text: ' ' },
    { t: 'link', href: '#top', label: 'up', external: false },
  ]);
});

test('a wiki link without a label shows the page name and a link with a bad href shows its text', () => {
  assert.deepEqual(parseInline('[[Issues]]'), [{ t: 'wiki', slug: 'Issues', anchor: null, label: 'Issues' }]);
  assert.deepEqual(parseInline('[bad](javascript:alert)'), [{ t: 'text', text: 'bad' }]);
});

test('block parsing: heading, paragraph, rule, quote, code, lists, checklist, table', () => {
  const md = [
    '## Forgot password',
    'Line one',
    'line two',
    '',
    '---',
    '> Heads up',
    '```bash',
    'echo hi',
    '```',
    '- a',
    '- b',
    '1. first',
    '2. second',
    '- [x] done',
    '- [ ] todo',
    '| Key | Value |',
    '| --- | --- |',
    '| port | 8787 |',
  ].join('\n');
  const blocks = parseBlocks(md);
  assert.deepEqual(blocks.map((b) => b.t), ['heading', 'para', 'hr', 'quote', 'code', 'ul', 'ol', 'checklist', 'table']);
  const h = blocks[0];
  assert.equal(h.t === 'heading' && h.id, 'forgot-password');
  assert.equal(h.t === 'heading' && h.level, 2);
  const p = blocks[1];
  assert.deepEqual(p.t === 'para' && p.inline, [{ t: 'text', text: 'Line one line two' }]);
  const code = blocks[4];
  assert.equal(code.t === 'code' && code.lang, 'bash');
  assert.equal(code.t === 'code' && code.text, 'echo hi');
  const check = blocks[7];
  assert.deepEqual(check.t === 'checklist' && check.items.map((i) => i.done), [true, false]);
  const table = blocks[8];
  assert.equal(table.t === 'table' && table.head.length, 2);
  assert.equal(table.t === 'table' && table.rows.length, 1);
});

test('a stray line never stalls the parser', () => {
  assert.ok(parseBlocks('|\n|\n\r\n').length >= 0);
});

test('the real bundle parses every page and has no raw markup left in headings', () => {
  const slugs = Object.keys(WIKI.pages);
  assert.ok(slugs.length > 40);
  for (const slug of slugs) {
    const blocks = parseBlocks(WIKI.pages[slug].markdown);
    assert.ok(blocks.length > 0, slug);
    for (const b of blocks) if (b.t === 'heading') assert.ok(b.id.length > 0 || b.inline.length === 0, `${slug} heading id`);
  }
});

test('every wiki link in the bundle points at a page that exists', () => {
  const missing: string[] = [];
  for (const page of Object.values(WIKI.pages)) {
    for (const m of page.markdown.matchAll(/\[\[([^\]|]+)(?:\|[^\]]+)?\]\]/g)) {
      const slug = slugFromWikiLink(m[1]);
      if (!WIKI.pages[slug]) missing.push(`${page.slug} -> ${slug}`);
    }
  }
  assert.deepEqual(missing, []);
});

// Task 5.3: guide links read like names, and the list is grouped by topic.
import { groupGuides } from '../src/pages/docs/wikiView';

test('a wiki link shows the guide title when it is known, else the slug with spaces', () => {
  const titleOf = (slug: string) => WIKI.pages[slug as keyof typeof WIKI.pages]?.title;
  assert.deepEqual(parseInline('[[Quick-Start-Checklist]]', titleOf), [
    { t: 'wiki', slug: 'Quick-Start-Checklist', anchor: null, label: 'Quick Start Checklist' },
  ]);
  assert.equal((parseInline('[[Unknown-Page-Name]]', titleOf)[0] as { label: string }).label, 'Unknown Page Name');
  assert.equal((parseInline('[[Quick-Start-Checklist#Step-1]]', titleOf)[0] as { label: string }).label, 'Quick Start Checklist');
  assert.equal((parseInline('[[Quick-Start-Checklist|the checklist]]', titleOf)[0] as { label: string }).label, 'the checklist');
  const blocks = parseBlocks('See [[Install]] now.', (s) => SMALL.pages[s]?.title);
  assert.deepEqual((blocks[0] as { inline: unknown[] }).inline[1], { t: 'wiki', slug: 'Install', anchor: null, label: 'Installing it' });
});

test('guides are grouped by topic in menu order, search filters inside groups, empty groups hide', () => {
  const all = groupGuides(SMALL, '');
  assert.deepEqual(all.map((g) => [g.label, g.pages.map((p) => p.slug)]), [
    ['Start here', ['Home', 'Install']],
    ['Fixing', ['Crashes']],
    ['More guides', ['Loose']],
  ]);
  const hit = groupGuides(SMALL, 'crash report');
  assert.deepEqual(hit.map((g) => [g.label, g.pages.map((p) => p.slug)]), [['Fixing', ['Crashes']]]);
  assert.deepEqual(groupGuides(SMALL, 'zzzz'), []);
});
