import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { PAGES, isPlaceholder } from '../src/app/pages';
import type { SettingsPanelId } from '../src/app/pages';
import { canSeeFor, fold, rankSearch } from '../src/app/search/rank';
import { SETTING_KEYWORDS, buildSearchIndex } from '../src/app/search/searchIndex';
import { SETTINGS_TILES } from '../src/pages/settings/settingsView';

const PANELS = SETTINGS_TILES.flatMap((g) => g.tiles).map((t) => ({ id: t.id as SettingsPanelId, title: t.title, lead: t.lead }));

const items = buildSearchIndex({
  pages: PAGES.filter((p) => !isPlaceholder(p) && p.group !== 'Footer').map((p) => ({ id: p.id, label: p.label })),
  settingsPanels: PANELS,
  mods: [
    { id: 'create', name: 'Create' },
    { id: 'ftbquests', name: 'FTB Quests' },
    { id: 'jei', name: 'Just Enough Items' },
    { id: 'créme', name: 'Crème Brûlée' },
  ],
  issues: [
    { key: 'issue:create-6', title: 'Create 6.0.10 is out of date and 19 mods depend on it', mod: 'create' },
    { key: 'issue:mspt', title: 'Ticks are slow in the Nether' },
    { key: 'issue:create-crash', title: 'A Create contraption crashed the server', mod: 'create' },
  ],
  crashes: [{ id: 'abc123', title: 'Server crash on 25 Nov' }],
  wiki: [{ slug: 'Backups', title: 'Backups' }, { slug: 'On-Disk-Files', title: 'What WatchTower writes' }],
});
const all = () => true;
const first = (q: string, canSee = all) => rankSearch(items, q, canSee)[0]?.items[0];

test('"alerts" finds the Settings Alerts panel first', () => {
  const hit = first('alerts')!;
  assert.equal(hit.kind, 'setting');
  assert.equal(hit.panel, 'alerts');
  assert.equal(hit.href, '?tab=settings&panel=alerts');
});

test('"create" finds the Create mod and the issue rows that name it', () => {
  const groups = rankSearch(items, 'create', all);
  assert.deepEqual(groups.map((g) => g.kind), ['mod', 'issue']);
  assert.equal(groups[0]!.items[0]!.href, '?tab=mods&mod=create');
  assert.equal(groups[1]!.items.length, 2);
});

test('a typo finds nothing: no fuzzy matching', () => {
  assert.deepEqual(rankSearch(items, 'railz', all), []);
  assert.deepEqual(rankSearch(items, 'ceate', all), []);
});

test('a reader who cannot see Settings gets no setting results', () => {
  assert.equal(rankSearch(items, 'alerts', (i) => i.kind !== 'setting').some((g) => g.kind === 'setting'), false);
  const asViewer = rankSearch(items, 'accounts', canSeeFor('viewer'));
  assert.equal(asViewer.some((g) => g.items.some((i) => i.panel === 'accounts')), false);
  assert.equal(rankSearch(items, 'accounts', canSeeFor('owner')).some((g) => g.items.some((i) => i.panel === 'accounts')), true);
  assert.equal(rankSearch(items, 'audit', canSeeFor('viewer')).some((g) => g.items.some((i) => i.panel === 'audit')), false);
});

test('an empty query lists the pages', () => {
  const groups = rankSearch(items, '   ', all);
  assert.equal(groups.length, 1);
  assert.equal(groups[0]!.kind, 'page');
  assert.ok(groups[0]!.items.length >= 15);
  assert.ok(groups[0]!.items.some((i) => i.title === 'Overview'));
});

test('settings are found by the words people type', () => {
  const panel = (q: string) => first(q)?.panel;
  assert.equal(panel('port'), 'general');
  assert.equal(first('password')?.kind, 'setting');
  assert.equal(panel('theme'), 'appearance');
  assert.equal(panel('font'), 'appearance');
  assert.equal(panel('tps'), 'monitoring');
  assert.equal(panel('backup folder'), 'backups');
  for (const id of Object.keys(SETTING_KEYWORDS)) assert.ok(PANELS.some((p) => p.id === id), `${id} is a real panel`);
});

test('ranking: title start beats word start beats inside; every word must match; accents fold', () => {
  const ranked = rankSearch(items, 'items', all);
  assert.equal(ranked[0]!.items[0]!.title, 'Just Enough Items');
  assert.equal(first('just items')?.title, 'Just Enough Items');
  assert.equal(first('just zzz'), undefined);
  assert.equal(fold('Crème'), 'creme');
  assert.equal(first('creme')?.title, 'Crème Brûlée');
  assert.equal(first('CREATE')?.title, 'Create');
  const startVsWord = rankSearch(
    [
      { id: 'a', kind: 'mod', title: 'Super Create', keywords: [], href: '' },
      { id: 'b', kind: 'mod', title: 'Create Deco', keywords: [], href: '' },
      { id: 'c', kind: 'mod', title: 'Recreate', keywords: [], href: '' },
    ],
    'create',
    all,
  )[0]!.items.map((i) => i.id);
  assert.deepEqual(startVsWord, ['b', 'a', 'c']);
});

test('groups come in a fixed order and each holds at most five', () => {
  const many = buildSearchIndex({ pages: [], settingsPanels: [], wiki: [], mods: Array.from({ length: 9 }, (_, i) => ({ id: `m${i}`, name: `Mod ${i}` })), issues: [{ key: 'k', title: 'Mod trouble' }] });
  const groups = rankSearch(many, 'mod', all);
  assert.deepEqual(groups.map((g) => g.kind), ['mod', 'issue']);
  assert.equal(groups[0]!.items.length, 5);
});

test('the index reads only cached data and adds no page', () => {
  const src = readFileSync(new URL('../src/app/search/searchIndex.ts', import.meta.url), 'utf8') + readFileSync(new URL('../src/app/search/rank.ts', import.meta.url), 'utf8');
  assert.ok(!/fetch\(|getJson|useQuery/.test(src));
});

test('Ctrl K and Cmd K open the box, a slash does not', async () => {
  const { isSearchShortcut, shortcutLabel } = await import('../src/app/search/shortcut');
  const key = (k: string, o: Partial<{ ctrlKey: boolean; metaKey: boolean; altKey: boolean; shiftKey: boolean }> = {}) => ({ key: k, ctrlKey: false, metaKey: false, altKey: false, shiftKey: false, ...o });
  assert.equal(isSearchShortcut(key('k', { ctrlKey: true })), true);
  assert.equal(isSearchShortcut(key('K', { metaKey: true })), true);
  assert.equal(isSearchShortcut(key('/')), false);
  assert.equal(isSearchShortcut(key('k')), false);
  assert.equal(isSearchShortcut(key('k', { ctrlKey: true, shiftKey: true })), false);
  assert.equal(shortcutLabel('Win32'), 'Ctrl K');
  assert.equal(shortcutLabel('MacIntel'), '⌘ K');
});

test('the rail has a Search row, the shell hosts the box, and the box is a combobox over a listbox', () => {
  const rail = readFileSync(new URL('../src/app/Rail.tsx', import.meta.url), 'utf8');
  assert.ok(rail.includes('>Search</span>') && rail.includes('openSearch'));
  assert.ok(rail.indexOf('rail-search') < rail.indexOf('aria-label="Pages"'), 'the row sits above the page list');
  assert.ok(readFileSync(new URL('../src/app/Shell.tsx', import.meta.url), 'utf8').includes('<SearchPalette />'));
  const box = readFileSync(new URL('../src/app/search/SearchPalette.tsx', import.meta.url), 'utf8');
  for (const part of ['role="combobox"', 'role="listbox"', 'role="option"', 'aria-activedescendant', 'ArrowDown', 'ArrowUp', "'Enter'", "No matches for '"]) assert.ok(box.includes(part), part);
  assert.ok(!/key === '\/'/.test(box), 'no slash key');
  assert.ok(box.includes("from '../../kit/Dialog'"));
});
