import type { TomlFormField } from './tomlForm';

export type ModsConfigListFile = {
  path: string;
  size: number;
  mtime: number;
  has_backup: boolean;
  secret_hint: boolean;
  /** Mod that owns the file, when the server could tell from the jar. Optional. */
  owner_mod_id?: string | null;
};

export type ModsConfigListResponse = {
  files: ModsConfigListFile[];
};

export type ModsConfigReadResult = {
  path: string;
  content: string;
  mtime: number;
  size: number;
  secret_hint: boolean;
  editor: 'form' | 'raw';
  fields?: TomlFormField[];
  parse_warnings: string[];
};

export type ModsConfigSaveResult = {
  path: string;
  mtime: number;
  size: number;
  backup_path?: string;
};

export type ModsConfigUndoResult = {
  path: string;
  mtime: number;
  size: number;
  restored_from: string;
};

export type ModMutateKind = 'swap' | 'batch' | 'enable' | 'disable' | 'quarantine' | 'undo';

export type ModMutateJobState =
  | 'queued'
  | 'fetching'
  | 'verifying'
  | 'checking'
  | 'backing_up'
  | 'applying'
  | 'done'
  | 'failed'
  | 'cancelled'
  | string;

export type ModWorldRisk = {
  high?: boolean;
  level?: string;
  reasons?: string[];
};

export type ModMutateStatus = {
  busy: boolean;
  job_id?: string;
  kind?: string;
  state?: string;
  actor?: string;
  actor_id?: string;
  mod_id?: string;
  needs_restart: boolean;
  needs_restart_detail?: {
    active: boolean;
    jars: string[];
  };
  live_server: boolean;
};

export type ModMutateVersionFile = {
  filename?: string;
  url?: string;
  primary?: boolean;
  size?: number;
  hashes?: {
    sha512?: string;
    sha1?: string;
  };
};

export type ModMutateVersion = {
  id: string;
  version_number: string;
  name?: string;
  version_type?: string;
  changelog?: string;
  date_published?: string;
  downloads?: number;
  loaders?: string[];
  game_versions?: string[];
  impact_fingerprint?: string;
  files?: ModMutateVersionFile[];
};

export type ModMutateVersionsResponse = {
  project_id: string;
  mod_id?: string;
  versions: ModMutateVersion[];
  /** Set when the list was cut at the server's cap (all=1 only). Not in the wire contract yet. */
  truncated?: boolean;
};

export type ModMutateJobStep = {
  mod_id?: string;
  jar_basename?: string;
  project_id?: string;
  version_id?: string;
  state?: string;
  error?: string;
  error_code?: string;
  backup_id?: string;
};

export type ModMutateRequirementProblem = {
  kind?: string;
  source_mod_id?: string;
  source_name?: string;
  source_version?: string;
  target_mod_id?: string;
  target_name?: string;
  required_range?: string;
  installed_version?: string;
  message?: string;
};

export type ModMutateSuggestedAddition = {
  mod_id?: string;
  display_name?: string;
  jar_basename?: string;
  current_version?: string;
  project_id?: string;
  version_id?: string;
  version_number?: string;
  impact_fingerprint?: string;
  needed_by?: string[];
};

export type ModMutateJob = {
  id: string;
  kind: string;
  state: ModMutateJobState;
  created_at?: string;
  updated_at?: string;
  actor_id?: string;
  actor_name?: string;
  mod_id?: string;
  jar_basename?: string;
  project_id?: string;
  version_id?: string;
  backup_id?: string;
  impact_fingerprint?: string;
  continue_on_failure?: boolean;
  error?: string;
  error_code?: string;
  steps?: ModMutateJobStep[];
  requirements_problems?: ModMutateRequirementProblem[];
  suggested_additions?: ModMutateSuggestedAddition[];
};

export type ModMutateStartResponse = {
  ok: boolean;
  job_id: string;
  state: ModMutateJobState;
  job?: ModMutateJob;
};

export type ModDisableResult = {
  ok: boolean;
  jar_before?: string;
  jar_after?: string;
  world_risk?: ModWorldRisk;
};

export type ModTreeNode = {
  mod_id: string;
  mandatory: boolean;
  type?: string;
  display_name?: string;
  version?: string;
  side_score?: string;
  is_mcreator?: boolean;
  loader_hint?: string;
  children: ModTreeNode[];
};

export type ModTreeResponse = {
  mod_id: string;
  source: string;
  side_score?: string;
  dependents?: ModTreeNode | ModTreeNode[];
  dependencies?: ModTreeNode | ModTreeNode[];
};

export type ModForensicsStatus = {
  config: {
    mod_forensics_scan: boolean;
    corrupt_jar_walk: boolean;
    index_on_report: boolean;
    mods_deep_on_jar_change: boolean;
    mods_deep_seed_on_boot: boolean;
    mods_deep_max_jars_per_wake: number;
    stderr_paths?: string;
  };
  index: {
    state: string;
    built_at?: string;
    jar_count: number;
    entry_count: number;
    stale: boolean;
  };
  last_report_scan?: {
    at?: string;
    corrupt_jars: number;
    config_issues: number;
    stderr_merged: boolean;
  };
  mods_deep?: Record<string, unknown>;
  mods_deep_job?: Record<string, unknown>;
  mods_deep_running: boolean;
};

export type ModForensicsConfigHealth = {
  scanned_at: string;
  refreshing: boolean;
  issues: Array<{
    mod_id: string;
    path: string;
    reason: string;
    severity: string;
  }>;
};

export type ModForensicsClassMatch = {
  mod_id?: string;
  jar: string;
  inner_path?: string;
  class_name?: string;
  nested_path?: string;
  source?: string;
};

export type ModForensicsClassResult = {
  query?: string;
  state?: string;
  refreshing?: boolean;
  from_cache?: boolean;
  index_built_at?: string;
  truncated?: boolean;
  jar_count?: number;
  entry_count?: number;
  message?: string;
  matches: ModForensicsClassMatch[];
};

export type ModForensicsPackageMatch = {
  mod_id?: string;
  jar: string;
  match_count?: number;
  package_path?: string;
  package?: string;
  nested_path?: string;
  source?: string;
};

export type ModForensicsPackageResult = {
  package?: string;
  mode?: string;
  query?: string;
  state?: string;
  refreshing?: boolean;
  from_cache?: boolean;
  index_built_at?: string;
  truncated?: boolean;
  jar_count?: number;
  entry_count?: number;
  message?: string;
  matches: ModForensicsPackageMatch[];
};

export type ModForensicsCorruptResult = {
  corrupt_count: number;
  corrupt: Array<{
    path?: string;
    reason?: string;
    detail?: string;
    mod_id?: string;
    source?: string;
    jar?: string;
    error?: string;
  }>;
  refreshing?: boolean;
};

export type ModScanResult = {
  scanned_at: string;
  mod_error_count: number;
  running_mod_count: number;
  mod_log_errors: unknown[];
  running_mods: unknown[];
  kubejs_failures: unknown[];
  refreshing: boolean;
};

export type ModrinthScanStartResult = {
  status: string;
  running: boolean;
  enabled: boolean;
  stage?: string;
  stage_label?: string;
  error?: string;
};

export type ModUpdatePlanStep = {
  mod_id: string;
  display_name?: string;
  project_id?: string;
  from_version?: string;
  to_version?: string;
  version_id?: string;
  jar?: string;
  added_automatically?: boolean;
  needed_by?: string[];
  why?: string;
  impact_fingerprint?: string;
};

export type ModUpdatePlanGroup = {
  id: string;
  status: 'ready' | 'blocked';
  label?: string;
  seed_mod_ids: string[];
  steps: ModUpdatePlanStep[];
  reason?: string;
  problems?: string[];
};

export type ModUpdatePlan = {
  computed_at?: string;
  groups: ModUpdatePlanGroup[];
  mod_to_group?: Record<string, string>;
};

export type ModUpdateSelectionPlan = {
  ok: boolean;
  status: 'ready' | 'blocked';
  steps: ModUpdatePlanStep[];
  reason?: string;
  problems?: string[];
};
