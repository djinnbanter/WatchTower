import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import {
  allShownChecked,
  bulkActions,
  checkLabel,
  detailChips,
  footerText,
  needsForTree,
  nodeNote,
  packLineBoard,
  rowFlag,
  selectedLabel,
  sideFact,
  sideWord,
  toggleAllShown,
  type BoardMod,
} from '../src/pages/mods/board';

const mod = (over: Partial<BoardMod> = {}): BoardMod => ({
  id: 'a',
  displayName: 'Alpha',
  disabled: false,
  hasProblem: false,
  isOnModrinth: true,
  hasUpdate: false,
  sideBucket: 'both',
  ...over,
});

test('pack line reads like the board', () => {
  assert.equal(
    packLineBoard({ neoforge: '21.1.233', minecraft: '1.21.1', total: 146, server: 36, client: 12 }),
    'NeoForge 21.1.233 · Minecraft 1.21.1 · 146 mods: 98 for both sides, 36 server only, 12 client only',
  );
  assert.equal(packLineBoard({ total: 1, server: 0, client: 0 }), '1 mod: 1 for both sides, 0 server only, 0 client only');
});

test('side words for list rows and the detail fact', () => {
  assert.equal(sideWord('both'), 'Both');
  assert.equal(sideWord('server'), 'Server');
  assert.equal(sideWord('client'), 'Client');
  assert.equal(sideWord('unknown'), 'Unknown');
  assert.equal(sideFact('both'), 'Both, players need it too');
  assert.equal(sideFact('client'), 'Client, the server ignores it');
  assert.equal(sideFact('server'), 'Server, players don’t need it');
});

test('row flag: problem label first, then not on Modrinth, else none', () => {
  assert.deepEqual(rowFlag(mod({ hasProblem: true, problemLabel: 'Recipes not loading' })), { text: 'Recipes not loading', tone: 'needs' });
  assert.deepEqual(rowFlag(mod({ hasProblem: true })), { text: 'Problem', tone: 'needs' });
  assert.deepEqual(rowFlag(mod({ isOnModrinth: false })), { text: 'Not on Modrinth', tone: 'neutral' });
  assert.equal(rowFlag(mod()), null);
});

test('selection state', () => {
  const shown = ['a', 'b', 'c'];
  assert.equal(allShownChecked({}, shown), false);
  assert.equal(allShownChecked({ a: true, b: true, c: true }, shown), true);
  assert.equal(allShownChecked({}, []), false);
  const all = toggleAllShown({ z: true }, shown, true);
  assert.deepEqual(all, { z: true, a: true, b: true, c: true });
  assert.deepEqual(toggleAllShown(all, shown, false), { z: true });
  assert.equal(selectedLabel(3), '3 selected');
  assert.equal(checkLabel('Alpha'), 'Select Alpha');
});

test('bulk actions offer only what the server can do in one step', () => {
  assert.deepEqual(bulkActions([mod({ hasUpdate: true }), mod({ id: 'b' })]), [{ id: 'update', label: 'Update 1' }]);
  assert.deepEqual(bulkActions([mod({ id: 'b' })]), []);
});

test('footer text and detail chips', () => {
  assert.equal(footerText(17, 146), 'Showing 17 of 146.');
  assert.deepEqual(detailChips(mod({ displayName: 'Create' }), '6.0.0'), { version: 'Version 6.0.0', side: 'Client and server', on: 'Turned on' });
  assert.equal(detailChips(mod({ sideBucket: 'client', disabled: true }), '1').side, 'Client only');
  assert.equal(detailChips(mod({ sideBucket: 'server', disabled: true }), '1').on, 'Turned off');
  assert.equal(detailChips(mod({ sideBucket: 'server' }), '1').side, 'Server only');
});

test('tree: pack box covers NeoForge and Minecraft; bundled jars say so', () => {
  const edges = [
    { modId: 'neoforge', displayName: 'NeoForge', mandatory: true, installed: true },
    { modId: 'minecraft', displayName: 'Minecraft', mandatory: true, installed: true },
    { modId: 'flywheel', displayName: 'Flywheel', version: '1.0.1', mandatory: true, installed: true },
  ];
  assert.deepEqual(needsForTree(edges).map((e) => e.modId), ['flywheel']);
  assert.equal(nodeNote(edges[2]!, ['flywheel']), 'bundled inside the jar');
  assert.equal(nodeNote(edges[2]!, []), '1.0.1');
  assert.equal(nodeNote({ ...edges[2]!, installed: false, version: undefined }, []), 'Not installed');
  assert.equal(nodeNote({ ...edges[2]!, version: undefined }, []), 'Installed');
});

test('mock live mods_light: 98 both, 1 unscored, 36 server, 12 client; Create is 6.0.6 to 6.0.10', () => {
  const ops = JSON.parse(readFileSync(new URL('../mock/routes/ops-cache.json', import.meta.url), 'utf8'));
  const mods = ops.mods_light.mods as Array<{ id: string; side_score: string; version: string }>;
  const c = (s: string) => mods.filter((m) => m.side_score === s).length;
  assert.equal(c('both'), 98);
  assert.equal(c('server_only'), 36);
  assert.equal(c('client_only'), 12);
  assert.equal(mods.filter((m) => !m.side_score).length, 1);
  const mr = (ops.modrinth_scan.mods as Array<{ id: string; modrinth_compatible_version_number: string }>).find((m) => m.id === 'create')!;
  const create = mods.find((m) => m.id === 'create')!;
  assert.equal(create.version, '6.0.6');
  assert.equal(mr.modrinth_compatible_version_number, '6.0.10');
});
