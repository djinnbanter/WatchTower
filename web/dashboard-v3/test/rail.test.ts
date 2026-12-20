import assert from 'node:assert/strict';
import { test } from 'node:test';
import { PAGES, isPlaceholder, pageForLocation } from '../src/app/pages';
import { issuesBadge, railItems } from '../src/app/railItems';
import { formatLastCheck, formatUptime } from '../src/app/topStatus';

test('railItems groups come in the order Watch, Fix, Server, Help', () => {
  assert.deepEqual(railItems(PAGES, {}).map((g) => g.group), ['Watch', 'Fix', 'Server', 'Help']);
});

test('railItems keeps a positive badge and drops 0 and missing ones', () => {
  const groups = railItems(PAGES, { issues: 3, crashes: 0 });
  const all = groups.flatMap((g) => g.items);
  assert.equal(all.find((i) => i.id === 'issues')?.badge, 3);
  assert.equal(all.find((i) => i.id === 'crashes')?.badge, undefined);
  assert.equal('badge' in all.find((i) => i.id === 'crashes')!, false);
  assert.equal('badge' in all.find((i) => i.id === 'logs')!, false);
});

test('railItems carries label and href from the page list', () => {
  const overview = railItems(PAGES, {})[0].items[0];
  assert.deepEqual({ id: overview.id, label: overview.label, href: overview.href }, { id: 'overview', label: 'Overview', href: '/' });
});

test('formatLastCheck gives local HH:MM and nothing for bad input', () => {
  const iso = '2026-10-31T21:46:00Z';
  const d = new Date(iso);
  const want = `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
  assert.equal(formatLastCheck(iso), want);
  assert.equal(formatLastCheck(undefined), undefined);
  assert.equal(formatLastCheck('nope'), undefined);
});

test('formatUptime renders hours and minutes', () => {
  assert.equal(formatUptime(136740), '37h 59m');
  assert.equal(formatUptime(59), '0h 0m');
  assert.equal(formatUptime(undefined), undefined);
});

test('the footer links are not rail rows: Support and Footer pages never appear in a group', () => {
  const ids = railItems(PAGES, {}).flatMap((g) => g.items.map((i) => i.id));
  assert.equal(ids.includes('support'), false);
  assert.deepEqual(railItems(PAGES, {}).map((g) => g.group), ['Watch', 'Fix', 'Server', 'Help']);
});

// ---- F1-7: glyphs, spacing, collapse, no amber bar ----
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { PAGE_GLYPHS } from '../src/app/icons';

const shellCss = readFileSync(join(process.cwd(), 'src/styles/shell.css'), 'utf8');
const pageCss = readFileSync(join(process.cwd(), 'src/styles/page.css'), 'utf8');

function rule(css: string, selector: string): string {
  const esc = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const m = new RegExp(`(?:^|\\n)${esc}\\s*\\{([^}]*)\\}`).exec(css);
  assert.ok(m, `rule ${selector} exists`);
  return m![1]!;
}

const BOARD_GLYPHS: Record<string, string> = {
  overview: 'M3 3h6v6H3z M11 3h6v6h-6z M3 11h6v6H3z M11 11h6v6h-6z',
  live: 'M2 10h4l2-5 4 10 2-5h4',
  insights: 'M2 17h16 M5 14V9 M10 14V4 M15 14V7',
  spark: 'M11.5 2L4.5 11h5l-1 7 7-9h-5z',
  players: 'M10 3a3.5 3.5 0 1 1 0 7a3.5 3.5 0 1 1 0-7z M3 18c0-4 3-6 7-6s7 2 7 6',
  issues: 'M10 3l8 14H2z M10 8v4 M10 14.5v0.5',
  crashes: 'M3 3h14v14H3z M7 7l6 6 M13 7l-6 6',
  logs: 'M3 4h14 M3 8h14 M3 12h10 M3 16h7',
  activity: 'M10 2.5a7.5 7.5 0 1 1 0 15a7.5 7.5 0 1 1 0-15z M10 6v4.5l3 2',
  mods: 'M10 2l8 4-8 4-8-4z M2 10l8 4 8-4 M2 14l8 4 8-4',
  backups: 'M2 4h16v4H2z M3 8v9h14V8 M8 11h4',
  sources: 'M10 11v7 M7 7.5a4 4 0 0 1 6 0 M4.5 5a7.5 7.5 0 0 1 11 0 M10 9.2a1 1 0 1 1 0 2a1 1 0 1 1 0-2z',
  settings: 'M3 5h14 M3 10h14 M3 15h14 M7 3v4 M13 8v4 M9 13v4',
  support: 'M3 6l7-3 7 3v8l-7 3-7-3z M3 6l7 3 7-3 M10 9v8',
  docs: 'M10 2.5a7.5 7.5 0 1 1 0 15a7.5 7.5 0 1 1 0-15z M7.8 7.6a2.3 2.3 0 1 1 3.2 2.1c-.7.3-1 .8-1 1.5v.6 M10 14.2v.4',
};

test('PAGE_GLYPHS has plain path data for every page', () => {
  for (const p of PAGES) {
    const d = PAGE_GLYPHS[p.id];
    assert.ok(d, `glyph for ${p.id}`);
    assert.match(d.replace(/ /g, ''), /^[MmLlHhVvAaZzCcSsQqTt0-9.,\-]+$/);
  }
});

test('the fifteen board glyphs are copied byte for byte', () => {
  for (const [id, d] of Object.entries(BOARD_GLYPHS)) {
    assert.equal(PAGE_GLYPHS[id as keyof typeof PAGE_GLYPHS], d, id);
  }
});

function walk(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (/\.(ts|tsx)$/.test(name)) out.push(p);
  }
  return out;
}

test('Lucide is not imported anywhere in src', () => {
  const hits = walk(join(process.cwd(), 'src')).filter((f) => /from ['"]lucide-react['"]/.test(readFileSync(f, 'utf8')));
  assert.deepEqual(hits, []);
});

test('the active link has no amber bar', () => {
  assert.equal(/inset 2px 0 0/.test(shellCss), false);
  assert.equal(/var\(--amber\)/.test(shellCss), false);
});

test('rail link and spacing follow the board', () => {
  const link = rule(shellCss, '.rail-link');
  assert.match(link, /min-height:\s*40px/);
  assert.match(link, /border-radius:\s*var\(--radius-ctl\)/);
  assert.match(rule(shellCss, '.rail-group'), /margin-top:\s*22px/);
  assert.match(rule(shellCss, '.rail-col'), /padding:\s*22px 16px var\(--sp-gap-3\)/);
  assert.match(rule(shellCss, '.rail-group-name'), /padding:\s*0 12px 6px/);
  assert.match(rule(shellCss, '.rail'), /background:\s*var\(--rail-bg\)/);
});

test('rail link is 44 px on touch screens only', () => {
  assert.match(shellCss, /@media \(pointer: coarse\)\s*\{[^@]*\.rail-link\s*\{\s*min-height:\s*44px/);
});

test('the 3200 px rule lives in shell.css, not page.css', () => {
  assert.match(shellCss, /@media \(min-width: 3200px\)[\s\S]*?\.rail-col[\s\S]*?calc\(100vh \/ 1\.5\)/);
  assert.equal(/\.rail\b/.test(pageCss), false);
});

test('collapsed rail is 76 px and hides labels', () => {
  assert.match(shellCss, /\.rail\[data-collapsed='true'\]\s*\{[^}]*width:\s*76px/);
  assert.match(shellCss, /\.rail\[data-collapsed='true'\] \.rail-label/);
});

test('logo hover lifts the top block 2.5 px and the middle 1.2 px', () => {
  assert.match(shellCss, /\.rail-logo:hover \.mark-b3\s*\{[^}]*translateY\(-2\.5px\)/);
  assert.match(shellCss, /\.rail-logo:hover \.mark-b2\s*\{[^}]*translateY\(-1\.2px\)/);
});

test('the wordmark reads the --wm tokens, with no literal colours', () => {
  const src = readFileSync(join(process.cwd(), 'src/app/Wordmark.tsx'), 'utf8');
  const word = src.slice(src.indexOf('export function Wordmark'));
  assert.equal(/#[0-9a-fA-F]{3,8}\b/.test(word), false);
  assert.match(shellCss, /\.wordmark-watch\s*\{[^}]*var\(--wm-watch\)[^}]*var\(--wm-watch-shadow\)/);
  assert.match(shellCss, /\.wordmark-tower\s*\{[^}]*var\(--wm-on\)[^}]*var\(--wm-on-shadow\)/);
});

test('a page with no real loader (mod-tree) is not in the rail, every page with a loader still is', () => {
  const ids = railItems(PAGES, {}).flatMap((g) => g.items.map((i) => i.id));
  assert.equal(ids.includes('mod-tree'), false);
  const placeholders = PAGES.filter(isPlaceholder).map((p) => p.id);
  assert.deepEqual(placeholders, ['mod-tree']);
  for (const p of PAGES) {
    if (p.group === 'Footer') continue;
    assert.equal(ids.includes(p.id), !isPlaceholder(p), `${p.id} rail presence`);
  }
  assert.ok(PAGES.find((p) => p.id === 'mods') && ids.includes('mods'));
});

test('mod-tree still resolves from a direct link', () => {
  assert.equal(pageForLocation('?tab=mod-tree'), 'mod-tree');
  assert.equal(pageForLocation('?tab=mods&view=tree'), 'mod-tree');
});

test('issues badge prefers issues_badge_count, then needs_you_count, then open_issue_count', () => {
  assert.equal(issuesBadge({ issues_badge_count: 3, needs_you_count: 4, open_issue_count: 5 }), 3);
  assert.equal(issuesBadge({ issues_badge_count: 0, needs_you_count: 4 }), 0);
  assert.equal(issuesBadge({ needs_you_count: 4, open_issue_count: 5 }), 4);
  assert.equal(issuesBadge({ open_issue_count: 5 }), 5);
  assert.equal(issuesBadge(undefined), undefined);
});

test('Support pack and Sign out share one weight and colour, and the foot ends 12 px from the edge', () => {
  assert.match(rule(shellCss, '.rail-foot-link'), /font-weight:\s*400/);
  assert.match(rule(shellCss, '.rail-foot-link'), /color:\s*var\(--body\)/);
  assert.match(rule(shellCss, '.rail-signout'), /font-weight:\s*400/);
  assert.match(rule(shellCss, '.rail-signout'), /color:\s*var\(--body\)/);
  assert.match(rule(shellCss, '.rail-user'), /margin-top:\s*var\(--sp-gap-3\)/);
});

test('crashes badge shows groups and reports, with a spoken label', () => {
  const crashes = railItems(PAGES, { crashes: 1 }, 8).flatMap((g) => g.items).find((i) => i.id === 'crashes')!;
  assert.equal(crashes.badge, 1);
  assert.equal(crashes.badgeText, undefined); // the badge is a square now; counts live in the label and the tip
  assert.equal(crashes.badgeLabel, 'Crashes, 1 crash, 8 reports to look at');
  const same = railItems(PAGES, { crashes: 3 }, 3).flatMap((g) => g.items).find((i) => i.id === 'crashes')!;
  assert.equal(same.badgeText, undefined);
});

test('crashes and issues badges are yellow squares: a dot kind, no number text, counts in the spoken label', () => {
  const items = railItems(PAGES, { crashes: 1, issues: 5 }, 8).flatMap((g) => g.items);
  const crashes = items.find((i) => i.id === 'crashes')!;
  const issues = items.find((i) => i.id === 'issues')!;
  for (const it of [crashes, issues]) {
    assert.equal(it.badgeKind, 'dot', it.id);
    assert.equal(it.badgeText, undefined, it.id);
  }
  assert.equal(crashes.badgeLabel, 'Crashes, 1 crash, 8 reports to look at');
  assert.equal(issues.badgeLabel, 'Issues, 5 open');
  assert.equal(items.find((i) => i.id === 'crashes')!.badge, 1);
  const one = railItems(PAGES, { issues: 1 }).flatMap((g) => g.items).find((i) => i.id === 'issues')!;
  assert.equal(one.badgeLabel, 'Issues, 1 open');
  const plain = railItems(PAGES, { crashes: 3 }, 3).flatMap((g) => g.items).find((i) => i.id === 'crashes')!;
  assert.equal(plain.badgeLabel, 'Crashes, 3 crashes to look at');
});

test('the badge dot is a 10 px square in the needs fill, also when the rail is collapsed', () => {
  const dot = rule(shellCss, '.rail-badge-dot');
  assert.match(dot, /width:\s*10px/);
  assert.match(dot, /height:\s*10px/);
  assert.match(dot, /background:\s*var\(--needs-fill\)/);
  assert.match(shellCss, /\.rail\[data-collapsed='true'\] \.rail-badge-dot\s*\{[^}]*width:\s*10px/);
});

test('the rail uses the kit Tip, not the browser title, for page links', () => {
  const src = readFileSync(join(process.cwd(), 'src/app/Rail.tsx'), 'utf8');
  assert.match(src, /<Tip\b/);
  assert.equal(/title=\{item\.label\}/.test(src), false);
  assert.match(src, /rail-badge rail-badge-dot/);
});
