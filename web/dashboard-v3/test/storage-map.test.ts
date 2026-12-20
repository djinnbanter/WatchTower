import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireLive, WireOpsCache } from '../src/api/wire.gen';
import { buildStorageTree, type StorageNode } from '../src/pages/insights/storageTree';
import {
  KIND_ORDER,
  KIND_TOKEN,
  SMALL_SHARE,
  crumbChain,
  groupSmall,
  keyAction,
  kindOf,
  kindsIn,
  labelMode,
  layoutMap,
  mapHeight,
  moveTile,
  parentPath,
  resolvePath,
  shadePct,
  tileAria,
  tileColor,
  tooltipPos,
} from '../src/pages/storage/mapModel';
import { buildStorageView, runwayPhrase, storageAnswer } from '../src/pages/storage/view';

function loadMock<T>(file: string): T {
  return JSON.parse(readFileSync(new URL(`../mock/routes/${file}`, import.meta.url), 'utf8')) as T;
}
const live = loadMock<WireLive>('live.json');
const ops = loadMock<WireOpsCache>('ops-cache.json');
const tree = buildStorageTree({ live, ops, includeBackups: true });

const node = (id: string, gb: number, over: Partial<StorageNode> = {}): StorageNode => ({
  id,
  label: id,
  path: id,
  gb,
  tone: 'other',
  ...over,
});

// ---- grouping ----

test('groupSmall rolls everything under 1.5% into one "N smaller folders" tile that opens like a folder', () => {
  const parent = node('p', 100, {
    children: [node('a', 60), node('b', 30), node('c', 8), node('d', 1), node('e', 0.5), node('f', 0.5)],
  });
  const view = groupSmall(parent);
  assert.deepEqual(view.map((n) => n.id), ['a', 'b', 'c', 'small:p']);
  const group = view.at(-1)!;
  assert.equal(group.label, '3 smaller folders');
  assert.equal(group.isGroup, true);
  assert.equal(group.gb, 2);
  assert.deepEqual(group.children!.map((n) => n.id), ['d', 'e', 'f']);
  assert.equal(SMALL_SHARE, 0.015);
});

test('groupSmall leaves a single small folder alone and never groups a group', () => {
  const parent = node('p', 100, { children: [node('a', 90), node('b', 9.5), node('c', 0.5)] });
  assert.deepEqual(groupSmall(parent).map((n) => n.id), ['a', 'b', 'c']);
  const many = node('p', 100, { children: [node('a', 98), node('b', 0.5), node('c', 0.5), node('d', 1)] });
  const group = groupSmall(many).at(-1)!;
  assert.equal(group.isGroup, true);
  assert.deepEqual(groupSmall(group).map((n) => n.id), group.children!.map((n) => n.id));
});

test('groupSmall keeps a folder whole when every child is small or there are fewer than three', () => {
  assert.deepEqual(groupSmall(node('p', 10, { children: [node('a', 5), node('b', 5)] })).map((n) => n.id), ['a', 'b']);
  assert.deepEqual(groupSmall(node('p', 0, { children: [node('a', 0), node('b', 0), node('c', 0)] })).map((n) => n.id), ['a', 'b', 'c']);
});

test('the mock server folder groups its tiny folders, and the group opens through the path', () => {
  const rest = tree.root!.children!.find((c) => c.id === 'other')!;
  const view = groupSmall(rest);
  const group = view.find((n) => n.isGroup)!;
  assert.ok(group, 'the rest of the server has a group tile');
  assert.match(group.label, /^\d+ smaller folders$/);
  const chain = crumbChain(tree.root, ['root', 'other', group.id]);
  assert.deepEqual(chain.map((n) => n.id), ['root', 'other', group.id]);
  assert.equal(resolvePath(tree.root, ['root', 'other', group.id])?.id, group.id);
  // The top level also groups: mods and logs are each a fraction of a percent next to the backups.
  const top = groupSmall(tree.root!);
  assert.ok(top.some((n) => n.isGroup && n.children!.some((c) => c.id === 'mods')));
});

test('crumbChain stops at an id that is not a tile and parentPath never goes above the root', () => {
  assert.deepEqual(crumbChain(tree.root, ['root', 'nope']).map((n) => n.id), ['root']);
  assert.deepEqual(crumbChain(null, ['root']), []);
  assert.deepEqual(parentPath(['root', 'world']), ['root']);
  assert.deepEqual(parentPath(['root']), ['root']);
});

// ---- size and layout ----

test('map height follows the width at about 16:9 with a floor of 320 and a ceiling of 560', () => {
  assert.equal(mapHeight(1000), 563 > 560 ? 560 : 563);
  assert.equal(mapHeight(800), 450);
  assert.equal(mapHeight(400), 320);
  assert.equal(mapHeight(0), 320);
  assert.equal(mapHeight(Number.NaN), 320);
  assert.equal(mapHeight(2400), 560);
});

test('layoutMap keeps every tile inside the box with a 2 px gap between neighbours', () => {
  const nodes = [node('a', 50), node('b', 25), node('c', 13), node('d', 7), node('e', 3), node('f', 2)];
  const W = 900;
  const H = 506;
  const tiles = layoutMap(nodes, W, H, 2);
  assert.equal(tiles.length, nodes.length);
  for (const t of tiles) {
    assert.ok(t.x >= 0 && t.y >= 0 && t.x + t.w <= W + 1e-6 && t.y + t.h <= H + 1e-6, `${t.id} inside`);
    assert.ok(t.w > 0 && t.h > 0);
  }
  for (let i = 0; i < tiles.length; i++) {
    for (let j = i + 1; j < tiles.length; j++) {
      const a = tiles[i]!;
      const b = tiles[j]!;
      const sepX = Math.max(b.x - (a.x + a.w), a.x - (b.x + b.w));
      const sepY = Math.max(b.y - (a.y + a.h), a.y - (b.y + b.h));
      assert.ok(Math.max(sepX, sepY) >= 2 - 1e-6, `${a.id} and ${b.id} are at least 2 px apart`);
    }
  }
});

test('layoutMap areas follow the sizes and shares add up', () => {
  const tiles = layoutMap([node('a', 75), node('b', 25)], 800, 450, 2);
  const a = tiles.find((t) => t.id === 'a')!;
  const b = tiles.find((t) => t.id === 'b')!;
  assert.ok(a.w * a.h > b.w * b.h * 2.5);
  assert.equal(a.sharePct + b.sharePct, 100);
  assert.deepEqual(layoutMap([], 800, 450), []);
  assert.deepEqual(layoutMap([node('a', 1)], 0, 450), []);
});

test('a rolled-up group tile keeps a readable size however little it holds', () => {
  const parent = node('p', 100, { children: [node('a', 90), node('b', 8.6), node('c', 0.7), node('d', 0.7)] });
  const tiles = layoutMap(groupSmall(parent), 800, 450, 2);
  const g = tiles.find((t) => t.node.isGroup)!;
  assert.ok(g.w >= 96 && g.h >= 52, `group tile is  by `);
  assert.equal(g.label, 'full');
  assert.equal(g.sharePct, 1.4);
});

test('labels fall back from name and size, to the name alone, to nothing', () => {
  assert.equal(labelMode(200, 120), 'full');
  assert.equal(labelMode(96, 52), 'full');
  assert.equal(labelMode(95, 80), 'name');
  assert.equal(labelMode(120, 30), 'name');
  assert.equal(labelMode(51, 80), 'none');
  assert.equal(labelMode(300, 23), 'none');
});

// ---- colour by kind ----

test('kinds come from the tone, and WatchTower is found by its folder', () => {
  assert.equal(kindOf(node('x', 1, { tone: 'world' })), 'world');
  assert.equal(kindOf(node('x', 1, { tone: 'mods' })), 'mods');
  assert.equal(kindOf(node('x', 1, { tone: 'logs' })), 'logs');
  assert.equal(kindOf(node('x', 1, { tone: 'backups' })), 'backups');
  assert.equal(kindOf(node('x', 1)), 'other');
  assert.equal(kindOf(node('watchtower', 1, { path: 'watchtower' })), 'watchtower');
  assert.equal(kindOf(node('wt', 1, { path: 'watchtower/ops-cache', label: 'Ops cache' })), 'watchtower');
  assert.equal(kindOf(node('wt2', 1, { label: 'WatchTower data' })), 'watchtower');
  assert.equal(kindOf(node('bluemap', 1, { path: 'bluemap' })), 'other');
});

test('every kind has its own existing chart token, and tiles are tinted by kind', () => {
  assert.equal(new Set(KIND_ORDER.map((k) => KIND_TOKEN[k])).size, KIND_ORDER.length);
  for (const k of KIND_ORDER) assert.match(KIND_TOKEN[k], /^--ch-/);
  const tiles = layoutMap(
    [node('w', 50, { tone: 'world' }), node('m', 30, { tone: 'mods' }), node('wt', 20, { path: 'watchtower' })],
    800,
    450,
  );
  assert.deepEqual(tiles.map((t) => t.kind).sort(), ['mods', 'watchtower', 'world']);
  assert.deepEqual(kindsIn(tiles), ['world', 'mods', 'watchtower']);
  assert.equal(tileColor('world', 50), 'color-mix(in srgb, var(--ch-disk) 50%, var(--s1))');
});

test('shade rises with size inside a kind and stays in range', () => {
  assert.equal(shadePct(10, 10), 68);
  assert.ok(shadePct(5, 10) < shadePct(10, 10));
  assert.ok(shadePct(1, 10) < shadePct(5, 10));
  assert.equal(shadePct(0, 10), 26);
  assert.equal(shadePct(5, 0), 26);
  assert.ok(shadePct(100, 10) <= 68);
  const tiles = layoutMap([node('big', 80, { tone: 'world' }), node('small', 5, { tone: 'world' }), node('log', 15, { tone: 'logs' })], 800, 450);
  const by = (id: string) => tiles.find((t) => t.id === id)!;
  assert.ok(by('big').shade > by('small').shade);
  assert.equal(by('log').shade, 68, 'the only logs tile is the biggest of its kind');
});

// ---- tooltip and names ----

test('tile names and tooltips carry name, size, share and the file count when known', () => {
  const [t] = layoutMap([node('Backups', 158.9, { tone: 'backups', fileCount: 1578, children: [node('x', 1)] })], 800, 450);
  assert.equal(tileAria(t!), 'Backups, 158.9 GB, 100.0% of this view, 1,578 files, has folders inside');
  const [u] = layoutMap([node('Logs', 0.4)], 800, 450);
  assert.equal(tileAria(u!), 'Logs, 410 MB, 100.0% of this view');
});

test('the tooltip stays inside the map, below the tile when there is room and above it when not', () => {
  const low = tooltipPos({ x: 10, y: 10, w: 100, h: 50 }, 800, 450);
  assert.equal(low.top, 66);
  assert.ok(low.left >= 114);
  const bottom = tooltipPos({ x: 700, y: 380, w: 100, h: 70 }, 800, 450);
  assert.ok(bottom.top < 380);
  assert.ok(bottom.left <= 800 - 114);
});

// ---- keyboard ----

test('arrow keys move to the nearest tile in that direction', () => {
  const tiles = layoutMap([node('a', 50), node('b', 25), node('c', 15), node('d', 10)], 800, 450);
  const at = (id: string) => tiles.find((t) => t.id === id)!;
  for (const t of tiles) {
    for (const key of ['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'] as const) {
      const next = moveTile(tiles, t.id, key)!;
      assert.ok(tiles.some((x) => x.id === next));
      if (next === t.id) continue;
      const n = at(next);
      const dx = n.x + n.w / 2 - (t.x + t.w / 2);
      const dy = n.y + n.h / 2 - (t.y + t.h / 2);
      if (key === 'ArrowRight') assert.ok(dx > 0);
      if (key === 'ArrowLeft') assert.ok(dx < 0);
      if (key === 'ArrowDown') assert.ok(dy > 0);
      if (key === 'ArrowUp') assert.ok(dy < 0);
    }
  }
  // Walking right from the left-most tile eventually reaches the right-most one, and walking back returns.
  const ordered = [...tiles].sort((p, q) => p.x - q.x || p.y - q.y);
  let id: string = ordered[0]!.id;
  const seen = new Set([id]);
  for (let i = 0; i < tiles.length; i++) {
    const next = moveTile(tiles, id, 'ArrowRight')!;
    if (next === id) break;
    id = next;
    seen.add(id);
  }
  assert.ok(seen.size >= 2);
});

test('an arrow at the edge stays put, Home and End jump, and no current tile starts at the first', () => {
  const tiles = layoutMap([node('a', 60), node('b', 40)], 800, 450);
  const first = [...tiles].sort((p, q) => p.y - q.y || p.x - q.x);
  assert.equal(moveTile(tiles, null, 'ArrowDown'), first[0]!.id);
  assert.equal(moveTile(tiles, first[0]!.id, 'Home'), first[0]!.id);
  assert.equal(moveTile(tiles, first[0]!.id, 'End'), first.at(-1)!.id);
  const left = [...tiles].sort((p, q) => p.x - q.x)[0]!;
  assert.equal(moveTile(tiles, left.id, 'ArrowLeft'), left.id);
  assert.equal(moveTile([], 'a', 'ArrowLeft'), null);
});

test('Enter goes in only where there is something inside, Escape goes up only below the top', () => {
  assert.deepEqual(keyAction('Enter', { canEnter: true, depth: 0 }), { kind: 'into' });
  assert.deepEqual(keyAction('Enter', { canEnter: false, depth: 2 }), { kind: 'select' });
  assert.deepEqual(keyAction('Escape', { canEnter: true, depth: 1 }), { kind: 'up' });
  assert.equal(keyAction('Escape', { canEnter: true, depth: 0 }), null);
  assert.deepEqual(keyAction('ArrowLeft', { canEnter: false, depth: 0 }), { kind: 'move', key: 'ArrowLeft' });
  assert.deepEqual(keyAction(' ', { canEnter: false, depth: 0 }), { kind: 'select' });
  assert.equal(keyAction('a', { canEnter: true, depth: 1 }), null);
});

// ---- the Storage answer line ----

test('runway words: days, weeks, more than a year, and nothing for a number that is not a runway', () => {
  assert.equal(runwayPhrase(99.5), 'about 14 weeks');
  assert.equal(runwayPhrase(9.2), 'about 9 days');
  assert.equal(runwayPhrase(1), 'about 1 day');
  assert.equal(runwayPhrase(14), 'about 14 days');
  assert.equal(runwayPhrase(27.6), 'about 28 days');
  assert.equal(runwayPhrase(28), 'about 4 weeks');
  assert.equal(runwayPhrase(400), 'more than a year');
  assert.equal(runwayPhrase(0), null);
  assert.equal(runwayPhrase(-3), null);
  assert.equal(runwayPhrase(undefined), null);
});

test('the answer line uses the AMP numbers and only says "lasts" when the trend gives a number', () => {
  const amp = { verdict: 'filling', days_until_full: 99.5, confidence: 'low' };
  assert.deepEqual(storageAnswer(149.86, 176.62, amp), {
    head: '149.9 GB free of 176.6 GB. At this rate it lasts about 14 weeks.',
    sub: 'This is an early estimate. It firms up as more days are recorded.',
  });
  assert.equal(storageAnswer(149.86, 176.62, { ...amp, confidence: 'ok' }).sub, undefined);
  const stable = storageAnswer(149.86, 176.62, { verdict: 'stable' });
  assert.equal(stable.head, '149.9 GB free of 176.6 GB.');
  assert.equal(stable.sub, 'Free space is holding steady.');
  const none = storageAnswer(149.86, 176.62, undefined);
  assert.equal(none.head, '149.9 GB free of 176.6 GB.');
  assert.ok(!/lasts/.test(none.head + none.sub));
  assert.ok(!/lasts/.test(storageAnswer(149.86, 176.62, { verdict: 'insufficient' }).head));
  assert.equal(storageAnswer(149.86, undefined, undefined).head, '149.9 GB free.');
  assert.equal(storageAnswer(undefined, undefined, amp).head, 'Disk numbers are not reported yet.');
  assert.match(storageAnswer(5, 100, { verdict: 'filling', days_until_full: 0 }).sub ?? '', /Clear space soon/);
});

test('buildStorageView reads the same mock the other pages read', () => {
  const vm = buildStorageView({ live, ops }, 'UTC');
  assert.match(vm.answer.head, /^387 GB free of 1,000 GB\. At this rate it lasts about 19 days\.$/);
  assert.equal(vm.diskKpis[1]!.value, 'About 19 days');
  assert.equal(vm.diskKpis.map((k) => k.label).join(','), 'Free,Runway,Falls by');
  assert.ok(vm.tree.root);
  assert.equal(vm.freeNote, 'Down about 20.1 GB a day');
  assert.equal(buildStorageView({}, 'UTC').answer.head, 'Disk numbers are not reported yet.');
});

// ---- the component, rendered once on the server ----

import { createElement } from 'react';
import { renderToString } from 'react-dom/server';
import { StorageMap } from '../src/pages/storage/StorageMap';

test('the map renders one roving tab stop, a legend and a name on every tile', () => {
  const rest = tree.root!.children!.find((c) => c.id === 'other')!;
  const html = renderToString(
    createElement(StorageMap, { active: rest, depth: 1, selectedId: null, onSelect: () => {}, onEnter: () => {}, focusTick: 0 }),
  );
  assert.equal((html.match(/tabindex="0"/g) ?? []).length, 1, 'exactly one tile is in the tab order');
  assert.ok((html.match(/tabindex="-1"/g) ?? []).length >= 3);
  assert.match(html, /aria-label="Colours by kind"/);
  assert.match(html, /5 smaller folders/);
  assert.match(html, /aria-label="BlueMap web tiles, 3\.9 GB, 59\.1% of this view/);
  assert.match(html, /WatchTower data/);
  assert.match(html, /Darker means bigger within a kind/);
});

test('Insights has the tab order from the plan', () => {
  const src = readFileSync(new URL('../src/pages/insights/InsightsPage.tsx', import.meta.url), 'utf8');
  const ids = [...src.slice(src.indexOf('INSIGHTS_TABS'), src.indexOf('function readOmitHeap')).matchAll(/id: '([a-z]+)'/g)].map((m) => m[1]);
  assert.deepEqual(ids, ['overview', 'incidents', 'load', 'schedule', 'world', 'configs', 'digest']);
  // The look-back toggle shows on every tab (task 1.5); windowToggleState says where it is greyed.
  assert.match(src, /windowToggleState\(view\)/);
  assert.match(src, /label: 'Settings and Java flags'/);
});
