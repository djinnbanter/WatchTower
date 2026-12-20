import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { gunzipSync } from 'node:zlib';
import * as scorer from './modSideScorer.js';
import { CONNECTOR_IDS, useConnectorList, fromMods } from './modListGate.js';

const listsDir = fileURLToPath(new URL('../../../rulebook/lists/', import.meta.url));

/** The rulebook/lists/*.yaml files are flat: "- name: x" then "items: [a, b]". */
function yamlLists() {
  const out = {};
  for (const f of readdirSync(listsDir).filter((n) => n.endsWith('.yaml'))) {
    const text = readFileSync(listsDir + f, 'utf8');
    for (const m of text.matchAll(/-\s*name:\s*(\S+)\s*\n\s*items:\s*\[([^\]]*)\]/g)) {
      out[m[1]] = m[2].split(',').map((x) => x.trim()).filter(Boolean);
    }
  }
  return out;
}

const sorted = (xs) => [...xs].sort();

test('scorer literals equal the YAML lists', () => {
  const lists = yamlLists();
  for (const [key, name] of Object.entries(scorer.LIST_NAMES)) {
    assert.deepEqual(sorted(scorer[key]), sorted(lists[name]), `${key} vs ${name}`);
  }
  assert.deepEqual(sorted(CONNECTOR_IDS), sorted(lists['list.mods.connector']));
});

test('server libraries are in their own list, read by blame and not by the scorer', () => {
  const lists = yamlLists();
  assert.deepEqual(sorted(lists['list.mods.server_library']),
    sorted(['patchouli', 'resourcefullib', 'moonlight', 'cyclopscore', 'puzzleslib', 'placebo', 'creativecore', 'connectorextras']));
  for (const id of lists['list.mods.server_library']) {
    assert.equal(scorer.LIBRARY_IDS.has(id), false, id + ' must not be a client library');
  }
});

test('shipped bundle lists equal the YAML lists', () => {
  const bundle = JSON.parse(gunzipSync(readFileSync(new URL('../rulebook/builtin.json.gz', import.meta.url))));
  const lists = yamlLists();
  for (const name of Object.keys(lists)) {
    assert.deepEqual(sorted(bundle.lists[name] || []), sorted(lists[name]), name);
  }
});

test('useModLists reads the bundle list and falls back to the literal without one', () => {
  const mods = [{ id: 'zzclient', dependencies: [] }];
  const count = () => {
    const optional = { mods: JSON.parse(JSON.stringify(mods)) };
    scorer.applyModSideScoring(optional);
    return optional.mods[0].side_bucket ?? optional.mods[0].bucket ?? JSON.stringify(optional.mods[0]);
  };
  const base = count();
  scorer.useModLists({ 'list.mods.client_only': ['zzclient'] });
  assert.notEqual(count(), base, 'a bundle list changes the answer');
  scorer.useModLists({});
  assert.equal(count(), base, 'no list in the bundle falls back to the literal');
  scorer.useModLists(null);
  assert.equal(count(), base);
});

test('useConnectorList reads the bundle list and falls back to the literal', () => {
  const mods = [{ id: 'sinytra_x' }];
  assert.equal(fromMods(mods).hasConnector(), false);
  useConnectorList({ 'list.mods.connector': ['sinytra_x'] });
  assert.equal(fromMods(mods).hasConnector(), true);
  useConnectorList({});
  assert.equal(fromMods(mods).hasConnector(), false);
  assert.equal(fromMods([{ id: 'connector' }]).hasConnector(), true);
  useConnectorList(null);
});
