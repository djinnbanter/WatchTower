import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import type { WireModrinthStatus, WireModsMutateBackups, WireOpsCache } from '../src/api/wire.gen';
import {
  allReleasesUrl,
  buildBundledRows,
  buildConfigCard,
  configsHref,
  depRowsFromEdges,
  relationRowsFromEdges,
  buildHeader,
  buildStripe,
  buildVersionRows,
  detailSections,
  newestUpdatedFrom,
  problemCardFor,
} from '../src/pages/mods/detailView';
import { buildModDetail, buildModsWorkspace } from '../src/pages/mods/view';

const readJson = <T>(name: string): T =>
  JSON.parse(readFileSync(new URL(`../mock/routes/${name}`, import.meta.url), 'utf8')) as T;

const ws = buildModsWorkspace({
  ops: readJson<WireOpsCache>('ops-cache.json'),
  backups: readJson<WireModsMutateBackups>('mods-mutate-backups.json'),
  modrinthStatus: readJson<WireModrinthStatus>('modrinth-status.json'),
});

function detailOf(id: string) {
  const mod = ws.mods.find((m) => m.id === id)!;
  assert.ok(mod, id);
  return { mod, detail: buildModDetail({ mod, workspace: ws, factsMods: ws.mods }) };
}

test('header: side and version in words, three chips, update and toggle labels', () => {
  const { mod, detail } = detailOf('create');
  const h = buildHeader(mod, detail.about.update);
  assert.equal(h.chips.version, `Version ${mod.version}`);
  assert.equal(h.chips.side, 'Client and server');
  assert.equal(h.chips.state, 'Turned on');
  assert.match(h.subline, /players need it too/);
  assert.match(h.subline, new RegExp(`running ${mod.version.replace(/\./g, '\\.')}`));
  assert.match(h.updateLabel ?? '', /^Update to /);
  assert.equal(h.toggleLabel, 'Turn off');
});

test('header: no update means no Update button; a turned-off mod offers Turn on', () => {
  const { mod } = detailOf('create_connected');
  const h = buildHeader({ ...mod, disabled: true }, undefined);
  assert.equal(h.updateLabel, null);
  assert.equal(h.toggleLabel, 'Turn on');
  assert.equal(h.chips.state, 'Turned off');
});

test('each fact once: version and side are not in About facts; id and jar sit under Details', () => {
  const { mod, detail } = detailOf('create');
  const labels = detail.about.facts.map((f) => f.label);
  assert.ok(!labels.includes('Version'));
  assert.ok(!labels.includes('Side'));
  assert.ok(!labels.includes('State'));
  assert.deepEqual(detail.about.details.map((d) => d.label), ['Mod id', 'Jar']);
  assert.equal(detail.about.details[0]!.value, mod.id);
});

test('Source shows only when Modrinth does not know the jar', () => {
  const known = detailOf('create').detail.about.facts.map((f) => f.label);
  assert.ok(!known.includes('Source'));
  const unknown = ws.mods.find((m) => !m.isOnModrinth)!;
  const d = buildModDetail({ mod: unknown, workspace: ws, factsMods: ws.mods });
  assert.ok(d.about.facts.some((f) => f.label === 'Source'));
});

test('bundled inside shows as a fact when the mod is also nested in another', () => {
  const { detail } = detailOf('flywheel');
  assert.deepEqual(detail.about.facts.find((f) => f.label === 'Bundled inside'), { label: 'Bundled inside', value: 'Create' });
  assert.ok(!detailOf('create').detail.about.facts.some((f) => f.label === 'Bundled inside'));
});

test('Create Aeronautics carries its six bundled jars', () => {
  const { detail } = detailOf('aeronautics_bundled');
  assert.deepEqual(
    detail.about.nestedJars.map((n) => n.id),
    ['aeronautics', 'offroad', 'simulated', 'sablecompanion', 'veil', 'xaerolib'],
  );
});

test('stripe: only what applies, in the order problem, update, world risk', () => {
  const { mod, detail } = detailOf('create');
  const s = buildStripe(mod, detail, null);
  assert.deepEqual(s.map((i) => i.kind), mod.hasProblem ? ['problem', 'update', 'world'] : ['update', 'world']);
  const update = s.find((i) => i.kind === 'update');
  assert.ok(update && update.kind === 'update');
  assert.equal(update.versionLine, `${mod.version} to ${detail.about.update!.latestCompatible}`);
  const world = s.find((i) => i.kind === 'world');
  assert.ok(world && world.kind === 'world' && world.reasons.length > 0);
});

test('stripe is empty for a mod with no problem, update or world risk', () => {
  const quiet = ws.mods.find((m) => !m.hasProblem && !m.hasUpdate && !m.worldRisk)!;
  const d = buildModDetail({ mod: quiet, workspace: ws, factsMods: ws.mods });
  assert.deepEqual(buildStripe(quiet, d, null), []);
});

test('stripe problem item reads the explainer card', () => {
  const { mod, detail } = detailOf('create');
  const card = {
    modId: 'create', verdict: 'tell_author', verdictLabel: 'Tell the mod author',
    reasonTitle: 'Broken recipe', reason: 'One recipe fails to load.',
  } as Parameters<typeof buildStripe>[2];
  const p = buildStripe(mod, detail, card)[0]!;
  assert.ok(p.kind === 'problem');
  assert.equal(p.tone, 'needs');
  assert.equal(p.label, 'Tell the mod author');
  assert.equal(p.text, 'One recipe fails to load.');
});

test('problemCardFor finds a mod on the Problems board', () => {
  const any = [...ws.problemsBoard.needs, ...ws.problemsBoard.look, ...ws.problemsBoard.safe][0];
  if (any) assert.equal(problemCardFor(ws, any.modId)?.modId, any.modId);
  assert.equal(problemCardFor(ws, 'no_such_mod'), null);
});

const V = (n: string, date: string, changelog = '') => ({ id: 'v-' + n, version_number: n, version_type: 'release', date_published: date, changelog });
const CREATE_VERSIONS = [
  V('6.0.11', '2026-12-10T10:00:00Z', '#### Fixes\n- Fixed belts\n- Fixed funnels\n- Third'),
  V('6.0.10', '2026-12-01T10:00:00Z'),
  V('6.0.9', '2026-11-20T10:00:00Z'),
  V('6.0.8', '2026-11-10T10:00:00Z', '- Old fix'),
  V('6.0.0', '2026-09-04T10:00:00Z'),
];

test('version rows: every version newest first, with newer, running and updated from marked', () => {
  const rows = buildVersionRows(CREATE_VERSIONS, '6.0.10', '6.0.8');
  assert.deepEqual(rows.map((r) => [r.version, r.kind]), [['6.0.11', 'newer'], ['6.0.10', 'running'], ['6.0.9', 'older'], ['6.0.8', 'from'], ['6.0.0', 'older']]);
  assert.deepEqual(rows[0]!.notes, ['Fixes', '• Fixed belts']);
  assert.deepEqual(rows.map((r) => r.canPick), [true, false, false, true, false]);
  assert.equal(rows[0]!.id, 'v-6.0.11');
  assert.match(rows[0]!.date, /2026/);
});

test('version rows: without an updated-from version there is no updated-from row', () => {
  const rows = buildVersionRows(CREATE_VERSIONS, '6.0.10');
  assert.deepEqual(rows.map((r) => r.kind), ['newer', 'running', 'older', 'older', 'older']);
});

test('version rows: every release is listed, newest first, and the later ones are marked newer', () => {
  const rows = buildVersionRows(CREATE_VERSIONS, '6.0.8');
  assert.deepEqual(rows.map((r) => r.version), ['6.0.11', '6.0.10', '6.0.9', '6.0.8', '6.0.0']);
  assert.deepEqual(rows.filter((r) => r.isNewer).map((r) => r.version), ['6.0.11', '6.0.10', '6.0.9']);
});

test('version rows: running version not on Modrinth marks the newest compatible release as newer', () => {
  const rows = buildVersionRows(CREATE_VERSIONS, 'custom-build');
  assert.deepEqual(rows.filter((r) => r.isNewer).map((r) => r.version), ['6.0.11']);
  assert.equal(rows.some((r) => r.isRunning), false);
});

test('version rows: dotted compare finds newer releases when running is not listed', () => {
  const rows = buildVersionRows(CREATE_VERSIONS, '6.0.9.1');
  assert.deepEqual(rows.filter((r) => r.isNewer).map((r) => r.version), ['6.0.11', '6.0.10']);
});

test('version rows: an updated-from version that is not listed has no switch button', () => {
  const rows = buildVersionRows(CREATE_VERSIONS, '6.0.10', '5.1.2');
  const from = rows.find((r) => r.kind === 'from')!;
  assert.equal(from.version, '5.1.2');
  assert.equal(from.canPick, false);
});

test('updatedFrom comes from the newest history entry that has a previous version', () => {
  const items = [
    { id: 'a', kind: 'swap', when: '2026-10-30T09:40:00Z', text: '', fromVersion: '5.1.2', toVersion: '6.0.0' },
    { id: 'b', kind: 'changed', when: '2026-12-02T09:40:00Z', text: '', fromVersion: '6.0.8', toVersion: '6.0.10' },
    { id: 'c', kind: 'added', when: '2026-12-05T09:40:00Z', text: '' },
  ];
  assert.equal(newestUpdatedFrom(items), '6.0.8');
  assert.equal(newestUpdatedFrom([]), undefined);
});

test('detail sections order: about, dependencies, history left; versions, bundled, configs right', () => {
  const withConfigs = buildModDetail({
    mod: ws.mods.find((m) => m.id === 'create')!,
    workspace: ws,
    factsMods: ws.mods,
    configs: [{ path: 'config/create-common.toml', size: 420, mtime: 0, has_backup: false, secret_hint: false }],
  });
  assert.deepEqual(detailSections(withConfigs), { left: ['about', 'dependencies', 'history'], right: ['versions', 'bundled', 'configs'] });
  const small = ws.mods.find((m) => m.nestedJars.length === 0)!;
  const d = buildModDetail({ mod: small, workspace: ws, factsMods: ws.mods });
  assert.ok(!detailSections(d).right.includes('bundled'));
});

test('config card: count, three names, backup line only when none has a backup', () => {
  const f = (name: string, has_backup = false) => ({ path: 'config/' + name, size: 10, mtime: 0, has_backup, secret_hint: false });
  const card = buildConfigCard([f('create-client.toml'), f('create-common.toml'), f('create-server.toml'), f('create/extra.toml')]);
  assert.equal(card.total, 4);
  assert.deepEqual(card.files.map((x) => x.name), ['create-client.toml', 'create-common.toml', 'create-server.toml']);
  assert.equal(card.backupLine, 'No backups yet. WatchTower makes one before you save.');
  assert.equal(buildConfigCard([f('a.toml', true), f('b.toml')]).backupLine, null);
  assert.equal(buildConfigCard([]).backupLine, null);
});

test('configs link carries the mod id', () => {
  assert.equal(configsHref('create'), '?tab=mods&view=configs&mod=create');
});

test('bundled rows keep the jar path in the title and not in the row text', () => {
  const rows = buildBundledRows([{ id: 'flywheel', displayName: 'Flywheel', version: '1.0.1', nestedPath: 'META-INF/jarjar/flywheel-1.0.1.jar' }]);
  assert.deepEqual(rows[0], { id: 'flywheel', name: 'Flywheel', version: '1.0.1', title: 'flywheel · META-INF/jarjar/flywheel-1.0.1.jar' });
});

test('dependency rows skip the pack, mark a missing needed mod, leave bundled ones plain', () => {
  const edge = (modId: string, installed: boolean, mandatory = true) => ({ modId, displayName: modId, mandatory, installed });
  const needs = depRowsFromEdges([edge('neoforge', true), edge('flywheel', true), edge('ponder', false), edge('inner', false)], { side: 'needs', bundledIds: ['inner'] });
  assert.deepEqual(needs.map((r) => [r.id, r.state]), [['flywheel', undefined], ['ponder', 'missing'], ['inner', undefined]]);
  const by = depRowsFromEdges([edge('x', false, false)], { side: 'neededBy' });
  assert.deepEqual(by, [{ id: 'x', name: 'x', required: false }]);
});

test('incompatible and discouraged deps never produce a Not installed row in Needs and split cleanly', () => {
  const edges = [
    { modId: 'flywheel', displayName: 'Flywheel', type: 'required', mandatory: true, installed: true },
    { modId: 'palladium', displayName: 'palladium', type: 'incompatible', mandatory: false, installed: false },
    { modId: 'radium', displayName: 'radium', type: 'incompatible', mandatory: false, installed: false },
    { modId: 'optifine', displayName: 'OptiFine', type: 'discouraged', mandatory: false, installed: true },
  ];
  const needs = depRowsFromEdges(edges, { side: 'needs' });
  assert.deepEqual(needs.map((r) => r.id), ['flywheel']);
  assert.equal(needs.some((r) => r.state === 'missing'), false);

  const incompatible = relationRowsFromEdges(edges, 'incompatible');
  assert.deepEqual(incompatible.map((r) => [r.id, r.installed]), [['palladium', false], ['radium', false]]);

  const discouraged = relationRowsFromEdges(edges, 'discouraged');
  assert.deepEqual(discouraged.map((r) => [r.id, r.installed]), [['optifine', true]]);
});

test('all releases link goes to the Modrinth versions page', () => {
  assert.equal(allReleasesUrl('https://modrinth.com/mod/create'), 'https://modrinth.com/mod/create/versions');
  assert.equal(allReleasesUrl('https://modrinth.com/mod/create/version/6.0.1'), 'https://modrinth.com/mod/create/versions');
  assert.equal(allReleasesUrl('https://example.org/x'), 'https://example.org/x');
});

test('dependency rows carry a logo only for installed mods with an icon url', () => {
  const edge = (modId: string, installed: boolean) => ({ modId, displayName: modId, mandatory: true, installed });
  const iconUrls = new Map([
    ['flywheel', 'https://cdn.modrinth.com/data/f/icon.png'],
    ['ponder', 'https://cdn.modrinth.com/data/p/icon.png'],
  ]);
  const rows = depRowsFromEdges([edge('flywheel', true), edge('registrate', true), edge('ponder', false)], { side: 'needs', iconUrls });
  assert.deepEqual(rows.map((r) => [r.id, r.iconUrl]), [
    ['flywheel', 'https://cdn.modrinth.com/data/f/icon.png'],
    ['registrate', undefined],
    ['ponder', undefined],
  ]);
  const off = depRowsFromEdges([edge('flywheel', true)], { side: 'needs' });
  assert.equal(off[0].iconUrl, undefined);
});
