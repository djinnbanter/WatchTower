import assert from 'node:assert/strict';
import { test } from 'node:test';
import { QueryClient } from '@tanstack/react-query';
import { KEYS, afterAccountWrite, afterBackupWrite, afterCrashWrite, afterInsightsWrite, afterIssueWrite, afterModWrite, afterSettingsWrite, afterSetupWrite, afterSparkWrite } from '../src/api/keys';

test('afterIssueWrite invalidates exactly the four issue keys', async () => {
  const qc = new QueryClient();
  const seen: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    seen.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await afterIssueWrite(qc);
  const want = [KEYS.issuesPeek, KEYS.issuesAcks, KEYS.opsCache, KEYS.overviewMeta];
  assert.deepEqual(seen.map((k) => JSON.stringify(k)).sort(), want.map((k) => JSON.stringify(k)).sort());
});

test('afterCrashWrite invalidates the five crash-related query keys', async () => {
  const qc = new QueryClient();
  const seen: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    seen.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await afterCrashWrite(qc);
  const want = [
    KEYS.crashes,
    KEYS.crashesAcks,
    KEYS.opsCache,
    KEYS.overviewMeta,
    KEYS.issuesPeek,
  ];
  assert.deepEqual(seen.map((k) => JSON.stringify(k)).sort(), want.map((k) => JSON.stringify(k)).sort());
});

test('KEYS holds all Stage 3 and Stage 4 shared query keys', () => {
  assert.deepEqual(KEYS.live, ['live']);
  assert.deepEqual(KEYS.overviewMeta, ['overview-meta']);
  assert.deepEqual(KEYS.opsCache, ['ops-cache']);
  assert.deepEqual(KEYS.issuesPeek, ['issues-peek']);
  assert.deepEqual(KEYS.issuesAcks, ['issues-acks']);
  assert.deepEqual(KEYS.weeklyDigest, ['weekly-digest']);
  assert.deepEqual(KEYS.rulebookLimits, ['rulebook-limits']);
  assert.deepEqual(KEYS.crashes, ['crashes']);
  assert.deepEqual(KEYS.crashesAcks, ['crashes-acks']);
  assert.deepEqual(KEYS.crashContext('crash-1.txt'), ['crashes-context', 'crash-1.txt']);
  assert.deepEqual(KEYS.crashReport('crash-1.txt'), ['crashes-report', 'crash-1.txt']);
  assert.deepEqual(KEYS.logsList, ['logs-list']);
  assert.deepEqual(KEYS.logsContent('latest.log', 500), ['logs-content', 'latest.log', 500]);
  assert.deepEqual(KEYS.activity(168), ['activity', 168]);
});

test('KEYS holds all Stage 5 query keys', () => {
  assert.deepEqual(KEYS.samples(60, 420), ['samples', 60, 420]);
  assert.deepEqual(KEYS.performanceDashboard('7d'), ['performance-dashboard', '7d']);
  assert.deepEqual(KEYS.performanceDashboard('30d'), ['performance-dashboard', '30d']);
  assert.deepEqual(KEYS.performanceRollups(336), ['performance-rollups', 336]);
  assert.deepEqual(KEYS.configAudit, ['config-audit']);
  assert.deepEqual(KEYS.sparkProfiles, ['spark-profiles']);
  assert.deepEqual(KEYS.sparkProfile('watchtower/spark-upload/p1.sparkprofile'), ['spark-profile', 'watchtower/spark-upload/p1.sparkprofile']);
  assert.deepEqual(KEYS.sparkTree('watchtower/spark-upload/p1.sparkprofile'), ['spark-tree', 'watchtower/spark-upload/p1.sparkprofile']);
  assert.deepEqual(KEYS.sparkCompare('a.sparkprofile', 'b.sparkprofile'), ['spark-compare', 'a.sparkprofile', 'b.sparkprofile']);
});

test('afterInsightsWrite invalidates dashboards, weekly digest, ops-cache, and overview-meta', async () => {
  const qc = new QueryClient();
  const seen: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    seen.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await afterInsightsWrite(qc);
  const want = [
    KEYS.performanceDashboard('7d'),
    KEYS.performanceDashboard('30d'),
    KEYS.weeklyDigest,
    KEYS.opsCache,
    KEYS.overviewMeta,
  ];
  assert.deepEqual(seen.map((k) => JSON.stringify(k)).sort(), want.map((k) => JSON.stringify(k)).sort());
});

test('afterSparkWrite invalidates sparkProfiles, opsCache, overviewMeta, and optional sparkProfile', async () => {
  const qc = new QueryClient();
  const seenNoPath: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    seenNoPath.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await afterSparkWrite(qc);
  const wantBase = [KEYS.sparkProfiles, KEYS.opsCache, KEYS.overviewMeta];
  assert.deepEqual(seenNoPath.map((k) => JSON.stringify(k)).sort(), wantBase.map((k) => JSON.stringify(k)).sort());

  const seenWithPath: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    seenWithPath.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await afterSparkWrite(qc, 'watchtower/spark-upload/latest.sparkprofile');
  const wantWithPath = [...wantBase, KEYS.sparkProfile('watchtower/spark-upload/latest.sparkprofile')];
  assert.deepEqual(seenWithPath.map((k) => JSON.stringify(k)).sort(), wantWithPath.map((k) => JSON.stringify(k)).sort());
});

test('KEYS holds all Stage 6 mod and Modrinth query keys', () => {
  assert.deepEqual(KEYS.modrinthStatus, ['modrinth-status']);
  assert.deepEqual(KEYS.modsMutateStatus, ['mods-mutate-status']);
  assert.deepEqual(KEYS.modsMutateBackups(), ['mods-mutate-backups']);
  assert.deepEqual(KEYS.modsMutateBackups('create'), ['mods-mutate-backups', 'create']);
  assert.deepEqual(KEYS.modsMutateVersions('create', 'P1'), ['mods-mutate-versions', 'create', 'P1']);
  assert.deepEqual(KEYS.modsMutateJob('mut_123'), ['mods-mutate-job', 'mut_123']);
  assert.deepEqual(KEYS.modsConfigs, ['mods-configs']);
  assert.deepEqual(KEYS.modsConfigFile('config/create-common.toml'), ['mods-config-file', 'config/create-common.toml']);
  assert.deepEqual(KEYS.modsTree('create'), ['mods-tree', 'create']);
  assert.deepEqual(KEYS.modsHistory, ['mods-history']);
  assert.deepEqual(KEYS.modsForensicsStatus, ['mods-forensics-status']);
  assert.deepEqual(KEYS.modsForensicsConfigHealth, ['mods-forensics-config-health']);
});

test('afterModWrite invalidates Stage 6 mod queries and optional per-mod keys', async () => {
  const qc = new QueryClient();
  const seenBase: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    seenBase.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await afterModWrite(qc);
  const wantBase = [
    KEYS.opsCache,
    KEYS.modsHistory,
    KEYS.overviewMeta,
    KEYS.issuesPeek,
    KEYS.modrinthStatus,
    KEYS.modsMutateStatus,
    KEYS.modsMutateBackups(),
    KEYS.modsForensicsStatus,
    KEYS.modsForensicsConfigHealth,
    KEYS.modsConfigs,
    ['mods-config-file'],
  ];
  assert.deepEqual(seenBase.map((k) => JSON.stringify(k)).sort(), wantBase.map((k) => JSON.stringify(k)).sort());

  const seenMod: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    seenMod.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await afterModWrite(qc, 'create');
  const wantMod = [...wantBase, KEYS.modsMutateBackups('create'), KEYS.modsTree('create')];
  assert.deepEqual(seenMod.map((k) => JSON.stringify(k)).sort(), wantMod.map((k) => JSON.stringify(k)).sort());
});

test('Stage 7 keys exist and are stable', () => {
  assert.deepEqual(KEYS.settings, ['settings']);
  assert.deepEqual(KEYS.config, ['config']);
  assert.deepEqual(KEYS.accounts, ['accounts']);
  assert.deepEqual(KEYS.authSession, ['auth', 'session']);
  assert.deepEqual(KEYS.auditLog, ['audit-log']);
  assert.deepEqual(KEYS.dataSources, ['data-sources']);
  assert.deepEqual(KEYS.healthJobs, ['health-jobs']);
  assert.deepEqual(KEYS.outbound, ['outbound']);
  assert.deepEqual(KEYS.updateCheck, ['update-check']);
  assert.deepEqual(KEYS.storage, ['storage']);
  assert.deepEqual(KEYS.backupsRestoreStatus, ['backups-test-restore-status']);
  assert.deepEqual(KEYS.fsRoots, ['fs-roots']);
  assert.deepEqual(KEYS.fsList('/a/b'), ['fs-list', '/a/b']);
  assert.deepEqual(KEYS.rulebook, ['rulebook']);
  assert.deepEqual(KEYS.rulebookRules, ['rulebook-rules']);
  assert.deepEqual(KEYS.supportCatalog, ['support-catalog']);
  assert.deepEqual(KEYS.reportsStatus, ['reports-status']);
});

async function seen(run: (qc: QueryClient) => Promise<void>): Promise<string[]> {
  const qc = new QueryClient();
  const out: unknown[] = [];
  qc.invalidateQueries = ((f: { queryKey?: unknown }) => {
    out.push(f.queryKey);
    return Promise.resolve();
  }) as typeof qc.invalidateQueries;
  await run(qc);
  return out.map((x) => JSON.stringify(x)).sort();
}
const sorted = (keys: unknown[]) => keys.map((x) => JSON.stringify(x)).sort();

test('afterSettingsWrite invalidates settings, data-kept, overview, ops-cache, outbound and both rulebook keys', async () => {
  assert.deepEqual(await seen(afterSettingsWrite), sorted([KEYS.settings, KEYS.settingsDataKept, KEYS.overviewMeta, KEYS.opsCache, KEYS.outbound, KEYS.rulebook, KEYS.rulebookRules]));
});

test('afterAccountWrite invalidates accounts and the session', async () => {
  assert.deepEqual(await seen(afterAccountWrite), sorted([KEYS.accounts, KEYS.authSession]));
});

test('afterBackupWrite invalidates ops-cache, overview, settings and the restore status', async () => {
  assert.deepEqual(await seen(afterBackupWrite), sorted([KEYS.opsCache, KEYS.overviewMeta, KEYS.settings, KEYS.backupsRestoreStatus]));
});

test('stage 8 keys exist with stable shapes', () => {
  assert.deepEqual(KEYS.onboardingWizard, ['onboarding-wizard']);
  assert.deepEqual(KEYS.discoveryStatus, ['discovery-status']);
  assert.deepEqual(KEYS.serverFacts, ['server-facts']);
  assert.deepEqual(KEYS.playersWeek, ['players-week']);
  assert.deepEqual(KEYS.samplesDay, ['samples', 1440]);
  assert.deepEqual(KEYS.avatarGate, ['avatar-gate']);
  assert.deepEqual(KEYS.outbound, ['outbound']);
});

test('afterSetupWrite invalidates the wizard record and everything a setup answer changes', async () => {
  assert.deepEqual(await seen(afterSetupWrite), sorted([KEYS.onboardingWizard, KEYS.settings, KEYS.outbound, KEYS.opsCache, KEYS.overviewMeta, KEYS.live, KEYS.issuesPeek]));
});
