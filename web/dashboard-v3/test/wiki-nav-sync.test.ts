import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { test } from 'node:test';

// The wiki menu lives in two places: the NAV array in scripts/build-wiki.mjs and docs/wiki/_Sidebar.md.
// These readers mirror parseSidebar and parseNav in tools/audit-docs.mjs.
type Group = { label: string; pages: string[] };

const toSlug = (s: string): string => s.trim().replace(/ +/g, '-');

function parseSidebar(text: string): Group[] {
  const groups: Group[] = [];
  for (const line of text.split(/\r?\n/)) {
    const h = line.match(/^\*\*(.+?)\*\*\s*$/);
    if (h) { groups.push({ label: h[1].trim(), pages: [] }); continue; }
    const p = line.match(/^\s*[-*]\s*\[\[([^\]|]+)(?:\|[^\]]*)?\]\]/);
    if (p && groups.length) groups[groups.length - 1].pages.push(toSlug(p[1]));
  }
  return groups;
}

function parseNav(text: string): Group[] | null {
  const lines = text.split(/\r?\n/);
  const start = lines.findIndex((l) => /^const NAV = \[/.test(l));
  if (start < 0) return null;
  const groups: Group[] = [];
  let inPages = false;
  for (let i = start + 1; i < lines.length; i++) {
    const l = lines[i];
    if (/^\];/.test(l)) break;
    const label = l.match(/^\s*label:\s*['"]([^'"]+)['"]/);
    if (label) { groups.push({ label: label[1].trim(), pages: [] }); inPages = false; continue; }
    if (/^\s*pages:\s*\[/.test(l)) inPages = true;
    if (inPages && groups.length) {
      for (const p of l.matchAll(/['"]([^'"]+)['"]/g)) groups[groups.length - 1].pages.push(toSlug(p[1]));
    }
    if (inPages && /\]/.test(l)) inPages = false;
  }
  return groups;
}

const flat = (g: Group[]): string[] => g.flatMap((x) => x.pages);

/** Empty when the NAV and the sidebar agree on group labels, group membership and page order. */
function navDifferences(sidebarText: string, navText: string): string[] {
  const side = parseSidebar(sidebarText);
  const nav = parseNav(navText);
  if (!nav) return ['no NAV array'];
  const out: string[] = [];
  if (!flat(side).length) out.push('the sidebar parsed to zero pages');
  if (!flat(nav).length) out.push('NAV parsed to zero pages');
  const s = new Set(flat(side));
  const n = new Set(flat(nav));
  for (const p of s) if (!n.has(p)) out.push(`${p} is in the sidebar but not in NAV`);
  for (const p of n) if (!s.has(p)) out.push(`${p} is in NAV but not in the sidebar`);
  const sl = side.map((g) => g.label).join(' | ');
  const nl = nav.map((g) => g.label).join(' | ');
  if (sl !== nl) out.push(`group labels differ: [${sl}] vs [${nl}]`);
  if (!out.length) {
    side.forEach((g, i) => { if (g.pages.join(',') !== nav[i].pages.join(',')) out.push(`group ${g.label} differs in pages or order`); });
  }
  return out;
}

const SIDEBAR = '**Start**\n- [[Home]]\n- [[Quick Start]]\n\n**Use**\n- [[Issues]]\n';
const NAV = "const NAV = [\n  {\n    id: 'a',\n    label: 'Start',\n    pages: [\n      'Home',\n      'Quick-Start',\n    ],\n  },\n  {\n    id: 'b',\n    label: 'Use',\n    pages: ['Issues'],\n  },\n];\n";

test('the real v3 wiki NAV matches docs/wiki/_Sidebar.md in groups and page order', () => {
  const root = path.join(process.cwd(), '..', '..');
  const sidebar = fs.readFileSync(path.join(root, 'docs', 'wiki', '_Sidebar.md'), 'utf8');
  const nav = fs.readFileSync(path.join(process.cwd(), 'scripts', 'build-wiki.mjs'), 'utf8');
  assert.ok(flat(parseNav(nav) ?? []).length > 10, 'NAV looks empty');
  assert.deepEqual(navDifferences(sidebar, nav), []);
});

test('the checker passes matching text and fails when a page is added to only one side', () => {
  assert.deepEqual(navDifferences(SIDEBAR, NAV), []);
  const sideExtra = SIDEBAR.replace('- [[Issues]]', '- [[Issues]]\n- [[Crashes]]');
  assert.deepEqual(navDifferences(sideExtra, NAV), ['Crashes is in the sidebar but not in NAV']);
  const navExtra = NAV.replace("['Issues']", "['Issues', 'Crashes']");
  assert.deepEqual(navDifferences(SIDEBAR, navExtra), ['Crashes is in NAV but not in the sidebar']);
});

test('the checker fails on a reorder and on a moved page', () => {
  const swapped = NAV.replace("'Home',\n      'Quick-Start',", "'Quick-Start',\n      'Home',");
  assert.ok(navDifferences(SIDEBAR, swapped).length > 0);
  const moved = SIDEBAR.replace('- [[Quick Start]]\n', '').replace('- [[Issues]]', '- [[Issues]]\n- [[Quick Start]]');
  assert.ok(navDifferences(moved, NAV).length > 0);
});
