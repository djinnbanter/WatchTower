import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { ApiError } from '../src/api/client';
import type {
  WireModrinthStatus,
  WireModsMutateBackups,
  WireOpsCache,
} from '../src/api/wire.gen';
import type { ModsFilterId, ModsSortId } from '../src/app/pages';
import type { AuthSession } from '../src/auth/types';
import type {
  ModForensicsClassResult,
  ModForensicsConfigHealth,
  ModForensicsCorruptResult,
  ModForensicsPackageResult,
  ModMutateStatus,
  ModTreeResponse,
  ModsConfigListFile,
} from '../src/pages/mods/modsTypes';
import {
  FORM_REFUSAL_SENTENCE,
  UNDO_CONFIRM_SENTENCE,
  applyTomlValues,
  coerceFields,
  configErrorMessage,
  configPathMatchesMod,
  fieldsEqual,
  fieldsToRaw,
  filterConfigPathsForMod,
  flattenLeaves,
  guessModIdFromConfigPath,
  isFormRefused,
  numberFromText,
  numberTextValid,
  parseTomlForm,
  setFieldValueByPath,
  tryEnterForm,
  undoClick,
  undoFlow,
} from '../src/pages/mods/tomlForm';
import {
  NO_RIGHT_TITLE,
  VIEW_ONLY_TITLE,
  batchFingerprintsFor,
  buildModDetail,
  buildModsWorkspace,
  filterAndSortMods,
  modCapabilities,
  modMutationError,
  parseWorldRiskError,
  primaryFileSha512,
  readUpdateDependents,
  swapFingerprintFor,
  undoAllowed,
  versionIdFromUpdateRow,
} from '../src/pages/mods/view';

const readJson = <T>(name: string): T =>
  JSON.parse(readFileSync(new URL(`../mock/routes/${name}`, import.meta.url), 'utf8')) as T;

const opsCache = readJson<WireOpsCache>('ops-cache.json');
const modrinthStatus = readJson<WireModrinthStatus>('modrinth-status.json');
const mutateBackups = readJson<WireModsMutateBackups>('mods-mutate-backups.json');
const ellaSession = readJson<AuthSession>('auth-session.json');

const samSession: AuthSession = {
  ...ellaSession,
  username: 'sam_ops',
  role: 'admin',
  can_write: true,
  can_manage_accounts: false,
  can_mutate_mods: false,
  can_disable_mods: false,
  can_edit_configs: false,
  can_review_crashes: true,
  can_compose_support: true,
  capabilities: ['crashes.review', 'support.compose'],
};

const marloweSession: AuthSession = {
  ...ellaSession,
  username: 'marlowe',
  role: 'viewer',
  can_write: false,
  can_manage_accounts: false,
  can_mutate_mods: false,
  can_disable_mods: false,
  can_edit_configs: false,
  can_review_crashes: false,
  can_compose_support: false,
  capabilities: [],
};

function assertNoEmOrEnDash(value: unknown, label: string): void {
  const text = JSON.stringify(value);
  assert.ok(!/[\u2013\u2014]/.test(text), `${label} contains em or en dash`);
  assert.ok(!text.includes('NaN'), `${label} contains NaN`);
}

test('modCapabilities resolves owner, admin without grants, admin with grants, viewer, and signed-out', () => {
  const owner = modCapabilities(ellaSession);
  assert.deepEqual(owner, {
    canWrite: true,
    canMutate: true,
    canDisable: true,
    canConfig: true,
    mutateBlockedTitle: undefined,
    disableBlockedTitle: undefined,
    configBlockedTitle: undefined,
    writeBlockedTitle: undefined,
  });

  const admin = modCapabilities(samSession);
  assert.equal(admin.canWrite, true);
  assert.equal(admin.canMutate, false);
  assert.equal(admin.canDisable, false);
  assert.equal(admin.canConfig, false);
  assert.equal(admin.writeBlockedTitle, undefined);
  assert.equal(admin.mutateBlockedTitle, NO_RIGHT_TITLE);
  assert.equal(admin.disableBlockedTitle, NO_RIGHT_TITLE);
  assert.equal(admin.configBlockedTitle, NO_RIGHT_TITLE);

  const grantedAdmin = modCapabilities({
    ...samSession,
    can_mutate_mods: true,
    can_edit_configs: undefined,
    capabilities: ['mods.mutate', 'mods.config'],
  });
  assert.equal(grantedAdmin.canMutate, true);
  assert.equal(grantedAdmin.canDisable, false);
  assert.equal(grantedAdmin.canConfig, true);
  assert.equal(grantedAdmin.disableBlockedTitle, NO_RIGHT_TITLE);

  const viewer = modCapabilities(marloweSession);
  assert.equal(viewer.canWrite, false);
  assert.equal(viewer.canMutate, false);
  assert.equal(viewer.canDisable, false);
  assert.equal(viewer.canConfig, false);
  assert.equal(viewer.writeBlockedTitle, VIEW_ONLY_TITLE);
  assert.equal(viewer.mutateBlockedTitle, VIEW_ONLY_TITLE);
  assert.equal(viewer.disableBlockedTitle, VIEW_ONLY_TITLE);
  assert.equal(viewer.configBlockedTitle, VIEW_ONLY_TITLE);

  const signedOut = modCapabilities(undefined);
  assert.equal(signedOut.canWrite, false);
  assert.equal(signedOut.mutateBlockedTitle, VIEW_ONLY_TITLE);
});

test('undoAllowed requires canMutate for non-quarantine and both canMutate + canDisable for quarantine', () => {
  const owner = modCapabilities(ellaSession);
  const adminMutateOnly = modCapabilities({ ...samSession, can_mutate_mods: true });
  const adminDisableOnly = modCapabilities({ ...samSession, can_disable_mods: true });
  const viewer = modCapabilities(marloweSession);

  assert.equal(undoAllowed(owner, 'swap'), true);
  assert.equal(undoAllowed(owner, 'quarantine'), true);
  assert.equal(undoAllowed(adminMutateOnly, 'swap'), true);
  assert.equal(undoAllowed(adminMutateOnly, 'install'), true);
  assert.equal(undoAllowed(adminMutateOnly, undefined), true);
  assert.equal(undoAllowed(adminMutateOnly, 'quarantine'), false);
  assert.equal(undoAllowed(adminDisableOnly, 'quarantine'), false);
  assert.equal(undoAllowed(adminDisableOnly, 'swap'), false);
  assert.equal(undoAllowed(viewer, 'swap'), false);
  assert.equal(undoAllowed(viewer, 'quarantine'), false);
});

test('buildModsWorkspace and filterAndSortMods count 147 mods, filter/sort cleanly, exclude client_on_server, and omit author/size', () => {
  const mutateStatus: ModMutateStatus = {
    busy: false,
    needs_restart: true,
    needs_restart_detail: { active: true, jars: ['supplementaries-1.21-3.1.10.jar'] },
    live_server: true,
  };
  const configHealth: ModForensicsConfigHealth = {
    scanned_at: '2026-10-31T21:45:00Z',
    refreshing: false,
    issues: [
      {
        mod_id: 'farmersdelight',
        path: 'config/farmersdelight-common.toml',
        reason: 'Optional compatibility recipe references missing item tag',
        severity: 'info',
      },
    ],
  };

  const ws = buildModsWorkspace({
    ops: opsCache,
    backups: mutateBackups,
    modrinthStatus,
    mutateStatus,
    configHealth,
  });

  assert.equal(ws.mods.length, 147);
  assert.equal(ws.filterCounts.all, 147);
  assert.equal(ws.filterCounts.updates, 10);
  assert.equal(ws.filterCounts.off, 1);
  assert.equal(ws.filterCounts.server, 36);
  assert.equal(ws.filterCounts.client, 12);
  assert.equal(ws.filterCounts.unknown, 5);
  assert.ok(ws.filterCounts.problems >= 3);
  assert.match(ws.packLine, /147/);
  assert.match(ws.packLine, /21\.1\.233/);
  assert.match(ws.packLine, /1\.21\.1/);
  assert.equal(ws.needsRestart, true);
  assert.deepEqual(ws.restartJars, ['supplementaries-1.21-3.1.10.jar']);

  // client_on_server recommendation must be excluded from problems
  assert.ok(!ws.problems.some((p) => p.category === 'client_on_server'));
  assert.ok(ws.problems.some((p) => p.modId === 'jei' && p.category === 'duplicate_jar'));
  assert.ok(ws.problems.some((p) => p.modId === 'farmersdelight' && p.source === 'config_health'));
  assert.ok(ws.logErrors.some((e) => e.modId === 'create' && e.sampleLines.length >= 2));
  assert.ok(ws.logErrors.some((e) => e.modId === 'farmersdelight' && e.dataFiles.length >= 1));

  // Updates story check
  assert.equal(ws.updates.length, 11);
  assert.equal(ws.updates.find((u) => u.modId === 'blueprint')?.dependents[0]?.inRange, 'yes');
  assert.equal(ws.updates.find((u) => u.modId === 'create')?.band, 'breaking');
  assert.equal(ws.updates.find((u) => u.modId === 'flywheel')?.band, 'caution');
  assert.equal(ws.updates.find((u) => u.modId === 'jei')?.band, 'safe');
  assert.equal(ws.updates.find((u) => u.modId === 'distanthorizons')?.band, 'unknown');
  assert.equal(ws.updates.some((u) => u.modId === 'farmersdelight'), false);
  assert.ok(ws.updateBriefing?.lead);

  // Backups & inventory changes
  assert.equal(ws.backups.length, 3);
  assert.equal(ws.changes.length, 16);
  assert.equal(ws.hasChanges, true);

  // Filters
  const filters: ModsFilterId[] = ['all', 'problems', 'updates', 'off', 'server', 'client', 'unknown'];
  for (const f of filters) {
    const res = filterAndSortMods(ws.mods, { query: '', filter: f, sort: 'name' });
    assert.equal(res.length, ws.filterCounts[f], `filter ${f} count mismatch`);
  }

  // Search by id, displayName, and jarFile
  assert.ok(filterAndSortMods(ws.mods, { query: 'LNytGkhc', filter: 'all', sort: 'name' }).length === 0);
  assert.ok(filterAndSortMods(ws.mods, { query: 'farmersdelight', filter: 'all', sort: 'name' }).some((m) => m.id === 'farmersdelight'));
  assert.ok(filterAndSortMods(ws.mods, { query: '19.21.0.243', filter: 'all', sort: 'name' }).some((m) => m.id === 'jei'));

  // Sorts: name, side, problems, updates
  const sorts: ModsSortId[] = ['name', 'side', 'problems', 'updates'];
  for (const s of sorts) {
    const res = filterAndSortMods(ws.mods, { query: '', filter: 'all', sort: s });
    assert.equal(res.length, 147);
  }
  const byUpdates = filterAndSortMods(ws.mods, { query: '', filter: 'all', sort: 'updates' });
  assert.equal(byUpdates[0]?.hasUpdate, true);
  const byProblems = filterAndSortMods(ws.mods, { query: '', filter: 'all', sort: 'problems' });
  assert.equal(byProblems[0]?.hasProblem, true);
  const bySide = filterAndSortMods(ws.mods, { query: '', filter: 'all', sort: 'side' });
  assert.equal(bySide[0]?.sideBucket, 'server');

  // Never read or expose author, mb, jar_size, file_size, size_bytes even if present on raw objects
  const polluted = structuredClone(opsCache) as unknown as { running_mods: { mods: Array<Record<string, unknown>> } };
  const firstMod = polluted.running_mods.mods[0]!;
  firstMod.author = 'InventedAuthor';
  firstMod.jar_size = 123456;
  firstMod.file_size = 654321;
  firstMod.size_bytes = 999999;
  firstMod.mb = 42;
  const pollutedWs = buildModsWorkspace({ ops: polluted as unknown as WireOpsCache });
  const serialized = JSON.stringify(pollutedWs.mods[0]);
  assert.ok(!serialized.includes('InventedAuthor'));
  assert.ok(!serialized.includes('size_bytes'));
  assert.ok(!serialized.includes('jar_size'));
  assert.ok(!serialized.includes('file_size'));

  assertNoEmOrEnDash(ws, 'workspace');
});

test('buildModDetail maps nestedJars, worldRisk, DependencyTree (tree + fallback), configs, and merged history', () => {
  const ws = buildModsWorkspace({
    ops: opsCache,
    backups: mutateBackups,
    modrinthStatus,
  });
  const configs: ModsConfigListFile[] = [
    { path: 'config/create-common.toml', size: 420, mtime: 1793400000, has_backup: false, secret_hint: false },
    { path: 'config/jei-server.toml', size: 220, mtime: 1793000000, has_backup: false, secret_hint: false },
    { path: 'config/farmersdelight-common.toml', size: 310, mtime: 1793218000, has_backup: true, secret_hint: false },
  ];

  const createMod = ws.mods.find((m) => m.id === 'create')!;
  const treeResp: ModTreeResponse = {
    mod_id: 'create',
    source: 'facts',
    side_score: 'both',
    dependencies: [
      { mod_id: 'flywheel', mandatory: true, display_name: 'Flywheel', version: '1.0.1', children: [] },
      { mod_id: 'neoforge', mandatory: true, display_name: 'NeoForge', version: '21.1.233', children: [] },
    ],
    dependents: [
      { mod_id: 'create_connected', mandatory: true, display_name: 'Create: Connected', version: '1.2.2-mc1.21.1', children: [] },
    ],
  };

  const createDetail = buildModDetail({
    mod: createMod,
    workspace: ws,
    tree: treeResp,
    factsMods: ws.mods,
    backups: mutateBackups,
    configs,
  });

  // The Create mock bundles three jars (Flywheel, Registrate, Ponder) so the Bundled inside card has real rows.
  assert.equal(createDetail.about.nestedJars.length, 3);
  assert.equal(createDetail.about.nestedJars[0]?.id, 'flywheel');
  assert.equal(createDetail.about.worldRisk?.high, true);
  assert.ok(createDetail.about.worldRisk?.reasons.includes('world_dimension_folders:create'));
  assert.equal(createDetail.about.update?.band, 'breaking');
  assert.ok(!createDetail.about.facts.some((f) => /size|author/i.test(f.label)));
  assert.equal(createDetail.dependencyTree.source, 'tree');
  assert.equal(createDetail.dependencyTree.needs.length, 2);
  assert.equal(createDetail.dependencyTree.usedBy.length, 1);
  assert.equal(createDetail.dependencyTree.usedBy[0]?.modId, 'create_connected');
  assert.deepEqual(
    createDetail.matchingConfigs.map((c) => c.path),
    ['config/create-common.toml'],
  );

  // Fallback when /api/mods/tree returns 404 scanning_pending (tree is undefined)
  const fallbackDetail = buildModDetail({
    mod: createMod,
    workspace: ws,
    tree: undefined,
    factsMods: ws.mods,
    backups: mutateBackups,
    configs,
  });
  assert.equal(fallbackDetail.dependencyTree.source, 'facts');
  assert.ok(fallbackDetail.dependencyTree.needs.some((n) => n.modId === 'flywheel'));
  assert.ok(fallbackDetail.dependencyTree.usedBy.some((u) => u.modId === 'create_connected'));

  // History merges WatchTower backups and mods_inventory.diff for supplementaries
  const suppMod = ws.mods.find((m) => m.id === 'supplementaries')!;
  const suppDetail = buildModDetail({
    mod: suppMod,
    workspace: ws,
    factsMods: ws.mods,
    backups: mutateBackups,
    configs,
  });
  assert.ok(suppDetail.history.length >= 2);
  assert.ok(suppDetail.history.some((h) => h.backup?.backupId === 'bak_20261028_supp'));
  assert.ok(suppDetail.history.some((h) => h.kind === 'changed'));
  assertNoEmOrEnDash(createDetail, 'createDetail');
  assertNoEmOrEnDash(suppDetail, 'suppDetail');
});

test('buildModDetail handles Java root-object ModTreeResponse and install/undo history labels', () => {
  const ws = buildModsWorkspace({
    ops: opsCache,
    backups: mutateBackups,
    modrinthStatus,
  });
  const createMod = ws.mods.find((m) => m.id === 'create')!;
  const javaRootTree: ModTreeResponse = {
    mod_id: 'create',
    source: 'facts',
    side_score: 'both',
    dependencies: {
      mod_id: 'create',
      mandatory: true,
      display_name: 'Create',
      children: [
        { mod_id: 'flywheel', mandatory: true, display_name: 'Flywheel', version: '1.0.1', children: [] },
        { mod_id: 'neoforge', mandatory: true, display_name: 'NeoForge', version: '21.1.233', children: [] },
      ],
    },
    dependents: {
      mod_id: 'create',
      mandatory: false,
      display_name: 'Create',
      children: [
        { mod_id: 'create_connected', mandatory: true, display_name: 'Create: Connected', version: '1.2.2-mc1.21.1', children: [] },
      ],
    },
  };

  const backupsWithInstallAndUndo: WireModsMutateBackups = {
    backups: [
      {
        backup_id: 'bak_install_1',
        mod_id: 'create',
        jar_basename: 'create-1.21.1-6.0.10.jar',
        created_at: '2026-10-30T10:00:00Z',
        from_version: '',
        to_version: '6.0.10',
        actor_name: 'ella',
        kind: 'install',
      },
      {
        backup_id: 'bak_undo_1',
        mod_id: 'create',
        jar_basename: 'create-1.21.1-6.0.10.jar',
        created_at: '2026-10-31T10:00:00Z',
        from_version: '6.0.11',
        to_version: '6.0.10',
        actor_name: 'ella',
        kind: 'undo',
      },
    ],
  };

  const detail = buildModDetail({
    mod: createMod,
    workspace: ws,
    tree: javaRootTree,
    factsMods: ws.mods,
    backups: backupsWithInstallAndUndo,
  });

  assert.equal(detail.dependencyTree.source, 'tree');
  assert.deepEqual(
    detail.dependencyTree.needs.map((n) => n.modId),
    ['flywheel', 'neoforge'],
  );
  assert.deepEqual(
    detail.dependencyTree.usedBy.map((u) => u.modId),
    ['create_connected'],
  );

  const installRow = detail.history.find((h) => h.backup?.backupId === 'bak_install_1');
  assert.ok(installRow);
  assert.match(installRow.text, /^Installed 6\.0\.10/);

  const undoRow = detail.history.find((h) => h.backup?.backupId === 'bak_undo_1');
  assert.ok(undoRow);
  assert.match(undoRow.text, /^Undid change to 6\.0\.10/);
  assertNoEmOrEnDash(detail, 'javaRootTreeDetail');

  // Verify Java Forensics shapes typecheck cleanly alongside mock fields
  const classRes: ModForensicsClassResult = {
    matches: [{ mod_id: 'create', jar: 'create-1.21.1-6.0.10.jar', inner_path: 'META-INF/jarjar/flywheel.jar', source: 'jar_index' }],
  };
  const pkgRes: ModForensicsPackageResult = {
    package: 'com.simibubi.create',
    mode: 'prefix',
    matches: [{ mod_id: 'create', jar: 'create-1.21.1-6.0.10.jar', match_count: 14, package_path: 'com/simibubi/create' }],
  };
  const corruptRes: ModForensicsCorruptResult = {
    corrupt_count: 1,
    corrupt: [{ path: 'mods/broken.jar', reason: 'zip_error', detail: 'EOF', mod_id: 'broken', source: 'scan' }],
  };
  assert.equal(classRes.matches[0]?.inner_path, 'META-INF/jarjar/flywheel.jar');
  assert.equal(pkgRes.matches[0]?.match_count, 14);
  assert.equal(corruptRes.corrupt[0]?.detail, 'EOF');
});

test('parseWorldRiskError, modMutationError, and fingerprint helpers handle server errors and payloads', () => {
  const wrErr = new ApiError(
    400,
    '/api/mods/disable',
    JSON.stringify({
      error: 'world_risk_confirm_required',
      message: 'Review world risk before disabling.',
      world_risk: {
        high: true,
        level: 'high',
        reasons: ['world_dimension_folders:create', 'declares_dimension_data:create:brass_works'],
      },
    }),
    'world_risk_confirm_required',
  );
  const parsedWr = parseWorldRiskError(wrErr);
  assert.equal(parsedWr.isWorldRisk, true);
  assert.deepEqual(parsedWr.reasons, ['world_dimension_folders:create', 'declares_dimension_data:create:brass_works']);

  const featureOff = modMutationError(
    new ApiError(403, '/api/mods/mutate/swap', JSON.stringify({ error: 'feature_disabled' }), 'feature_disabled'),
  );
  assert.equal(featureOff.isFeatureDisabled, true);
  assert.equal(featureOff.isDisableDisabled, false);
  assert.equal(featureOff.sourcesHref, '?tab=settings&panel=internet');

  const disableOff = modMutationError(
    new ApiError(403, '/api/mods/disable', JSON.stringify({ error: 'mod_disable_disabled' }), 'mod_disable_disabled'),
  );
  assert.equal(disableOff.isDisableDisabled, true);
  assert.equal(disableOff.sourcesHref, '?tab=settings&panel=internet');

  const busy = modMutationError(
    new ApiError(409, '/api/mods/mutate/batch', JSON.stringify({ error: 'mutate_busy' }), 'mutate_busy'),
  );
  assert.equal(busy.isBusy, true);

  const mismatch = modMutationError(
    new ApiError(409, '/api/mods/mutate/swap', JSON.stringify({ error: 'impact_fingerprint_mismatch' }), 'impact_fingerprint_mismatch'),
  );
  assert.equal(mismatch.isFingerprintMismatch, true);

  const updateRow = {
    mod_id: 'create',
    modrinth_compatible_version_id: 'create-6.0.11',
    impact_fingerprint: 'ifp_create_6011',
  };
  assert.equal(versionIdFromUpdateRow(updateRow), 'create-6.0.11');
  assert.equal(
    swapFingerprintFor(updateRow, [{ id: 'create-6.0.10', impact_fingerprint: 'ifp_create_6010' }], 'create-6.0.11'),
    'ifp_create_6011',
  );
  assert.equal(
    swapFingerprintFor(updateRow, [{ id: 'create-6.0.10', impact_fingerprint: 'ifp_create_6010' }], 'create-6.0.10'),
    'ifp_create_6010',
  );
  assert.deepEqual(
    batchFingerprintsFor(
      [{ mod_id: 'create', modrinth_version_id: 'create-6.0.11' }],
      [updateRow],
    ),
    [{ mod_id: 'create', version_id: 'create-6.0.11', fingerprint: 'ifp_create_6011' }],
  );
  assert.equal(
    primaryFileSha512({
      id: 'v1',
      version_number: '1.0',
      files: [
        { primary: false, hashes: { sha512: 'aaa' } },
        { primary: true, hashes: { sha512: 'bbb' } },
      ],
    }),
    'bbb',
  );
});

test('tomlForm round-trips comments, detects refusals, converts fieldsToRaw, and matches config paths', () => {
  const sample = [
    '# Create common server settings',
    '[kinetics]',
    '# Default: 2048',
    'maxBlocksMoved = 2048 # inline note',
    'allowChunkLoading = false',
    'stressScale = 1.0',
    '',
  ].join('\n');

  const parsed = parseTomlForm(sample);
  assert.equal(parsed.formOk, true);
  const leaves = flattenLeaves(parsed.fields);
  assert.equal(leaves.length, 3);
  assert.equal(leaves[0]?.hint, 'Default: 2048');

  const editedFields = setFieldValueByPath(parsed.fields, 'kinetics.maxBlocksMoved', 4096, '4096');
  assert.equal(fieldsEqual(parsed.fields, editedFields), false);
  const out = applyTomlValues(sample, editedFields);
  assert.match(out, /maxBlocksMoved = 4096 # inline note/);
  assert.match(out, /stressScale = 1\.0/);
  assert.match(out, /^# Create common server settings/m);

  // Refusals
  const refusals: Array<[string, string]> = [
    ['array_of_tables', '[[rules]]\nid = "x"\n'],
    ['multiline_string', 'note = """\nhello\n"""\n'],
    ['inline_table', 't = { a = 1 }\n'],
    ['duplicate_key', 'a = 1\na = 2\n'],
  ];
  for (const [kind, raw] of refusals) {
    const r = parseTomlForm(raw);
    assert.equal(r.formOk, false);
    assert.ok(r.warnings.includes(`unsupported_structure: ${kind}`), kind);
    assert.equal(isFormRefused(raw), true);
  }
  assert.equal(isFormRefused('# just a comment\n'), false);
  assert.ok(FORM_REFUSAL_SENTENCE.length > 10);
  assert.ok(UNDO_CONFIRM_SENTENCE.length > 10);

  // fieldsToRaw strips invalid number text while keeping other edits
  const badAndGood = setFieldValueByPath(
    setFieldValueByPath(parsed.fields, 'kinetics.maxBlocksMoved', 4096, '4096'),
    'kinetics.stressScale',
    1.0,
    'not-a-number',
  );
  const rawOut = fieldsToRaw(sample, badAndGood);
  assert.match(rawOut, /maxBlocksMoved = 4096/);
  assert.match(rawOut, /stressScale = 1\.0/);

  assert.equal(numberTextValid('integer', '42'), true);
  assert.equal(numberTextValid('integer', '4.2'), false);
  assert.equal(numberFromText('number', '1e3'), 1000);
  assert.equal(tryEnterForm(sample)?.fields.length, 1);
  assert.equal(tryEnterForm('[[rules]]\na = 1\n'), null);
  assert.equal(coerceFields(parsed.fields).length, 1);

  assert.equal(undoFlow(false), 'ask');
  assert.equal(undoFlow(true), 'run');
  let asked = false;
  let ran = false;
  undoClick(false, { ask: () => { asked = true; }, run: () => { ran = true; } });
  assert.equal(asked, true);
  assert.equal(ran, false);

  assert.equal(configPathMatchesMod('config/create-common.toml', { id: 'create' }), true);
  assert.equal(configPathMatchesMod('config/farmersdelight-common.toml', { id: 'farmersdelight', modrinth_slug: 'farmers-delight' }), true);
  assert.equal(configPathMatchesMod('config/jei-server.toml', { id: 'create' }), false);
  assert.equal(guessModIdFromConfigPath('config/create-common.toml'), 'create');
  assert.equal(
    filterConfigPathsForMod(
      [{ path: 'config/create-common.toml' }, { path: 'config/jei-server.toml' }],
      { id: 'create' },
    ).length,
    1,
  );

  const conflictErr = configErrorMessage(new ApiError(409, '/api/mods/configs', '{}', 'mtime_conflict'));
  assert.equal(conflictErr.isConflict, true);
  const oversizeErr = configErrorMessage(new ApiError(413, '/api/mods/configs', '{}', 'oversize'));
  assert.equal(oversizeErr.isOversize, true);
  const disabledErr = configErrorMessage(new ApiError(403, '/api/mods/configs', '{}', 'mod_config_edit_disabled'));
  assert.equal(disabledErr.isDisabled, true);
});

test('stripped and empty payloads degrade calmly without throwing, NaN, undefined, or em/en dashes', () => {
  const emptyWs = buildModsWorkspace({});
  assert.equal(emptyWs.mods.length, 0);
  assert.equal(emptyWs.updates.length, 0);
  assert.equal(emptyWs.problems.length, 0);
  assert.equal(emptyWs.logErrors.length, 0);
  assert.equal(emptyWs.changes.length, 0);
  assert.equal(emptyWs.backups.length, 0);
  assert.equal(emptyWs.needsRestart, false);
  assert.equal(filterAndSortMods(emptyWs.mods, { query: 'anything', filter: 'all', sort: 'name' }).length, 0);

  const minimalDetail = buildModDetail({
    mod: {
      id: 'mystery',
      displayName: 'Mystery',
      version: 'Not reported',
      jarFile: 'Not reported',
      disabled: false,
      sideBucket: 'unknown',
      sideLabel: 'Unknown',
      sideSummary: { role: 'Unknown', title: 'Side not scored yet', reason: '', advice: '', signals: [] },
      isOnModrinth: false,
      hasUpdate: false,
      hasProblem: false,
      problemCount: 0,
      modrinthCategories: [],
      isMcreator: false,
      nestedJars: [],
      dependencies: [],
      dependentsCount: 0,
      links: [],
    },
    workspace: emptyWs,
    factsMods: [],
  });
  assert.equal(minimalDetail.dependencyTree.needs.length, 0);
  assert.equal(minimalDetail.dependencyTree.usedBy.length, 0);
  assert.equal(minimalDetail.history.length, 0);
  assertNoEmOrEnDash(emptyWs, 'emptyWs');
  assertNoEmOrEnDash(minimalDetail, 'minimalDetail');
  assert.ok(!JSON.stringify(emptyWs).includes('"undefined"'));
  assert.ok(!JSON.stringify(minimalDetail).includes('"undefined"'));
});

test('old stored ids with an end-of-line comment fold under their parent and show where they live', () => {
  const mods = [
    {
      id: 'create_aeronautics',
      version: '1.3.2',
      display_name: 'Create Aeronautics',
      jar_file: 'create-aeronautics-1.3.2.jar',
      nested_mod_ids: ['"veil" #mandatory'],
      jar_in_jar: [{ id: '"veil" #mandatory', version: '"1.2" # note', display_name: '"Veil" #mandatory' }],
    },
    { id: 'veil', version: '1.2', jar_file: 'veil-1.2.jar' },
    { id: 'xaerolib', version: '1.0' },
  ];
  const ws = buildModsWorkspace({ ops: { running_mods: { mods } } as unknown as WireOpsCache });
  assert.ok(!ws.mods.some((m) => m.id.includes('#') || m.id.includes('"')));
  const parent = ws.mods.find((m) => m.id === 'create_aeronautics')!;
  assert.equal(parent.nestedJars[0]?.id, 'veil');
  assert.equal(parent.nestedJars[0]?.version, '1.2');
  const veil = ws.mods.find((m) => m.id === 'veil')!;
  assert.equal(veil.bundledInside, 'Create Aeronautics');
});

test('update dependents keep in_range and range', () => {
  const rows = readUpdateDependents([
    { mod_id: 'woodworks', display_name: 'Woodworks', mandatory: true, in_range: true, range: '[8.2,)' },
    { mod_id: 'a', display_name: 'A', mandatory: true, in_range: 'no', range: '[1,2)' },
    { mod_id: 'b', display_name: 'B' },
  ]);
  assert.equal(rows[0]?.inRange, 'yes');
  assert.equal(rows[0]?.range, '[8.2,)');
  assert.equal(rows[1]?.inRange, 'no');
  assert.equal(rows[2]?.inRange, undefined);
  assert.equal(rows[2]?.range, undefined);
});

test('configPathMatchesMod uses exact names, not word pieces', () => {
  const create = { id: 'create' };
  assert.equal(configPathMatchesMod('config/create-server.toml', create), true);
  assert.equal(configPathMatchesMod('config/create-common.toml', create), true);
  assert.equal(configPathMatchesMod('config/create.toml', create), true);
  assert.equal(configPathMatchesMod('config/create/foo.toml', create), true);
  for (const p of [
    'config/create_cold_sweat-server.toml',
    'config/create-stuff-additions.toml',
    'config/create_dragons_plus-common.toml',
    'config/createaddition-common.toml',
  ]) {
    assert.equal(configPathMatchesMod(p, create), false, p);
  }
  assert.equal(configPathMatchesMod('config/quark-common.toml', { id: 'quark' }), true);
  assert.equal(configPathMatchesMod('config/quark_oddities.toml', { id: 'quark' }), false);
});

test('configPathMatchesMod: an owner from the server decides and nothing else does', () => {
  const sa = { id: 'create_sa' };
  const create = { id: 'create' };
  assert.equal(configPathMatchesMod('config/create-stuff-additions.toml', sa, 'create_sa'), true);
  assert.equal(configPathMatchesMod('config/create-stuff-additions.toml', create, 'create_sa'), false);
  // owner wins even over an exact name
  assert.equal(configPathMatchesMod('config/create-server.toml', create, 'other_mod'), false);
  assert.equal(
    filterConfigPathsForMod(
      [
        { path: 'config/create-stuff-additions.toml', owner_mod_id: 'create_sa' },
        { path: 'config/create-server.toml' },
      ],
      create,
    ).length,
    1,
  );
});
