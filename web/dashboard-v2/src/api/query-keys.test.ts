import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { invalidate, keys } from './query-keys';

describe('keys', () => {
  it('reuses the same live tuple reference', () => {
    assert.equal(keys.live, keys.live);
    assert.deepEqual(keys.live, ['live']);
  });

  it('parameterizes performance dashboard by window', () => {
    assert.deepEqual(keys.performanceDashboard('7d'), ['performance-dashboard', '7d']);
    assert.deepEqual(keys.performanceDashboard('30d'), ['performance-dashboard', '30d']);
    assert.notDeepEqual(keys.performanceDashboard('7d'), keys.performanceDashboard('30d'));
  });

  it('parameterizes samples by kind and window', () => {
    assert.deepEqual(keys.samples('live-history', '30d'), ['samples', 'live-history', '30d']);
  });

  it('parameterizes activity by hours', () => {
    assert.deepEqual(keys.activity(24), ['activity', 24]);
  });

  it('freezes keys and invalidate', () => {
    assert.equal(Object.isFrozen(keys), true);
    assert.equal(Object.isFrozen(invalidate), true);
    assert.equal(Object.isFrozen(invalidate.afterIssueAck), true);
  });

  it('afterIssueAck covers peek, acks, ops-cache, overview-meta', () => {
    assert.deepEqual(invalidate.afterIssueAck, [
      keys.issuesPeek,
      keys.issuesAcks,
      keys.opsCache,
      keys.overviewMeta,
    ]);
  });

  it('afterDigestGenerate covers weekly-digest and ops-cache', () => {
    assert.deepEqual(invalidate.afterDigestGenerate, [keys.weeklyDigest, keys.opsCache]);
  });

  it('afterSettingsSave covers settings', () => {
    assert.deepEqual(invalidate.afterSettingsSave, [keys.settings]);
  });

  it('lists logs index', () => {
    assert.deepEqual(keys.logsIndex, ['logs-index']);
  });

  it('parameterizes logs content by file and tail', () => {
    assert.deepEqual(keys.logsContent('latest.log', 2000), ['logs-content', 'latest.log', 2000]);
    assert.deepEqual(keys.logsContent('debug.log', 500), ['logs-content', 'debug.log', 500]);
    assert.notDeepEqual(keys.logsContent('latest.log', 2000), keys.logsContent('latest.log', 500));
  });

  it('lists crashes acks', () => {
    assert.deepEqual(keys.crashesAcks, ['crashes-acks']);
  });

  it('keeps crashes as the grouped-crashes tuple', () => {
    assert.deepEqual(keys.crashes, ['crashes']);
  });

  it('parameterizes crash context by file', () => {
    assert.deepEqual(keys.crashContext('crash-a.txt'), ['crash-context', 'crash-a.txt']);
    assert.notDeepEqual(keys.crashContext('a.txt'), keys.crashContext('b.txt'));
  });

  it('afterCrashAck covers crashes, crashes-acks, ops-cache, overview-meta', () => {
    assert.equal(Object.isFrozen(invalidate.afterCrashAck), true);
    assert.deepEqual(invalidate.afterCrashAck, [
      keys.crashes,
      keys.crashesAcks,
      keys.opsCache,
      keys.overviewMeta,
    ]);
  });

  it('lists modrinth status', () => {
    assert.deepEqual(keys.modrinthStatus, ['modrinth-status']);
  });

  it('lists mods mutate status', () => {
    assert.deepEqual(keys.modsMutateStatus, ['mods-mutate-status']);
  });

  it('parameterizes mutate job, versions, backups, and config path', () => {
    assert.deepEqual(keys.modsMutateJob('abc'), ['mods-mutate-job', 'abc']);
    assert.deepEqual(keys.modsMutateVersions('create'), ['mods-mutate-versions', 'create']);
    assert.deepEqual(keys.modsMutateBackups('create'), ['mods-mutate-backups', 'create']);
    assert.deepEqual(keys.modsConfig('config/create-common.toml'), [
      'mods-config',
      'config/create-common.toml',
    ]);
    assert.notDeepEqual(keys.modsMutateJob('a'), keys.modsMutateJob('b'));
    assert.notDeepEqual(keys.modsConfig('a.toml'), keys.modsConfig('b.toml'));
  });

  it('lists mods configs', () => {
    assert.deepEqual(keys.modsConfigs, ['mods-configs']);
  });

  it('afterModMutate covers facts, ops-cache, overview-meta, mutate-status', () => {
    assert.equal(Object.isFrozen(invalidate.afterModMutate), true);
    assert.deepEqual(invalidate.afterModMutate, [
      keys.facts,
      keys.opsCache,
      keys.overviewMeta,
      keys.modsMutateStatus,
    ]);
  });

  it('afterModrinthScan covers modrinth-status, ops-cache, facts', () => {
    assert.equal(Object.isFrozen(invalidate.afterModrinthScan), true);
    assert.deepEqual(invalidate.afterModrinthScan, [
      keys.modrinthStatus,
      keys.opsCache,
      keys.facts,
    ]);
  });

  it('afterModsConfigSave covers mods-configs', () => {
    assert.equal(Object.isFrozen(invalidate.afterModsConfigSave), true);
    assert.deepEqual(invalidate.afterModsConfigSave, [keys.modsConfigs]);
  });

  it('lists players', () => {
    assert.deepEqual(keys.players, ['players']);
  });

  it('lists backup test-restore status', () => {
    assert.deepEqual(keys.backupTestRestore, ['backup-test-restore']);
  });

  it('lists fs roots and parameterizes fs list by path', () => {
    assert.deepEqual(keys.fsRoots, ['fs-roots']);
    assert.deepEqual(keys.fsList('/srv/backups'), ['fs-list', '/srv/backups']);
    assert.notDeepEqual(keys.fsList('a'), keys.fsList('b'));
  });

  it('afterAccountsChange covers accounts and audit-log', () => {
    assert.equal(Object.isFrozen(invalidate.afterAccountsChange), true);
    assert.deepEqual(invalidate.afterAccountsChange, [keys.accounts, keys.auditLog]);
  });

  it('afterBackupsMutate covers ops-cache, overview-meta, settings', () => {
    assert.equal(Object.isFrozen(invalidate.afterBackupsMutate), true);
    assert.deepEqual(invalidate.afterBackupsMutate, [
      keys.opsCache,
      keys.overviewMeta,
      keys.settings,
    ]);
  });

  it('lists spark profiles', () => {
    assert.deepEqual(keys.sparkProfiles, ['spark-profiles']);
  });

  it('parameterizes spark profile, tree, and compare', () => {
    assert.deepEqual(keys.sparkProfile('watchtower/spark-upload/a.sparkprofile'), [
      'spark-profile',
      'watchtower/spark-upload/a.sparkprofile',
    ]);
    assert.deepEqual(keys.sparkTree('p.sparkprofile', 250000), ['spark-tree', 'p.sparkprofile', 250000]);
    assert.deepEqual(keys.sparkCompare('a', 'b'), ['spark-compare', 'a', 'b']);
    assert.notDeepEqual(keys.sparkTree('p', 1), keys.sparkTree('p', 2));
    assert.notDeepEqual(keys.sparkCompare('a', 'b'), keys.sparkCompare('b', 'a'));
  });

  it('afterSparkImport covers spark-profiles and spark-tree prefix', () => {
    assert.equal(Object.isFrozen(invalidate.afterSparkImport), true);
    assert.deepEqual(keys.sparkTreePrefix, ['spark-tree']);
    assert.deepEqual(keys.sparkTree('p', 1).slice(0, 1), keys.sparkTreePrefix);
    assert.deepEqual(invalidate.afterSparkImport, [keys.sparkProfiles, keys.sparkTreePrefix]);
  });

  it('lists config', () => {
    assert.deepEqual(keys.config, ['config']);
  });

  it('lists inbox', () => {
    assert.deepEqual(keys.inbox, ['inbox']);
  });

  it('afterInboxDismiss covers inbox', () => {
    assert.deepEqual(invalidate.afterInboxDismiss, [keys.inbox]);
  });
});
