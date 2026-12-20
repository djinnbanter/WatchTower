import type { QueryClient } from '@tanstack/react-query';

export const KEYS = {
  live: ['live'],
  overviewMeta: ['overview-meta'],
  opsCache: ['ops-cache'],
  issuesPeek: ['issues-peek'],
  issuesAcks: ['issues-acks'],
  weeklyDigest: ['weekly-digest'],
  rulebookLimits: ['rulebook-limits'],
  crashes: ['crashes'],
  crashesAcks: ['crashes-acks'],
  crashContext: (file: string) => ['crashes-context', file] as const,
  crashReport: (file: string) => ['crashes-report', file] as const,
  logsList: ['logs-list'],
  logsContent: (file: string, tail: number) => ['logs-content', file, tail] as const,
  activity: (hours: number) => ['activity', hours] as const,
  samples: (minutes: number, maxPoints: number) => ['samples', minutes, maxPoints] as const,
  performanceDashboard: (window: '7d' | '30d') => ['performance-dashboard', window] as const,
  performanceRollups: (hours: number) => ['performance-rollups', hours] as const,
  configAudit: ['config-audit'],
  sparkProfiles: ['spark-profiles'],
  sparkProfile: (path: string) => ['spark-profile', path] as const,
  sparkTree: (path: string) => ['spark-tree', path] as const,
  sparkCompare: (baseline: string, target: string) => ['spark-compare', baseline, target] as const,
  modrinthStatus: ['modrinth-status'],
  modsMutateStatus: ['mods-mutate-status'],
  modsMutateBackups: (modId?: string) => (modId ? (['mods-mutate-backups', modId] as const) : (['mods-mutate-backups'] as const)),
  modsMutateVersions: (modId: string, projectId = '', all = false) =>
    (all ? ['mods-mutate-versions', modId, projectId, 'all'] : ['mods-mutate-versions', modId, projectId]) as readonly string[],
  modsMutateJob: (jobId: string) => ['mods-mutate-job', jobId] as const,
  modsConfigs: ['mods-configs'],
  modsConfigFile: (path: string) => ['mods-config-file', path] as const,
  modsTree: (modId: string) => ['mods-tree', modId] as const,
  modsHistory: ['mods-history'],
  modsForensicsStatus: ['mods-forensics-status'],
  modsForensicsConfigHealth: ['mods-forensics-config-health'],
  settings: ['settings'],
  settingsDataKept: ['settings-data-kept'],
  config: ['config'],
  accounts: ['accounts'],
  players: ['players'],
  authSession: ['auth', 'session'],
  auditLog: ['audit-log'],
  dataSources: ['data-sources'],
  healthJobs: ['health-jobs'],
  outbound: ['outbound'],
  updateCheck: ['update-check'],
  storage: ['storage'],
  backupsRestoreStatus: ['backups-test-restore-status'],
  backupsSources: ['backups-sources'],
  fsRoots: ['fs-roots'],
  fsList: (path: string) => ['fs-list', path] as const,
  rulebook: ['rulebook'],
  rulebookRules: ['rulebook-rules'],
  supportCatalog: ['support-catalog'],
  reportsStatus: ['reports-status'],
  onboardingWizard: ['onboarding-wizard'],
  discoveryStatus: ['discovery-status'],
  serverFacts: ['server-facts'],
  playersWeek: ['players-week'],
  samplesDay: ['samples', 1440],
  avatarGate: ['avatar-gate'],
} as const;

/** Run after any issue write so the queue, the acks and the count in the top bar all re-read together. */
export async function afterIssueWrite(qc: QueryClient): Promise<void> {
  await Promise.all(
    [KEYS.issuesPeek, KEYS.issuesAcks, KEYS.opsCache, KEYS.overviewMeta].map((queryKey) =>
      qc.invalidateQueries({ queryKey }),
    ),
  );
}

/** Run after any crash review or scan write so crashes, acks, status counts and report summaries re-read together. */
export async function afterCrashWrite(qc: QueryClient): Promise<void> {
  await Promise.all(
    [KEYS.crashes, KEYS.crashesAcks, KEYS.opsCache, KEYS.overviewMeta, KEYS.issuesPeek].map((queryKey) =>
      qc.invalidateQueries({ queryKey }),
    ),
  );
}

/** Run after baseline save or digest generation so dashboards, weekly digest, ops-cache and overview re-read together. */
export async function afterInsightsWrite(qc: QueryClient): Promise<void> {
  await Promise.all(
    [
      KEYS.performanceDashboard('7d'),
      KEYS.performanceDashboard('30d'),
      KEYS.weeklyDigest,
      KEYS.opsCache,
      KEYS.overviewMeta,
    ].map((queryKey) => qc.invalidateQueries({ queryKey })),
  );
}

/** Run after Spark import or upload so the profile index, ops-cache, overview and optional detail re-read together. */
export async function afterSparkWrite(qc: QueryClient, path?: string): Promise<void> {
  const targets: Array<readonly unknown[]> = [KEYS.sparkProfiles, KEYS.opsCache, KEYS.overviewMeta];
  if (path) targets.push(KEYS.sparkProfile(path));
  await Promise.all(targets.map((queryKey) => qc.invalidateQueries({ queryKey })));
}

/** Run after any mod mutation, disable/enable, scan, or config edit so mod state, issues, and overview re-read together. */
export async function afterModWrite(qc: QueryClient, modId?: string): Promise<void> {
  const targets: Array<readonly unknown[]> = [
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
  if (modId) {
    targets.push(KEYS.modsMutateBackups(modId), KEYS.modsTree(modId));
  }
  await Promise.all(targets.map((queryKey) => qc.invalidateQueries({ queryKey })));
}

/** Run after any Settings save, Internet use switch, check switch or rule switch so every page that reads them re-reads together. */
export async function afterSettingsWrite(qc: QueryClient): Promise<void> {
  await Promise.all(
    [KEYS.settings, KEYS.settingsDataKept, KEYS.overviewMeta, KEYS.opsCache, KEYS.outbound, KEYS.rulebook, KEYS.rulebookRules].map((queryKey) =>
      qc.invalidateQueries({ queryKey }),
    ),
  );
}

/** Run after any account write (own or the owner's list) so the list and the signed-in session re-read together. */
export async function afterAccountWrite(qc: QueryClient): Promise<void> {
  await Promise.all([KEYS.accounts, KEYS.authSession].map((queryKey) => qc.invalidateQueries({ queryKey })));
}

/** Run after a backup scan, check, folder or tracker write so the archive list, overview, settings and test restore status re-read together. */
export async function afterBackupWrite(qc: QueryClient): Promise<void> {
  await Promise.all(
    [KEYS.opsCache, KEYS.overviewMeta, KEYS.settings, KEYS.backupsRestoreStatus].map((queryKey) =>
      qc.invalidateQueries({ queryKey }),
    ),
  );
}

/** Run after any setup wizard write so the record, settings, Internet use, status and issue counts re-read together. */
export async function afterSetupWrite(qc: QueryClient): Promise<void> {
  await Promise.all(
    [KEYS.onboardingWizard, KEYS.settings, KEYS.outbound, KEYS.opsCache, KEYS.overviewMeta, KEYS.live, KEYS.issuesPeek].map((queryKey) =>
      qc.invalidateQueries({ queryKey }),
    ),
  );
}
