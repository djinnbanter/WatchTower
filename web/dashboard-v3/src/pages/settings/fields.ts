import { HOST_COPY } from './hostChoice';
import type { FieldSpec } from './types';

const s = (key: string, label: string, panel: FieldSpec['panel'], group: string, help: string, x: Partial<FieldSpec> = {}): FieldSpec =>
  ({ key, label, help, kind: 'switch', panel, group, ...x });
const n = (key: string, label: string, panel: FieldSpec['panel'], group: string, help: string, unit: string, min: number, max: number, x: Partial<FieldSpec> = {}): FieldSpec =>
  ({ key, label, help, kind: 'number', unit, min, max, panel, group, ...x });
const t = (key: string, label: string, panel: FieldSpec['panel'], group: string, help: string, unit?: string): FieldSpec =>
  ({ key, label, help, kind: 'text', readOnly: true, panel, group, ...(unit ? { unit } : {}) });

const SERVER = 'This server';
const SPARK = 'Spark';

/**
 * Every form field, in page order. Bounds are the ones ConfKeys.java registers (the server clamps to them).
 * Copy follows DeskSettings.dc.html (ST9 to ST15); bounds follow ConfKeys, not the board, because Java clamps silently.
 * Left out on purpose: rulebook_updates (the board draws no switch for it; Internet use carries it, OutboundCalls.java:50).
 */
export const FIELDS: readonly FieldSpec[] = [
  t('hostname', 'Server name', 'general', SERVER, 'The hostname WatchTower reports.'),
  t('dashboard_port', 'Dashboard port', 'general', SERVER, 'To change it, edit watchtower-common.toml and restart the server. Keep it on localhost or reach it through an SSH tunnel; do not open it to the internet.'),
  t('lookback_hours', 'Look back', 'general', SERVER, 'How far back the Overview and the issue checks read.', 'hours'),
  s('update_check', 'Check for WatchTower updates', 'general', 'Dashboard', 'Looks for a newer WatchTower release. It only tells you; nothing is downloaded.', { ownerOnly: true }),
  s('metrics_context_banner', 'Context line above live charts', 'general', 'Dashboard', 'A short line that says what else was going on, such as a restart or a mod change.'),

  n('tps_warn', 'TPS warning', 'monitoring', 'What counts as lag', 'Raise a lag issue when TPS stays under this.', 'TPS', 1, 20, { decimal: true }),
  n('mspt_warn', 'Tick time warning', 'monitoring', 'What counts as lag', 'Raise a lag issue when tick time stays over this.', 'ms', 1, 500, { decimal: true }),
  { key: 'cpu_display', label: 'CPU number', help: 'How the CPU figure on Overview is shown. It does not change what is measured.', kind: 'select', panel: 'monitoring', group: 'What counts as lag', options: [
    { value: 'auto', label: 'Automatic' }, { value: 'host', label: 'Share of the whole machine' },
    { value: 'quota', label: 'Share of your allocated cores' }, { value: 'panel', label: 'The way the host panel shows it' }] },
  n('ops_log_scan_sec', 'Log scan', 'monitoring', 'How often WatchTower looks', 'How often logs/latest.log is read. The issue checks run straight after each scan.', 'seconds', 15, 3600),
  n('ops_poll_sec', 'Extra crash check', 'monitoring', 'How often WatchTower looks', 'How often the crash folder is checked while someone has the dashboard open.', 'seconds', 15, 3600),
  s('baseline_auto_capture', 'Save a baseline on its own', 'monitoring', 'Baseline', 'Saves a new baseline after a calm week with no crashes.'),
  n('baseline_regression_threshold_pct', 'Call it worse after', 'monitoring', 'Baseline', 'Flag a metric on Insights when it is this much worse than the baseline.', '% worse', 1, 100, { decimal: true }),

  t('backup_dir', 'Backup folder', 'backups', 'Where backups are', 'Change it, or add more folders, on the Backups page.'),
  t('backup_dirs', 'Other folders', 'backups', 'Where backups are', 'Extra places WatchTower looks for backups.'),
  n('backup_stale_hours', 'Backup is late after', 'backups', 'When a backup is late', 'Raise an issue when the newest backup is older than this.', 'hours', 1, 720),
  { key: 'host_choice', label: HOST_COPY.label, help: HOST_COPY.help, kind: 'select', panel: 'general', group: SERVER },

  n('disk_warn_pct', 'Disk use warning', 'alerts', 'Disk', 'Raise an issue when the server disk is this full.', '% full', 50, 99),
  n('disk_fill_warn_days', 'Disk runway warning', 'alerts', 'Disk', 'Raise an issue when the disk will fill within this many days at the current rate.', 'days', 1, 365),
  n('disk_io_latency_warn_ms', 'Slow disk warning', 'alerts', 'Disk', 'Raise an issue when a disk write takes longer than this.', 'ms', 1, 5000, { decimal: true }),
  s('chunk_write_pressure_enabled', 'Chunk write pressure', 'alerts', 'Chunk saving', 'Raise an issue when region files keep growing scan after scan.'),
  n('chunk_write_growth_chunks', 'New chunks per scan', 'alerts', 'Chunk saving', 'How many new chunks in one scan count as heavy.', 'chunks', 8, 2000, { needs: 'chunk_write_pressure_enabled' }),
  n('chunk_write_sustained_scans', 'Heavy scans in a row', 'alerts', 'Chunk saving', 'How many heavy scans in a row before an issue opens.', 'scans', 1, 30, { needs: 'chunk_write_pressure_enabled' }),

  s('modrinth_auto_scan_on_mod_changes', 'Look up again when mods change', 'integrations', 'Modrinth', 'Runs a lookup right after the mods folder changes.', { needs: 'modrinth_lookup' }),
  s('spark_enabled', 'Use Spark', 'integrations', SPARK, 'Read Spark profiles and show them in WatchTower.'),
  s('spark_auto_capture_on_lag', 'Start a profile during lag', 'integrations', SPARK, 'When the server lags, start a Spark profile so the cause is on record.', { needs: 'spark_enabled' }),
  n('spark_auto_capture_window_sec', 'Profile length', 'integrations', SPARK, 'How long each automatic profile runs.', 'seconds', 5, 300, { needs: 'spark_auto_capture_on_lag' }),
  n('spark_auto_capture_cooldown_sec', 'Wait before the next one', 'integrations', SPARK, 'After a profile, wait this long before starting another.', 'seconds', 60, 86400, { needs: 'spark_auto_capture_on_lag' }),
];

/** Panel notes that never change. Disk, Spark and the backup note depend on live data (pageModel.groupNote). */
export const GROUP_NOTES: Readonly<Record<string, string>> = {
  [SERVER]: 'Read only. They come from the server’s own config.',
  'What counts as lag': 'Over 50 ms a tick, the server cannot keep 20 TPS.',
  'How often WatchTower looks': 'Faster means fresher pages and a little more work for the server.',
  Baseline: 'A normal week to compare against, shown on Insights.',
  'Chunk saving': 'Catches the world growing faster than the disk can save it.',
  Modrinth: 'WatchTower sends file hashes and mod ids to look up mods. It never downloads or swaps a jar. Mod pages also show their pictures, which your browser loads from Modrinth and the sites the mod author used.',
};

/** What a disabled field says instead of its help (board: "Turn on ... to use this."), by the switch it waits for. */
export const NEEDS_HELP: Readonly<Record<string, string>> = {
  chunk_write_pressure_enabled: 'Turn on chunk write pressure to use this.',
  modrinth_lookup: 'Turn on Modrinth lookup in Internet use to use this.',
  spark_enabled: 'Turn on Use Spark to use this.',
  spark_auto_capture_on_lag: 'Turn on automatic profiles to use this.',
};

export const fieldsFor = (panel: FieldSpec['panel']): FieldSpec[] => FIELDS.filter((f) => f.panel === panel);
