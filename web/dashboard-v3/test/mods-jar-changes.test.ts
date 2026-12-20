import assert from 'node:assert/strict';
import test from 'node:test';
import {
  CHANGE_TONE,
  buildJarChangeTable,
  buildJarChanges,
  buildModHistoryTable,
  changeTagClass,
  filterModHistory,
  historyRetentionLine,
  jarBaseName,
  modHistorySourceCounts,
} from '../src/pages/mods/jarChanges';
import type { ModChangeItem, ModHistoryEntry } from '../src/pages/mods/view';

const MB = 1024 * 1024;

function row(p: Partial<ModChangeItem> & Pick<ModChangeItem, 'kind' | 'jar'>): ModChangeItem {
  return {
    modId: '',
    displayName: p.jar,
    version: 'Not reported',
    changeLabel: p.kind,
    ...p,
  };
}

test('base name drops the version tail', () => {
  assert.equal(jarBaseName('create-1.21.1-6.0.8.jar'), 'create');
  assert.equal(jarBaseName('Farmers_Delight-1.21.1-1.2.6.jar'), 'farmersdelight');
  assert.equal(jarBaseName('sodium.jar.disabled'), 'sodium');
});

test('chips count each kind, groups come in a fixed order', () => {
  const m = buildJarChanges([
    row({ kind: 'removed', jar: 'old.jar', modId: 'old', displayName: 'Old' }),
    row({ kind: 'added', jar: 'new.jar', modId: 'new', displayName: 'New' }),
    row({ kind: 'added', jar: 'new2.jar', modId: 'new2', displayName: 'New 2' }),
    row({ kind: 'changed', jar: 'a-2.jar', modId: 'a', displayName: 'A', version: '2', prevVersion: '1' }),
    row({ kind: 'drift', jar: 'd.jar', modId: 'd', displayName: 'D' }),
  ]);
  assert.deepEqual(m.chips.map((c) => c.label), ['1 updated', '+2 added', '1 removed', '1 changed in place']);
  assert.deepEqual(m.groups.map((g) => g.kind), ['updated', 'added', 'removed', 'drift']);
  assert.equal(m.total, 5);
});

test('an updated row shows old to new version and old to new size, file names kept for the fold', () => {
  const m = buildJarChanges([
    row({
      kind: 'changed', modId: 'sup', displayName: 'Supplementaries',
      jar: 'sup-3.1.10.jar', prevJar: 'sup-3.0.4.jar', version: '3.1.10', prevVersion: '3.0.4',
      size: Math.round(12.2 * MB), prevSize: Math.round(20.9 * MB), mtime: 1793211240,
    }),
  ]);
  const r = m.groups[0]!.rows[0]!;
  assert.equal(r.versionText, '3.0.4 to 3.1.10');
  assert.equal(r.sizeText, 'size 20.9 MB to 12.2 MB');
  assert.equal(r.mtime, 1793211240);
  assert.deepEqual(r.files, ['sup-3.0.4.jar', 'sup-3.1.10.jar']);
});

test('a removed and an added jar with the same base name become one updated row', () => {
  const m = buildJarChanges([
    row({ kind: 'removed', jar: 'create-1.21.1-6.0.8.jar', version: '6.0.8', size: 20 * MB, displayName: 'create-1.21.1-6.0.8.jar' }),
    row({ kind: 'added', jar: 'create-1.21.1-6.1.0.jar', version: '6.1.0', size: 21 * MB, displayName: 'create-1.21.1-6.1.0.jar' }),
    row({ kind: 'added', jar: 'sodium-0.6.jar', version: '0.6' }),
  ]);
  assert.deepEqual(m.chips.map((c) => c.label), ['1 updated', '+1 added']);
  const r = m.groups[0]!.rows[0]!;
  assert.equal(r.versionText, '6.0.8 to 6.1.0');
  assert.equal(r.sizeText, 'size 20.0 MB to 21.0 MB');
});

test('pairing by mod id wins, and unrelated jars stay separate', () => {
  const m = buildJarChanges([
    row({ kind: 'removed', jar: 'x-1.jar', modId: 'x', version: '1' }),
    row({ kind: 'added', jar: 'renamed-2.jar', modId: 'x', version: '2' }),
    row({ kind: 'removed', jar: 'gone-1.jar', modId: 'gone' }),
    row({ kind: 'added', jar: 'fresh-1.jar', modId: 'fresh' }),
  ]);
  assert.deepEqual(m.chips.map((c) => c.label), ['1 updated', '+1 added', '1 removed']);
});

test('same size on both sides shows one size, no changes gives an empty model', () => {
  const m = buildJarChanges([row({ kind: 'drift', jar: 'd.jar', size: 2 * MB, prevSize: 2 * MB })]);
  assert.equal(m.groups[0]!.rows[0]!.sizeText, 'size 2.0 MB');
  assert.equal(buildJarChanges([]).total, 0);
});

test('the mock inventory pairs its removed and added Chunky jars into one updated row', async () => {
  const { readFileSync } = await import('node:fs');
  const { buildModsWorkspace } = await import('../src/pages/mods/view');
  const read = (n: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${n}`, import.meta.url), 'utf8'));
  const ws = buildModsWorkspace({ ops: read('ops-cache.json') });
  const m = buildJarChanges(ws.changes);
  const chunky = m.groups.find((g) => g.kind === 'updated')!.rows.find((r) => r.name === 'Chunky')!;
  assert.equal(chunky.versionText, '1.4.34 to 1.4.40');
  assert.deepEqual(m.chips.map((c) => c.label), ['9 updated', '+3 added', '2 removed', '1 changed in place']);
  assert.equal(m.groups.find((g) => g.kind === 'added')!.rows.some((r) => r.name === 'Chunky'), false);
});

test('mod history filters by source and formats retention line', () => {
  const sample: ModHistoryEntry[] = [
    { id: '1', at: '2026-12-17T10:00:00Z', source: 'watchtower', action: 'batch_update', actor: 'wtadmin', summary: 'Updated 2 mods', undoable: true, items: [] },
    { id: '2', at: '2026-12-16T09:00:00Z', source: 'manual', action: 'disk_change', summary: 'Added Jei', undoable: false, items: [] },
  ];
  assert.deepEqual(modHistorySourceCounts(sample), { all: 2, watchtower: 1, manual: 1 });
  assert.deepEqual(filterModHistory(sample, 'watchtower').map((e) => e.id), ['1']);
  assert.deepEqual(filterModHistory(sample, 'manual').map((e) => e.id), ['2']);
  assert.equal(historyRetentionLine(90, 500), 'Kept for 90 days (up to 500 entries).');
  assert.equal(historyRetentionLine(0, 500), 'Kept until full (up to 500 entries).');
});

const TABLE_ITEMS: ModChangeItem[] = [
  row({ kind: 'removed', jar: 'create-1.21.1-6.0.8.jar', version: '6.0.8', size: 20 * MB, displayName: 'Create', modId: 'create', mtime: 100 }),
  row({ kind: 'added', jar: 'create-1.21.1-6.0.10.jar', version: '6.0.10', size: 21 * MB, displayName: 'Create', modId: 'create', mtime: 500 }),
  row({ kind: 'added', jar: 'zeta-1.0.jar', version: '1.0', size: 1 * MB, displayName: 'Zeta', modId: 'zeta', mtime: 300 }),
  row({ kind: 'removed', jar: 'old-2.0.jar', version: '2.0', size: 2 * MB, displayName: 'Old', modId: 'old', mtime: 200 }),
  row({ kind: 'drift', jar: 'd.jar', displayName: 'Drifty', modId: 'd', mtime: 400 }),
];

test('table: a removed and added pair stays one Updated row with from, to and both sizes', () => {
  const rows = buildJarChangeTable(TABLE_ITEMS);
  const create = rows.filter((r) => r.name === 'Create');
  assert.equal(create.length, 1);
  assert.equal(create[0]!.kind, 'updated');
  assert.equal(create[0]!.from, '6.0.8');
  assert.equal(create[0]!.to, '6.0.10');
  assert.equal(create[0]!.sizeFrom, 20 * MB);
  assert.equal(create[0]!.sizeTo, 21 * MB);
});

test('mod history table collapses identical versions and formats WatchTower vs manual rows', () => {
  const entries: ModHistoryEntry[] = [
    {
      id: 'h1',
      at: '2026-12-18T12:00:00Z',
      source: 'watchtower',
      actor: 'test',
      action: 'update',
      summary: 'Updated Jade',
      undoable: true,
      items: [
        {
          kind: 'updated',
          modId: 'jade',
          displayName: 'Jade',
          jar: 'Jade-15.11.0.jar',
          prevJar: 'Jade-15.10.5.jar',
          version: '15.11.0',
          prevVersion: '15.10.5',
          size: 700 * 1024,
          undoable: true,
        },
      ],
    },
    {
      id: 'h2',
      at: '2026-12-18T11:00:00Z',
      source: 'manual',
      action: 'disk_change',
      summary: '119 changed in place',
      undoable: false,
      items: [
        {
          kind: 'changed_in_place',
          modId: 'farmersdelight',
          displayName: "Farmer's Delight",
          jar: 'FarmersDelight-1.21.1-1.3.4.jar',
          version: '1.3.4',
          prevVersion: '1.3.4',
          size: 3 * MB,
          undoable: false,
        },
      ],
    },
    {
      id: 'h3',
      at: '2026-12-18T10:00:00Z',
      source: 'manual',
      action: 'note',
      summary: 'Empty item summary',
      undoable: false,
      items: [],
    },
  ];

  const all = buildModHistoryTable(entries, 'all');
  assert.equal(all.length, 3);
  assert.equal(all[0]!.sourceLabel, 'WatchTower · test');
  assert.equal(all[0]!.versionText, '15.10.5 → 15.11.0');
  assert.equal(all[0]!.jarText, 'Jade-15.10.5.jar → Jade-15.11.0.jar');
  assert.equal(all[0]!.undoable, true);

  assert.equal(all[1]!.sourceLabel, 'By hand');
  assert.equal(all[1]!.versionText, '1.3.4');
  assert.equal(all[1]!.jarText, 'FarmersDelight-1.21.1-1.3.4.jar');

  assert.equal(all[2]!.displayName, 'Empty item summary');
  assert.equal(buildModHistoryTable(entries, 'watchtower').length, 1);
  assert.equal(buildModHistoryTable(entries, 'manual').length, 2);
});


test('a command-line undo reads as WatchTower, Restored, not By hand', () => {
  const entries: ModHistoryEntry[] = [
    {
      id: 'u1',
      at: '2026-12-19T10:00:00Z',
      source: 'watchtower',
      action: 'undo',
      summary: 'Put back 1 mod (undo from the command line)',
      undoable: false,
      items: [
        {
          kind: 'restored',
          modId: 'jade',
          displayName: 'Jade',
          jar: 'Jade-15.10.5.jar',
          prevJar: 'Jade-15.11.0.jar',
          version: '15.10.5',
          prevVersion: '15.11.0',
          undoable: false,
        },
      ],
    },
  ];
  const rows = buildModHistoryTable(entries, 'all');
  assert.equal(rows[0]!.kindWord, 'Restored');
  assert.equal(rows[0]!.sourceLabel, 'WatchTower');
  assert.equal(buildModHistoryTable(entries, 'manual').length, 0);
});

test('table: filter added keeps only added rows, and an added row has no from', () => {
  const rows = buildJarChangeTable(TABLE_ITEMS, 'added');
  assert.deepEqual(rows.map((r) => r.name), ['Zeta']);
  assert.equal(rows[0]!.from, undefined);
  assert.equal(rows[0]!.to, '1.0');
  assert.deepEqual(buildJarChangeTable(TABLE_ITEMS, 'changed').map((r) => r.name), ['Drifty']);
  assert.deepEqual(buildJarChangeTable(TABLE_ITEMS, 'removed').map((r) => r.name), ['Old']);
  assert.equal(buildJarChangeTable(TABLE_ITEMS, 'removed')[0]!.to, undefined);
});

test('table: newest sorts by jar file time, name sorts A to Z', () => {
  assert.deepEqual(buildJarChangeTable(TABLE_ITEMS, 'all', 'newest').map((r) => r.name), ['Create', 'Drifty', 'Zeta', 'Old']);
  assert.deepEqual(buildJarChangeTable(TABLE_ITEMS, 'all', 'name').map((r) => r.name), ['Create', 'Drifty', 'Old', 'Zeta']);
});

test('change tags use colour: added good, updated amber, removed red, drift amber but muted', () => {
  assert.deepEqual(CHANGE_TONE, { added: 'good', updated: 'needs', removed: 'serious', drift: 'needs' });
  assert.equal(changeTagClass('drift'), 'jc-drift');
  assert.equal(changeTagClass('added'), undefined);
});

test('pending restart: a jar matches by base name, ignoring case', async () => {
  const { isPendingRestart, pendingRestartModIds } = await import('../src/pages/mods/pendingRestart');
  assert.equal(isPendingRestart('Create-6.0.9.jar', ['create-6.0.9.JAR']), true);
  assert.equal(isPendingRestart('mods/create-6.0.9.jar', ['create-6.0.9.jar']), true);
  assert.equal(isPendingRestart('create-6.0.8.jar', ['create-6.0.9.jar']), false);
  assert.equal(isPendingRestart('', ['a.jar']), false);
  assert.equal(isPendingRestart(undefined, ['a.jar']), false);
  assert.equal(isPendingRestart('a.jar', []), false);
  const ids = pendingRestartModIds(
    ['create-6.0.9.jar', 'hand.jar'],
    [{ modId: 'create', swappedInBasename: 'Create-6.0.9.jar' }],
    [{ id: 'hm', jarFile: 'hand.jar' }],
  );
  assert.deepEqual([...ids].sort(), ['create', 'hm']);
});

test('pending restart: history rows carry the jar the tag matches on', () => {
  const rows = buildModHistoryTable([
    {
      id: 'h1',
      at: '2026-12-20T10:00:00Z',
      source: 'watchtower',
      action: 'undo',
      summary: 'Restored',
      undoable: false,
      items: [
        { kind: 'restored', modId: 'create', displayName: 'Create', jar: 'create-6.0.8.jar', prevJar: 'create-6.0.9.jar', undoable: false },
      ],
    },
  ] as ModHistoryEntry[]);
  assert.equal(rows[0]?.item?.jar, 'create-6.0.8.jar');
});

test('pending restart: a pending member of a co-update group is tagged, others are not', async () => {
  const { isPendingUpdate } = await import('../src/pages/mods/pendingRestart');
  const members = [
    { modId: 'create', jarFile: 'create-6.0.8.jar' },
    { modId: 'flywheel', jarFile: 'flywheel-1.0.jar' },
  ];
  const pending = members.filter((m) => isPendingUpdate(m, [], new Set(['flywheel'])));
  assert.deepEqual(pending.map((m) => m.modId), ['flywheel']);
  assert.equal(isPendingUpdate(members[0]!, ['Create-6.0.8.jar']), true);
  assert.equal(isPendingUpdate(members[1]!, []), false);
});
