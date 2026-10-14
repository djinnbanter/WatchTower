type FormState = Record<string, unknown>;

/** Snake keys that participate in dirty tracking / Save. */
export const EDITABLE_KEYS = [
  'update_check',
  'metrics_context_banner',
  'cpu_display',
  'tps_warn',
  'mspt_warn',
  'ops_poll_sec',
  'ops_log_scan_sec',
  'baseline_auto_capture',
  'baseline_regression_threshold_pct',
  'spark_enabled',
  'spark_auto_capture_on_lag',
  'spark_auto_capture_window_sec',
  'spark_auto_capture_cooldown_sec',
  'modrinth_lookup',
  'modrinth_auto_scan_on_mod_changes',
  'disk_warn_pct',
  'disk_fill_warn_days',
  'disk_io_latency_warn_ms',
  'chunk_write_pressure_enabled',
  'chunk_write_growth_chunks',
  'chunk_write_sustained_scans',
  'backup_stale_hours',
  'report_retention_days',
  'report_retention_count',
] as const;

/** Live POST /api/settings only accepts camelCase write keys. */
export function toSettingsWritePayload(form: FormState): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  const map: Record<string, string> = {
    update_check: 'updateCheck',
    metrics_context_banner: 'metricsContextBanner',
    cpu_display: 'cpuDisplay',
    tps_warn: 'tpsWarn',
    mspt_warn: 'msptWarn',
    ops_poll_sec: 'opsPollSec',
    ops_log_scan_sec: 'opsLogScanSec',
    modrinth_lookup: 'modrinthLookup',
    modrinth_auto_scan_on_mod_changes: 'modrinthAutoScanOnModChanges',
    spark_enabled: 'sparkEnabled',
    spark_auto_capture_on_lag: 'sparkAutoCaptureOnLag',
    spark_auto_capture_window_sec: 'sparkAutoCaptureWindowSec',
    spark_auto_capture_cooldown_sec: 'sparkAutoCaptureCooldownSec',
    baseline_auto_capture: 'baselineAutoCapture',
    baseline_regression_threshold_pct: 'baselineRegressionThresholdPct',
    disk_warn_pct: 'diskWarnPct',
    disk_fill_warn_days: 'diskFillWarnDays',
    disk_io_latency_warn_ms: 'diskIoLatencyWarnMs',
    chunk_write_pressure_enabled: 'chunkWritePressureEnabled',
    chunk_write_growth_chunks: 'chunkWriteGrowthChunks',
    chunk_write_sustained_scans: 'chunkWriteSustainedScans',
    backup_stale_hours: 'backupStaleHours',
    report_retention_days: 'reportRetentionDays',
    report_retention_count: 'reportRetentionCount',
  };
  for (const [snake, camel] of Object.entries(map)) {
    if (form[snake] !== undefined) out[camel] = form[snake];
    if (form[camel] !== undefined) out[camel] = form[camel];
  }
  return out;
}

export function pickEditable(form: FormState): FormState {
  const out: FormState = {};
  for (const k of EDITABLE_KEYS) {
    if (form[k] !== undefined) out[k] = form[k];
  }
  return out;
}

export function formsEqual(a: FormState, b: FormState): boolean {
  for (const k of EDITABLE_KEYS) {
    if (JSON.stringify(a[k]) !== JSON.stringify(b[k])) return false;
  }
  return true;
}
