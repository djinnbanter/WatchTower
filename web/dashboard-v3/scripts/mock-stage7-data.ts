/**
 * Seed data for the Stage 7 mocks (Backups, Sources, Settings, Support). Time is Sat 31 Oct 2026 21:46 UTC, the
 * Ironvale server from SAMPLE.md: 24 GB host, 14 GB heap, backups under /srv/backups. Nothing here imports the
 * handler; scripts/mock-stage7.ts reads it and keeps the changing state.
 */

import { ISSUE_RULES_MOCK } from './mock-issue-rules';

export const NOW = '2026-10-31T21:46:00Z';
export const HOST = 'ironvale-mc';

type Obj = Record<string, unknown>;

/** The Internet use switches, by conf key. The same map feeds GET /api/settings and GET /api/outbound. */
export const INTERNET_DEFAULTS: Record<string, boolean> = {
  MOD_MUTATE_ENABLED: true,
  MODRINTH_LOOKUP: true,
  SPARK_BYTEBIN_IMPORT: false,
  UPDATE_CHECK: true,
  RULEBOOK_UPDATES: true,
  PLAYER_AVATARS: false,
  BACKUP_CLOUD_CHECK_ENABLED: true,
};

/** conf key to the snake_case key GET /api/settings shows it under. */
export const INTERNET_SETTINGS_KEY: Record<string, string> = {
  MODRINTH_LOOKUP: 'modrinth_lookup',
  UPDATE_CHECK: 'update_check',
  RULEBOOK_UPDATES: 'rulebook_updates',
};

export const SETTINGS_BASE: Obj = {
  audit_log_max_entries: 2000,
  audit_log_retention_days: 90,
  backup_dir: '/srv/backups',
  backup_dirs: '/srv/backups',
  backup_dirs_list: ['/srv/backups'],
  backup_external_configured: false,
  backup_external_marker: '',
  backup_external_marker_rel: '',
  backup_poll_min: 30,
  backup_stale_hours: 30,
  backup_suppress_local_missing: false,
  backup_tracking_enabled: true,
  backup_tracking_mode: 'local',
  backup_webhook_enabled: false,
  baseline_auto_capture: true,
  baseline_regression_threshold_pct: 15,
  chunk_write_growth_chunks: 400,
  chunk_write_pressure_enabled: true,
  chunk_write_sustained_scans: 3,
  cpu_display: 'auto',
  dashboard_port: 8787,
  disk_fill_warn_days: 14,
  disk_io_latency_warn_ms: 40,
  disk_warn_pct: 80,
  host: { id: 'self', kind: 'none', name: 'No panel (start script or service)', source: 'detected' },
  host_choice: 'auto',
  hostname: HOST,
  incident_max_files: 50,
  incident_story_max: 25,
  incremental: true,
  issue_keep_resolved_days: 30,
  issue_max_rows: 500,
  l1_retention_days: 30,
  live_retention_hours: 48,
  live_sample_interval_seconds: 5,
  lookback_hours: 48,
  metrics_context_banner: true,
  mod_history_days: 90,
  mod_history_max_entries: 500,
  modrinth_auto_scan_on_mod_changes: true,
  mspt_warn: 40,
  next_report_at: '2026-11-01T03:00:00Z',
  next_report_in_minutes: 314,
  ops_log_scan_sec: 30,
  ops_poll_sec: 15,
  panel: 'none',
  panel_display_name: 'None',
  player_history_days: 30,
  player_history_max_rows: 25000,
  report_interval_minutes: 360,
  report_retention_count: 30,
  report_retention_days: 90,
  report_schedule_mode: 'wall_clock',
  report_wall_clock_hours: '3',
  rulebook_source: 'official',
  spark_auto_capture_cooldown_sec: 900,
  spark_auto_capture_on_lag: true,
  spark_auto_capture_window_sec: 60,
  spark_enabled: true,
  spark_mod_loaded: true,
  storage_pre_migrate_backups_keep: 5,
  tps_warn: 18,
  weekly_digest_history_max: 12,
};

/** DetectorCheckCatalog.CHECKS (watchtower-core ops/DetectorCheckCatalog.java:31-37). */
export const CHECKS: { key: string; name: string; enabled: boolean }[] = [
  { key: 'WORLD_PRESSURE_ENABLED', name: 'Overloaded world', enabled: true },
  { key: 'CLIENT_ON_SERVER_ISSUES_ENABLED', name: 'Client mod on the server', enabled: true },
  { key: 'JOIN_CLINIC_ENABLED', name: 'Player cannot join', enabled: true },
  { key: 'SILENT_FAIL_DETECT_ENABLED', name: 'Quiet script failure', enabled: true },
  { key: 'EXTERNAL_KILL_DETECT_ENABLED', name: 'Host killed the process', enabled: true },
  { key: 'WORLD_RISK_ENABLED', name: 'World risk checks', enabled: false },
];

/** camelCase write key to [snake_case read key, min, max]. Ranges are the plausible ConfKeys clamps (see the task report). */
export const NUMBER_SETTINGS: Record<string, [string, number, number]> = {
  reportIntervalMinutes: ['report_interval_minutes', 5, 10080],
  lookbackHours: ['lookback_hours', 1, 720],
  tpsWarn: ['tps_warn', 1, 20],
  msptWarn: ['mspt_warn', 1, 1000],
  baselineRegressionThresholdPct: ['baseline_regression_threshold_pct', 1, 100],
  sparkAutoCaptureWindowSec: ['spark_auto_capture_window_sec', 10, 600],
  sparkAutoCaptureCooldownSec: ['spark_auto_capture_cooldown_sec', 60, 86400],
  diskWarnPct: ['disk_warn_pct', 1, 99],
  diskFillWarnDays: ['disk_fill_warn_days', 1, 365],
  backupStaleHours: ['backup_stale_hours', 1, 720],
  diskIoLatencyWarnMs: ['disk_io_latency_warn_ms', 1, 10000],
  chunkWriteGrowthChunks: ['chunk_write_growth_chunks', 1, 100000],
  chunkWriteSustainedScans: ['chunk_write_sustained_scans', 1, 100],
  opsPollSec: ['ops_poll_sec', 5, 3600],
  opsLogScanSec: ['ops_log_scan_sec', 5, 3600],
  reportRetentionDays: ['report_retention_days', 0, 3650],
  reportRetentionCount: ['report_retention_count', 1, 500],
  issueMaxRows: ['issue_max_rows', 50, 5000],
  modHistoryDays: ['mod_history_days', 0, 3650],
  modHistoryMaxEntries: ['mod_history_max_entries', 10, 5000],
  playerHistoryDays: ['player_history_days', 0, 365],
  playerHistoryMaxRows: ['player_history_max_rows', 100, 250000],
  l1RetentionDays: ['l1_retention_days', 0, 3650],
  liveRetentionHours: ['live_retention_hours', 0, 8760],
  auditLogRetentionDays: ['audit_log_retention_days', 0, 3650],
  auditLogMaxEntries: ['audit_log_max_entries', 100, 20000],
  incidentMaxFiles: ['incident_max_files', 5, 500],
  incidentStoryMax: ['incident_story_max', 5, 500],
  weeklyDigestHistoryMax: ['weekly_digest_history_max', 1, 52],
  storagePreMigrateBackupsKeep: ['storage_pre_migrate_backups_keep', 1, 20],
};

export const BOOL_SETTINGS: Record<string, string> = {
  incremental: 'incremental',
  modrinthAutoScanOnModChanges: 'modrinth_auto_scan_on_mod_changes',
  sparkAutoCaptureOnLag: 'spark_auto_capture_on_lag',
  baselineAutoCapture: 'baseline_auto_capture',
  sparkEnabled: 'spark_enabled',
  metricsContextBanner: 'metrics_context_banner',
};

/** The 29 rows of HostChoices.java, in the same order. A test reads the Java file and compares. */
export const HOST_CHOICES: { id: string; kind: string; name: string }[] = [
  { id: 'amp', kind: 'panel', name: 'CubeCoders AMP' },
  { id: 'crafty', kind: 'panel', name: 'Crafty Controller' },
  { id: 'pterodactyl', kind: 'panel', name: 'Pterodactyl' },
  { id: 'pelican', kind: 'panel', name: 'Pelican' },
  { id: 'pufferpanel', kind: 'panel', name: 'PufferPanel' },
  { id: 'mcsmanager', kind: 'panel', name: 'MCSManager' },
  { id: 'mineos', kind: 'panel', name: 'MineOS' },
  { id: 'multicraft', kind: 'panel', name: 'Multicraft' },
  { id: 'discopanel', kind: 'panel', name: 'DiscoPanel' },
  { id: 'tcadmin', kind: 'panel', name: 'TCAdmin' },
  { id: 'wisp', kind: 'panel', name: 'WISP' },
  { id: 'docker', kind: 'panel', name: 'Docker' },
  { id: 'apex', kind: 'host', name: 'Apex Hosting' },
  { id: 'bisect', kind: 'host', name: 'BisectHosting' },
  { id: 'bloom', kind: 'host', name: 'bloom.host' },
  { id: 'shockbyte', kind: 'host', name: 'Shockbyte' },
  { id: 'pebblehost', kind: 'host', name: 'PebbleHost' },
  { id: 'sparked', kind: 'host', name: 'Sparked Host' },
  { id: 'mcprohosting', kind: 'host', name: 'MCProHosting' },
  { id: 'ggservers', kind: 'host', name: 'GGServers' },
  { id: 'akliz', kind: 'host', name: 'Akliz' },
  { id: 'nodecraft', kind: 'host', name: 'Nodecraft' },
  { id: 'serverminer', kind: 'host', name: 'ServerMiner' },
  { id: 'berrybyte', kind: 'host', name: 'BerryByte' },
  { id: 'winternode', kind: 'host', name: 'WinterNode' },
  { id: 'godlike', kind: 'host', name: 'Godlike' },
  { id: 'exaroton', kind: 'host', name: 'exaroton' },
  { id: 'self', kind: 'none', name: 'No panel (start script or service)' },
  { id: 'other-host', kind: 'host', name: 'Another host (not listed)' },
];

/** What GET /api/settings sends as `host`: the detected setup, or the owner's pick. */
export function hostFor(choice: string): { id: string; kind: string; name: string; source: 'owner' | 'detected' } {
  const pick = HOST_CHOICES.find((h) => h.id === (choice === 'auto' ? 'self' : choice))!;
  return { ...pick, source: choice === 'auto' ? 'detected' : 'owner' };
}

export const TEXT_SETTINGS: Record<string, [string, string[] | null]> = {
  reportScheduleMode: ['report_schedule_mode', ['wall_clock', 'interval']],
  reportWallClockHours: ['report_wall_clock_hours', null],
  cpuDisplay: ['cpu_display', ['auto', 'panel', 'quota', 'host']],
  rulebookSource: ['rulebook_source', ['official', 'builtin']],
  hostChoice: ['host_choice', ['auto', ...HOST_CHOICES.map((h) => h.id)]],
};

/** BackupVerifier statuses (core analyze/BackupVerifier.java:27-31) and the files /srv/backups holds. */
export const BACKUP_FILES = [
  { file: 'ironvale-2026-10-31_03.00.zip', mtime: 1793415600, size_bytes: 9877585920, age_hours: 18.8, checked_at: '2026-10-31T03:06:30Z' },
  { file: 'ironvale-2026-10-30_03.00.zip', mtime: 1793329200, size_bytes: 9772728320, age_hours: 42.8, checked_at: '2026-10-30T03:06:12Z' },
  { file: 'ironvale-2026-10-29_03.00.zip', mtime: 1793242800, size_bytes: 9646899200, age_hours: 66.8, checked_at: '2026-10-29T03:05:54Z' },
];
/** This copy is the failed state: the zip ends early. Its next check says so. */
export const BROKEN_BACKUP = 'ironvale-2026-10-29_03.00.zip';
export const BACKUP_ROOT = '/srv/backups';

export const FS_ROOTS = [
  { path: '/srv/backups', label: 'backups', archive_count: 3 },
  { path: '/mnt/offsite', label: 'offsite', archive_count: 0 },
  { path: '/home/mc/server', label: 'server', archive_count: 0 },
];

export type FsEntry = { name: string; kind: 'dir' | 'file' | 'other'; archive: boolean; archive_count?: number; size_bytes?: number };
export const FS_TREE: Record<string, FsEntry[]> = {
  '/srv/backups': [
    { name: 'ironvale-2026-10-29_03.00.zip', kind: 'file', archive: true, size_bytes: 9646899200 },
    { name: 'ironvale-2026-10-30_03.00.zip', kind: 'file', archive: true, size_bytes: 9772728320 },
    { name: 'ironvale-2026-10-31_03.00.zip', kind: 'file', archive: true, size_bytes: 9877585920 },
    { name: 'notes.txt', kind: 'file', archive: false, size_bytes: 412 },
  ],
  '/mnt/offsite': [{ name: 'ironvale', kind: 'dir', archive: false, archive_count: 0 }],
  '/mnt/offsite/ironvale': [],
  '/home/mc/server': [
    { name: 'mods', kind: 'dir', archive: false, archive_count: 0 },
    { name: 'world', kind: 'dir', archive: false, archive_count: 0 },
    { name: 'server.properties', kind: 'file', archive: false, size_bytes: 1264 },
  ],
  '/home/mc/server/mods': [],
  '/home/mc/server/world': [],
};

/** Job names and labels from core jobs (common.yaml). */
export const JOBS: { name: string; label: string; owner: 'server' | 'world'; kind: string; state: string; runs: number; failures: number; last_ok_at?: string; last_error?: string; last_error_at?: string; line?: string }[] = [
  { name: 'ops-poll', label: 'Server watch', owner: 'server', kind: 'periodic', state: 'waiting', runs: 5712, failures: 0, last_ok_at: '2026-10-31T21:45:48Z' },
  { name: 'backup-poll', label: 'Backup check', owner: 'server', kind: 'periodic', state: 'waiting', runs: 441, failures: 0, last_ok_at: '2026-10-31T21:30:05Z' },
  { name: 'live-host', label: 'Host readings', owner: 'server', kind: 'periodic', state: 'running', runs: 11420, failures: 0, last_ok_at: '2026-10-31T21:45:57Z' },
  { name: 'log-scan', label: 'Log scan', owner: 'world', kind: 'periodic', state: 'waiting', runs: 1904, failures: 0, last_ok_at: '2026-10-31T21:45:30Z' },
  { name: 'activity-scan', label: 'Player activity', owner: 'world', kind: 'single_flight', state: 'waiting', runs: 88, failures: 0, last_ok_at: '2026-10-31T21:20:11Z' },
  { name: 'rulebook-check', label: 'Rulebook update check', owner: 'server', kind: 'periodic', state: 'waiting', runs: 31, failures: 0, last_ok_at: '2026-10-31T09:00:02Z' },
];

export const DATA_SOURCES = {
  live_at: '2026-10-31T21:45:57Z',
  ops_scan_at: '2026-10-31T21:45:48Z',
  issues_live_at: '2026-10-31T21:45:48Z',
  support_compose_at: '2026-10-30T18:12:40Z',
  full_report_at: '2026-10-31T15:00:03Z',
  next_scheduled_minutes: 314,
  ops_log_scan_sec: 30,
  ops_poll_sec: 15,
};

export const CONFIG = {
  auth_required: true,
  bind_exposed: false,
  dashboard_bind_host: '127.0.0.1',
  embedded: true,
  hostname: HOST,
  live_retention_hours: 24,
  live_sample_interval_sec: 5,
  mod_version: '1.0.0-beta.22',
  report_timeout_minutes: 10,
};

export type AuditRow = { at: string; event: string; actor: string; actorId?: string; role?: string; target?: string; detail?: string; ip: string; result: 'ok' | 'denied' | 'failed' };

/** Newest first, like the real log. */
export const AUDIT_SEED: AuditRow[] = [
  { at: '2026-10-31T21:12:09Z', event: 'settings_changed', actor: 'ella', actorId: 'acct_ella', role: 'owner', target: '/api/settings', detail: 'Changed backup_stale_hours', ip: '10.0.0.14', result: 'ok' },
  { at: '2026-10-31T20:58:41Z', event: 'login_ok', actor: 'sam_ops', actorId: 'acct_sam_ops', role: 'admin', ip: '10.0.0.22', result: 'ok' },
  { at: '2026-10-31T20:41:03Z', event: 'write_denied', actor: 'marlowe', actorId: 'acct_marlowe', role: 'viewer', target: '/api/backups/scan', detail: 'read_only_account', ip: '10.0.0.31', result: 'denied' },
  { at: '2026-10-31T19:30:17Z', event: 'backup_verified', actor: 'sam_ops', actorId: 'acct_sam_ops', role: 'admin', target: '/srv/backups/ironvale-2026-10-31_03.00.zip', detail: 'verified', ip: '10.0.0.22', result: 'ok' },
  { at: '2026-10-31T18:02:55Z', event: 'login_failed', actor: 'wtadmin2', ip: '203.0.113.50', result: 'failed' },
  { at: '2026-10-31T09:00:02Z', event: 'rulebook_update', actor: 'system', detail: 'Checked for a newer rulebook: already current', ip: '', result: 'ok' },
  { at: '2026-10-30T22:20:00Z', event: 'account_capabilities_changed', actor: 'ella', actorId: 'acct_ella', role: 'owner', target: 'sam_ops', detail: 'crashes.review, support.compose', ip: '10.0.0.14', result: 'ok' },
  { at: '2026-10-30T22:19:12Z', event: 'account_created', actor: 'ella', actorId: 'acct_ella', role: 'owner', target: 'sam_ops', ip: '10.0.0.14', result: 'ok' },
  { at: '2026-10-30T22:17:40Z', event: 'totp_enabled', actor: 'ella', actorId: 'acct_ella', role: 'owner', ip: '10.0.0.14', result: 'ok' },
];

/** The Internet use rows. Text from core OutboundCalls; hosts as the jar sends them. */
export const OUTBOUND_OFF_COPY = 'Turned off in Internet use';

export type RuleRow = {
  id: string;
  title: string;
  source: string;
  version: string;
  shows_on: string;
  on: boolean;
  needs_newer: boolean;
  waiting_for_data: boolean;
  replaced_by: null;
  note: string;
  last_matched_at: string | null;
};

const rule = (id: string, title: string, shows_on: string, note: string, last: string | null, extra: Partial<RuleRow> = {}): RuleRow => ({
  id,
  title,
  source: 'builtin',
  version: '2026.10.2',
  shows_on,
  on: true,
  needs_newer: false,
  waiting_for_data: false,
  replaced_by: null,
  note,
  last_matched_at: last,
  ...extra,
});

/** Sample last-seen times for a few issue rules; the rest have not shown up lately. */
const ISSUE_LAST_SEEN: Record<string, string> = {
  'issue.backup.stale': '2026-10-31T21:40:00Z',
  'issue.mod.client-on-server': '2026-10-31T20:12:00Z',
  'issue.lag.mspt-high': '2026-10-31T18:05:00Z',
  'issue.disk.fill-projected': '2026-10-30T09:30:00Z',
};

const ISSUE_RULES: RuleRow[] = ISSUE_RULES_MOCK.map((r) => rule(r.id, r.title, 'issues', '', ISSUE_LAST_SEEN[r.id] ?? null));

export const RULES_SEED: RuleRow[] = [
  ...ISSUE_RULES,
  rule('crash.mod.load-mixin-conflict', 'Two mods patch the same code', 'Crashes', 'Names both mods and the shared target.', '2026-10-28T04:11:09Z'),
  rule('crash.host.disk-full', 'The disk filled up', 'Crashes', 'Shown when the log ends with a write error and the disk is above 98%.', null),
  rule('crash.fml.missing-dependency', 'A mod is missing a dependency', 'Crashes', 'Names the mod and the one it needs.', '2026-10-30T22:03:41Z'),
  rule('advice.gc.heap-bound', 'Heap is the limit, not the CPU', 'Performance', 'Needs a Spark sample with garbage collection above 8%.', '2026-10-31T14:20:00Z', { waiting_for_data: true }),
  rule('advice.disk.days-until-full', 'Days until the disk is full', 'Overview', 'Needs seven days of disk readings.', '2026-10-31T21:40:00Z'),
  rule('advice.mod.client-on-server', 'A client-only mod is on the server', 'Mods', 'Shown for mods that only run on a player machine.', '2026-10-27T10:00:00Z'),
  rule('crash.mod.kotlin-missing-library', 'A Kotlin library is missing', 'Crashes', 'Needs WatchTower 1.1 or newer.', null, { needs_newer: true, version: '2026.11.0', source: 'official' }),
];

export const PACK_SWITCHES: { key: string; on: boolean }[] = [
  { key: 'pack.crash.known-mods', on: true },
  { key: 'pack.advice.gc', on: true },
];
