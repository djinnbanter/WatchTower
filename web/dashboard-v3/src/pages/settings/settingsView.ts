import type { WireConfig, WireOutbound, WireSettings, WireStorage, WireUpdateCheck } from '../../api/wire.gen';
import { clock } from '../../storage/clock';
import { choicesFor, isProblem, pendingLine, statusFor, type StorageDoc } from '../../storage/storage-view';
import { FIELDS } from './fields';
import { HOST_AUTO, hostChoicesOf, hostOf } from './hostChoice';
import type { FieldSpec, FormPanel, InternetRow, InternetView, PanelAccess, SectionId, SettingsForm, StorageSection, TileGroup, Validation } from './types';

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const str = (v: unknown): string => (typeof v === 'string' ? v.trim() : '');

export const ONLY_OWNER_CHANGE = 'Only the owner can change these.';
export const SAVE_FAILED = 'Could not save. Nothing was changed.';
export const BIND_WIKI_SLUG = 'Security-and-Access';

/** Snake keys that save with the form. All 26 v2 sent, in v2 order (SettingsRoutes.java:254-373 reads them). */
export const EDITABLE_KEYS = [
  'update_check', 'metrics_context_banner', 'cpu_display', 'tps_warn', 'mspt_warn', 'ops_poll_sec', 'ops_log_scan_sec',
  'baseline_auto_capture', 'baseline_regression_threshold_pct', 'spark_enabled', 'spark_auto_capture_on_lag',
  'spark_auto_capture_window_sec', 'spark_auto_capture_cooldown_sec', 'modrinth_auto_scan_on_mod_changes',
  'rulebook_updates', 'disk_warn_pct', 'disk_fill_warn_days', 'disk_io_latency_warn_ms', 'chunk_write_pressure_enabled',
  'chunk_write_growth_chunks', 'chunk_write_sustained_scans', 'backup_stale_hours', 'report_retention_days',
  'report_retention_count', 'issue_keep_resolved_days', 'host_choice',
] as const;

/** What the program ships with (ConfKeys.java defaults). A key the server did not send reads as its default. */
const DEFAULTS: Readonly<Record<string, boolean | number | string>> = {
  update_check: false, metrics_context_banner: true, cpu_display: 'auto', tps_warn: 18, mspt_warn: 50, ops_poll_sec: 60,
  ops_log_scan_sec: 60, baseline_auto_capture: true, baseline_regression_threshold_pct: 10, spark_enabled: true,
  spark_auto_capture_on_lag: false, spark_auto_capture_window_sec: 45, spark_auto_capture_cooldown_sec: 900,
  modrinth_auto_scan_on_mod_changes: false, rulebook_updates: true, disk_warn_pct: 85,
  disk_fill_warn_days: 14, disk_io_latency_warn_ms: 50, chunk_write_pressure_enabled: true, chunk_write_growth_chunks: 48,
  chunk_write_sustained_scans: 3, backup_stale_hours: 24, report_retention_days: 90, report_retention_count: 30,
  issue_keep_resolved_days: 30, host_choice: 'auto',
};

/** DeskSettings tile groups. Rulebook updates live in About. Internet use is the one extra, owner only. */
const GROUPS: Record<string, string[]> = {
  Server: ['general', 'monitoring', 'alerts', 'integrations', 'backups', 'storage', 'data_kept', 'internet'],
  People: ['account', 'accounts', 'security', 'audit'],
  'This dashboard': ['appearance', 'about'],
};
const LEADS: Record<string, [string, string, string[]]> = {
  general: ['General', 'This server and how the dashboard is reached.', ['update_check', 'metrics_context_banner']],
  monitoring: ['Monitoring', 'What counts as lag and how often WatchTower looks.', ['tps_warn', 'mspt_warn', 'ops_log_scan_sec']],
  alerts: ['Alerts', 'Which problems WatchTower raises as issues, and when. One switch for each alert.', ['disk_warn_pct', 'disk_fill_warn_days', 'chunk_write_pressure_enabled']],
  integrations: ['Integrations', 'Modrinth and Spark. Both are optional, and both only read.', ['modrinth_auto_scan_on_mod_changes', 'spark_enabled', 'spark_auto_capture_on_lag']],
  backups: ['Backups', 'Where your backups are and when one counts as late. WatchTower never makes or deletes backups.', ['backup_stale_hours']],
  storage: ['Database', 'Where WatchTower keeps its own records: JSON files or one database file.', []],
  data_kept: ['Data kept', 'How long WatchTower keeps history, saved files, issues and charts, and how much space they use.', []],
  internet: ['Internet use', 'What WatchTower may call out to. Every call starts off, and only the owner can turn one on.', []],
  account: ['Your account', 'Your name, your role, your Minecraft player, your password and two-step sign-in.', []],
  security: ['Security', 'Your password and two-step sign-in.', []],
  accounts: ['Accounts', 'Who can sign in to this dashboard, and what each person can do.', []],
  audit: ['Audit log', 'Every sign-in and every change made through the dashboard, newest first.', []],
  appearance: ['Appearance', 'How the dashboard looks for you.', []],
  about: ['About', 'This copy of WatchTower, its updates and its rulebook.', []],
};

export const SETTINGS_TILES: TileGroup[] = Object.entries(GROUPS).map(([name, ids]) => ({
  name,
  tiles: ids.map((id) => ({ id, title: LEADS[id]![0], lead: LEADS[id]![1], keys: LEADS[id]![2] })),
}));

const FORM_PANELS: readonly string[] = ['general', 'monitoring', 'backups', 'alerts', 'integrations'];
export const isFormPanel = (p: string | undefined): p is FormPanel => !!p && FORM_PANELS.includes(p);

/** Who can open a panel. Accounts and Internet use are owner only (AuthRoutes.java:43, OutboundRoutes.java:66); the audit log refuses a viewer (DashboardAuthHttp.java:1035). */
export function panelAccess(panel: string, role: string | undefined): PanelAccess {
  if ((panel === 'accounts' || panel === 'internet') && role !== 'owner') return 'owner_only';
  if (panel === 'audit' && role === 'viewer') return 'admin_only';
  return 'open';
}

/** The page model for `?tab=settings`: the tile grid with no panel, else one section. T8 builds on this. */
export function settingsPageModel(params: { panel?: SectionId }, session: { role?: string } | null | undefined) {
  const id = params.panel;
  const [title, lead] = id ? LEADS[id]! : ['Settings', 'Changes on a tile save with the bar at the bottom.'];
  return {
    home: !id,
    panel: id,
    title,
    lead,
    formPanel: isFormPanel(id) ? id : null,
    access: id ? panelAccess(id, session?.role) : ('open' as PanelAccess),
    documentTitle: id ? `${title}, Settings, WatchTower` : 'Settings, WatchTower',
  };
}

const CPU = ['auto', 'panel', 'quota', 'host'];
/** The four words the server reads for CPU_DISPLAY; anything else means auto (ReportConfig.java:545). */
export const cpuDisplayChoice = (v: unknown): string => {
  const w = str(v).toLowerCase();
  return CPU.includes(w) ? w : 'auto';
};

const sameType = (a: unknown, b: unknown) => typeof a === typeof b;

/** The form from a settings read. A key the server did not send takes its default, so no field is undefined. */
export function formFromSettings(settings: Partial<WireSettings> | null | undefined): SettingsForm {
  const s = rec(settings);
  const form: SettingsForm = {};
  for (const k of EDITABLE_KEYS) {
    const d = DEFAULTS[k]!;
    const v = s[k];
    form[k] = sameType(v, d) && (typeof v !== 'number' || Number.isFinite(v)) ? v : d;
  }
  form.modrinth_lookup = s.modrinth_lookup === true;
  form.cpu_display = cpuDisplayChoice(form.cpu_display);
  for (const f of FIELDS) if (f.readOnly) form[f.key] = s[f.key] ?? '';
  form.rulebook_source = str(s.rulebook_source);
  form.host_choice = str(form.host_choice).trim().toLowerCase() || HOST_AUTO;
  form.host_choices = hostChoicesOf(s.host_choices);
  form.host = hostOf(s.host);
  return form;
}

/** The keys whose value differs from the base. */
export function diffForm(base: SettingsForm, form: SettingsForm): string[] {
  return EDITABLE_KEYS.filter((k) => JSON.stringify(base[k]) !== JSON.stringify(form[k]));
}

const camel = (k: string) => k.replace(/_([a-z])/g, (_, c: string) => c.toUpperCase());

/** The body POST /api/settings reads: camelCase keys (SettingsRoutes.java:254-373). Pass `only` to send just the changed keys. */
export function toSettingsWritePayload(form: SettingsForm, only?: readonly string[]): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const k of only ?? EDITABLE_KEYS) {
    const v = form[k];
    if (v === undefined || v === null || !(EDITABLE_KEYS as readonly string[]).includes(k)) continue;
    out[camel(k)] = k === 'cpu_display' ? cpuDisplayChoice(v) : k === 'issue_keep_resolved_days' ? Number(v) : v;
  }
  return out;
}

/** Turning rulebook updates on also picks the official source, so books do not download and never load (RulebookSettingsKeys.java:30). A source the owner already set stays. */
export function withRulebookSource(payload: Record<string, unknown>, before: SettingsForm, known = true): Record<string, unknown> {
  if (!known || payload.rulebookUpdates !== true || before.rulebook_updates === true) return payload;
  const src = str(before.rulebook_source).toLowerCase();
  return src === '' || src === 'official' || src === 'builtin' ? { ...payload, rulebookSource: 'official' } : payload;
}

/** A field is off until the switch it needs is on, and the switch it needs is on too (Spark profile length needs automatic profiles, which need Use Spark). */
export function fieldDisabled(spec: FieldSpec, form: SettingsForm): boolean {
  if (!spec.needs) return false;
  if (form[spec.needs] !== true) return true;
  const up = FIELDS.find((f) => f.key === spec.needs);
  return !!up && fieldDisabled(up, form);
}

/** Checks typed text against the field's bounds. The error is the sentence to show. */
export function validateField(spec: FieldSpec, text: string): Validation {
  const t = text.trim();
  const v = Number(t);
  const range = `${spec.min ?? 0} to ${spec.max ?? 0}`;
  if (t === '' || !Number.isFinite(v)) return { ok: false, error: `Use a number from ${range}.` };
  if (!spec.decimal && !Number.isInteger(v)) return { ok: false, error: `Use a whole number from ${range}.` };
  if ((spec.min !== undefined && v < spec.min) || (spec.max !== undefined && v > spec.max)) return { ok: false, error: `Use a number from ${range}.` };
  return { ok: true, value: v };
}

/** One line under a tile, for the two tiles that have facts to show. */
export function tileSummary(id: string, form: SettingsForm): string {
  if (id === 'general' && form.hostname) return `${str(form.hostname)}. The dashboard is on port ${String(form.dashboard_port)}.`;
  if (id === 'backups' && form.backup_dir) return `Backups are read from ${str(form.backup_dir)}.`;
  return '';
}

// ---------- Internet use ----------

/** Plain names for the calls the server declares (OutboundCalls). An unknown name shows as sent. */
const LABELS: Record<string, string> = {
  'modrinth-file': 'Download mod files from Modrinth',
  'modrinth-lookup': 'Look up your mods on Modrinth',
  'spark-bytebin': 'Import a Spark link',
  'update-check': 'Check for a new WatchTower release',
  rulebook: 'Fetch rulebook updates',
  'mod-metadata': 'Read mod version details from Modrinth',
  'player-avatars': 'Show player heads',
  'backup-s3': 'Check backups in cloud storage',
};

const hostOnly = (h: string) => h.replace(/^[a-z]+:\/\//i, '').split(/[/?#]/)[0] ?? '';

/** One row per conf key. Two calls can share a key (file download and version details), so one switch covers both (OutboundRoutes.java:77-87). */
export function internetRows(doc: Partial<WireOutbound> | null | undefined): InternetRow[] {
  const rows: InternetRow[] = [];
  const byKey = new Map<string, InternetRow>();
  for (const raw of Array.isArray(doc?.calls) ? doc.calls : []) {
    const c = rec(raw);
    const key = str(c.conf_key);
    const name = str(c.name);
    if (!key || !name) continue;
    const label = LABELS[name] ?? name;
    const seen = byKey.get(key);
    if (seen) {
      seen.alsoFor.push(label);
      seen.on = seen.on || c.on === true;
      continue;
    }
    const hosts = (Array.isArray(c.hosts) ? c.hosts : []).map((h) => hostOnly(str(h))).filter(Boolean);
    const row: InternetRow = { key, label, on: c.on === true, alsoFor: [], sends: str(c.sends), hostText: hosts.join(', ') || 'Set in watchtower.conf' };
    byKey.set(key, row);
    rows.push(row);
  }
  return rows;
}

/** The Internet use tile line: what is on by name (the first three), then how many others are off. Short labels, not the long switch text. */
const SHORT: Record<string, string> = {
  MODRINTH_LOOKUP: 'Modrinth lookup',
  RULEBOOK_UPDATES: 'Rulebook updates',
  UPDATE_CHECK: 'Update check',
  MOD_MUTATE_ENABLED: 'Mod downloads',
  SPARK_BYTEBIN_IMPORT: 'Spark import',
  PLAYER_AVATARS: 'Player heads',
};
export function internetStateLine(rows: ReadonlyArray<Pick<InternetRow, 'key' | 'label' | 'on'>>): string {
  if (rows.length === 0) return '';
  const on = rows.filter((r) => r.on);
  const off = rows.length - on.length;
  if (on.length === 0) return `All ${rows.length} internet calls are off.`;
  if (off === 0) return `All ${rows.length} internet calls are on.`;
  const shown = on.slice(0, 3).map((r) => `${SHORT[r.key] ?? r.label} on`);
  if (on.length > 3) shown.splice(2, 1, `${on.length - 2} more on`);
  return `${shown.join(', ')}, ${off} ${off === 1 ? 'other' : 'others'} off.`;
}

export function internetView(role: string | undefined, doc: Partial<WireOutbound> | undefined, error?: unknown): InternetView {
  if (role !== 'owner' || (error && (error as { status?: number }).status === 403)) return { kind: 'owner_only', text: ONLY_OWNER_CHANGE };
  if (error) return { kind: 'failed' };
  if (!doc) return { kind: 'loading' };
  const rows = internetRows(doc);
  return { kind: 'list', rows, summary: `${rows.filter((r) => r.on).length} of ${rows.length} on`, offCopy: str(doc.off_copy) };
}

/** The body POST /api/settings takes for Internet use. */
export const internetBody = (changes: Record<string, boolean>) => ({ internetUse: { ...changes } });

/** A failed save in plain words. 403 `owner_required` is the owner sentence; the server's own sentence wins, else one plain line (SettingsRoutes.java:171-179, 411-415). */
export function settingsWriteError(err: unknown): string {
  const e = err as { status?: number; code?: string; body?: string } | null;
  let body: Rec = {};
  try {
    body = rec(JSON.parse(e?.body ?? ''));
  } catch {
    /* not JSON */
  }
  const said = str(body.error);
  if (e?.status === 403 && (said === 'owner_required' || e.code === 'owner_required')) return ONLY_OWNER_CHANGE;
  const sentence = str(body.message);
  return /\s/.test(said) ? said : /\s/.test(sentence) ? sentence : SAVE_FAILED;
}

// ---------- storage and about ----------

const MOVE = { sqlite: 'the database', json: 'JSON files' } as const;

/** The Settings storage section, reusing the banner helpers in storage-view.ts. Writes are owner only (StorageRoutes.java:56-62). */
export function storageView(doc: WireStorage, role: string | undefined, timeZone?: string, now: Date = new Date()): StorageSection {
  const d = doc as StorageDoc;
  const engine = d.engine === 'sqlite' ? 'sqlite' : 'json';
  const switchTo = engine === 'sqlite' ? 'json' : 'sqlite';
  const problem = isProblem(d);
  const pending = d.pending ?? null;
  const moved = d.lastMove;
  let blocked: string | null = null;
  if (pending) blocked = 'A switch is already waiting for the next restart. Cancel it first.';
  else if (d.recoveryPending) blocked = 'A recovery is already waiting for the next restart.';
  else if (problem) blocked = 'The database has a problem. Use the recovery buttons instead.';
  else if (switchTo === 'sqlite' && !d.sqliteAvailable) blocked = `The database cannot run on this server.${d.sqliteUnavailableReason ? ` ${d.sqliteUnavailableReason}` : ''}`;
  const choices = (d.fullDetailChoices ?? []).map((hours) => ({
    hours,
    label: `${hours / 24} ${hours === 24 ? 'day' : 'days'}`,
    active: hours === d.fullDetailHours,
    pending: hours === d.fullDetailPendingHours,
  }));
  const when = moved?.at ? clock(moved.at, timeZone, now) : null;
  return {
    engine,
    engineLabel: engine === 'sqlite' ? 'Database (SQLite)' : 'JSON files',
    problem,
    pendingLine: pending ? `Switching to ${MOVE[switchTo]} at the next restart.` : null,
    recoveryLine: pendingLine(d.recoveryPending ?? undefined),
    canChange: role === 'owner',
    switchBlocked: blocked,
    switchTo,
    switchLabel: `Switch to ${MOVE[switchTo]}`,
    canCancel: !!pending,
    detail: { locked: engine !== 'sqlite', choices },
    lastMove: moved?.message ? `${moved.ok === false ? 'Failed' : 'Done'}${when ? ` at ${when}` : ''}: ${moved.message}` : null,
  };
}

export { choicesFor, statusFor };

/** The bind warning from the config read (SettingsRoutes.java:102), as v2's `bindExposedCopy` words it. */
export function bindWarning(config: Partial<WireConfig> | null | undefined, port?: unknown): { show: boolean; text: string; wikiSlug: string } {
  const n = typeof port === 'number' ? port : NaN;
  const lead = Number.isInteger(n) && n >= 1 && n <= 65535 ? `Port ${n}` : 'The dashboard port';
  return { show: config?.bind_exposed === true, text: `${lead} is bound on all interfaces. Do not expose it to the open internet. Use localhost or an SSH tunnel.`, wikiSlug: BIND_WIKI_SLUG };
}

/** The About update sentence. A beta that is not published yet is not an offline problem. */
export function updateSentence(u: Partial<WireUpdateCheck> | null | undefined, failed = false): string {
  if (u?.enabled === false) return 'Update checks are off. Turn them on in Internet use.';
  if (str(u?.error) === 'no_release') {
    const on = str(u?.current);
    return `No release of WatchTower found on GitHub or Modrinth yet.${on ? ` You're on ${on}.` : ''}`;
  }
  if (failed || str(u?.error)) return 'Couldn\'t reach GitHub or Modrinth. Check again later.';
  if (u?.update_available === true) return 'A newer build is on Modrinth.';
  return 'You have the newest version.';
}

export function aboutView(config: Partial<WireConfig> | null | undefined, update: Partial<WireUpdateCheck> | null | undefined, settings: Partial<WireSettings> | null | undefined, storage?: WireStorage | null, updateFailed = false) {
  return {
    version: str(config?.mod_version) || 'unknown',
    updateLine: updateSentence(update, updateFailed),
    port: typeof settings?.dashboard_port === 'number' ? settings.dashboard_port : null,
    bind: bindWarning(config, settings?.dashboard_port),
    storage: storage ? (storage.engine === 'sqlite' ? 'Database (SQLite)' : 'JSON files') : null,
  };
}

/** What the Settings page shows. A failed background refetch keeps the page (and any unsaved edits) and only adds a line. */
export type SettingsLoad = 'loading' | 'error' | 'stale' | 'ok';
export function settingsLoadState(q: { isPending: boolean; isError: boolean }, hasData: boolean): SettingsLoad {
  if (!hasData) return q.isPending ? 'loading' : 'error';
  return q.isError ? 'stale' : 'ok';
}
export const SETTINGS_STALE_LINE = 'Could not refresh settings just now. What you see may be out of date, and your unsaved changes are kept.';
