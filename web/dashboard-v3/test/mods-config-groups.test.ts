import assert from 'node:assert/strict';
import { test } from 'node:test';
import { OTHER_GROUP_TITLE, configSide, filterConfigGroups, groupConfigsByMod, isRecentlyEdited, pickModGroup } from '../src/pages/mods/configGroups';
import type { ModsConfigListFile } from '../src/pages/mods/modsTypes';

const NOW = 1_800_000_000;
const f = (path: string, ageDays: number): ModsConfigListFile => ({
  path,
  size: 100,
  mtime: NOW - ageDays * 86400,
  has_backup: false,
  secret_hint: false,
});
const mods = [
  { id: 'create', displayName: 'Create', modrinthSlug: 'create' },
  { id: 'create_connected', displayName: 'Create: Connected' },
  { id: 'jade', displayName: 'Jade', modrinthSlug: 'jade' },
  { id: 'farmersdelight', displayName: "Farmer's Delight", modrinthSlug: 'farmers-delight' },
];

test('groups files under the closest mod and leaves the rest in other', () => {
  const r = groupConfigsByMod(
    [
      f('config/create-common.toml', 30),
      f('config/create_connected-common.toml', 1),
      f('config/jade/jade.json', 20),
      f('config/farmers-delight-common.toml', 40),
      f('config/server-rules.properties', 2),
    ],
    mods,
    NOW,
  );
  assert.deepEqual(
    r.groups.map((g) => [g.mod.id, g.files.length, g.edited]),
    [
      ['create_connected', 1, true],
      ['create', 1, false],
      ['farmersdelight', 1, false],
      ['jade', 1, false],
    ],
  );
  assert.deepEqual(r.other.map((x) => x.path), ['config/server-rules.properties']);
  assert.equal(r.otherEdited, true);
});

test('a file lands in one group only', () => {
  const r = groupConfigsByMod([f('config/create_connected-common.toml', 1)], mods, NOW);
  assert.equal(r.groups.length, 1);
  assert.equal(r.groups[0]!.mod.id, 'create_connected');
});

test('recent edit window is seven days', () => {
  assert.equal(isRecentlyEdited(f('config/a.toml', 6), NOW), true);
  assert.equal(isRecentlyEdited(f('config/a.toml', 8), NOW), false);
  assert.equal(isRecentlyEdited({ ...f('config/a.toml', 1), mtime: 0 }, NOW), false);
});

test('filter matches name, id or file path', () => {
  const r = groupConfigsByMod([f('config/jade/jade.json', 20), f('config/create-common.toml', 1)], mods, NOW);
  assert.equal(filterConfigGroups(r.groups, 'jad').length, 1);
  assert.equal(filterConfigGroups(r.groups, 'common').length, 1);
  assert.equal(filterConfigGroups(r.groups, '').length, 2);
});

test('a file with an owner goes to that mod even when its name looks like another', () => {
  const r = groupConfigsByMod(
    [
      { ...f('config/create_cold_sweat-server.toml', 3), owner_mod_id: 'cold_sweat' },
      f('config/create-server.toml', 3),
    ],
    [...mods, { id: 'cold_sweat', displayName: 'Cold Sweat' }],
    NOW,
  );
  assert.deepEqual(r.groups.map((g) => [g.mod.id, g.files.length]), [['cold_sweat', 1], ['create', 1]]);
  assert.equal(r.other.length, 0);
});

test('groups carry a side word from the file names', () => {
  const r = groupConfigsByMod(
    [f('config/create-client.toml', 3), f('config/create-common.toml', 3), f('config/jade/jade.json', 3), f('config/jade-server.toml', 3)],
    mods,
    NOW,
  );
  const create = r.groups.find((g) => g.mod.id === 'create')!;
  assert.equal(create.side, 'both');
  assert.deepEqual(create.files.map((x) => configSide(x.path)), ['client', 'both']);
  assert.equal(r.groups.find((g) => g.mod.id === 'jade')!.side, 'server');
  assert.equal(configSide('config/a.json'), 'unknown');
  assert.equal(configSide('config/a-client.toml'), 'client');
});

test('groups sort edited this week first, then A to Z; search matches names and files', () => {
  const r = groupConfigsByMod(
    [f('config/create-common.toml', 30), f('config/jade/jade.json', 1), f('config/farmersdelight-common.toml', 40)],
    mods,
    NOW,
  );
  assert.deepEqual(r.groups.map((g) => g.mod.id), ['jade', 'create', 'farmersdelight']);
  assert.equal(filterConfigGroups(r.groups, 'jade.json').length, 1);
  assert.equal(filterConfigGroups(r.groups, "farmer's").length, 1);
});

test('mods with no files are not listed, and a requested mod is found by id', () => {
  const r = groupConfigsByMod([f('config/jade/jade.json', 1)], mods, NOW);
  assert.equal(r.groups.length, 1);
  assert.equal(pickModGroup(r, 'jade'), 'jade');
  assert.equal(pickModGroup(r, 'nothing'), null);
});

test('leftover files land in a last group named for what they are', () => {
  const r = groupConfigsByMod([f('config/server-rules.properties', 2)], mods, NOW);
  assert.equal(OTHER_GROUP_TITLE, 'Not matched to a mod');
  assert.equal(r.other.length, 1);
});

test('the mock config list groups into 30 mods plus a last group, using the owners it sends', async () => {
  const { createInitialConfigFiles, MOCK_CONFIG_OWNERS } = await import('../scripts/mock-mods-data');
  const { readFileSync } = await import('node:fs');
  const ops = JSON.parse(readFileSync(new URL('../mock/routes/ops-cache.json', import.meta.url), 'utf8'));
  const refs = ops.running_mods.mods.map((m: { id: string; display_name: string }) => ({ id: m.id, displayName: m.display_name }));
  const nowSec = Math.floor(Date.now() / 1000);
  const files = createInitialConfigFiles().map((e) => ({
    path: e.path, size: 1, mtime: e.mtime, has_backup: false, secret_hint: false,
    ...(MOCK_CONFIG_OWNERS[e.path] ? { owner_mod_id: MOCK_CONFIG_OWNERS[e.path] } : {}),
  }));
  const r = groupConfigsByMod(files, refs, nowSec);
  assert.ok(r.groups.length >= 28, 'about thirty mods have config files, got ' + r.groups.length);
  const create = r.groups.find((g) => g.mod.id === 'create')!;
  assert.deepEqual(create.files.map((x) => x.path), ['config/create-client.toml', 'config/create-common.toml', 'config/create-server.toml']);
  assert.equal(create.side, 'both');
  assert.equal(r.groups.find((g) => g.mod.id === 'create_connected')!.files.length, 1);
  assert.ok(!create.files.some((x) => x.path.includes('cold_sweat')));
  assert.ok(r.other.some((x) => x.path === 'config/create_cold_sweat-server.toml'), 'its owner is not installed');
  assert.equal(r.groups.find((g) => g.mod.id === 'ctov')!.files.length, 3);
});
