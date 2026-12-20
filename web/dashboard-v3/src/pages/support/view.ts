import { ApiError } from '../../api/client';
import type { AuthSession } from '../../auth/types';
import type { GateCheck, GateReply, Identity, PartId, Phase, PresetId, Selection, SupportCatalog } from './types';
import { VIEW_ONLY_TITLE } from '../mods/view';

// ---------------------------------------------------------------------------------------------------------------
// Constants. The labels and hints are front end words (the server sends ids only). The limits are the numbers
// the board draws; the catalog's own budgets (`soft_budget_bytes`, `hard_budget_bytes`) are the pack builder's
// caps, not Discord's or an inbox's.
// ---------------------------------------------------------------------------------------------------------------

export const MB = 1024 * 1024;
export const DISCORD_LIMIT = 10 * MB;
export const EMAIL_LIMIT = 25 * MB;
export const METER_SPAN = 30 * MB;

/** README.txt, manifest.json, environment.json and the other small fixed files. A rough figure; the server sends none. */
export const FIXED_FILES_BYTES = 20 * 1024;
/** The server sends file sizes, not line counts, so a tail of N lines is estimated at this many bytes a line. */
export const AVG_LOG_LINE_BYTES = 160;

export const SUPPORT_PRESETS: ReadonlyArray<{ id: PresetId; label: string; hint: string }> = [
  { id: 'QUICK', label: 'Quick', hint: 'The log and your settings. Small, for a first question.' },
  { id: 'SERVER_TRIAGE', label: 'Server issue', hint: 'Logs, the last 3 crashes and Spark profile names. For lag and crashes.' },
  { id: 'WATCHTOWER_BUG', label: 'WatchTower bug', hint: 'Settings, WatchTower’s own state and the last crash. For a WatchTower problem.' },
  { id: 'FULL_EVIDENCE', label: 'Full evidence', hint: 'Everything at full detail, with live history. Often too big for Discord.' },
];

export const PART_IDS: readonly PartId[] = ['logs', 'crashes', 'spark', 'records'];

export const LIMITS_CAPTION = 'Discord usually takes up to 10 MB, email 25 MB. Those limits change, so check yours.';

export const ALWAYS_INCLUDED_FILES = ['README.txt', 'manifest.json', 'environment.json'] as const;
export const ALWAYS_INCLUDED_TAIL = 'versions, Java and the loader.';

/**
 * Checked against the redactor: core/report/RedactionRules.java (secret key words at :23-27, IPv4 and IPv6 at :29-52,
 * UUIDs at :53-55, home folder user names at :87-106) and the writer that sends every entry through it
 * (support/SupportBundlePackager.java:233-236). Player names stay unless "hide_player_names" is set, and this page
 * never sets it (RedactionRules.java:126 and SupportComposeOptions.java:262).
 */
export const REDACTION_HEAD = 'Hidden before the zip is written:';
export const REDACTION_BODY =
  ' IP addresses, player IDs (UUIDs), user names in home folder paths, and any value set as a password, token, secret, webhook or API key. Player names, mod names and the rest of each file path stay in. The same rules apply to every file from your server. Look through the zip before you post it somewhere public.';

export const VIEWER_LINE = 'Viewers can’t build packs.';
export const NO_CAPABILITY_LINE = 'Your account isn’t allowed to build packs. Ask the owner.';
export const NO_CAPABILITY_TITLE = 'The owner can allow support packs for your account in Settings.';

export const SPARK_WHAT = 'Listed by name only. The profiles themselves are never put in the zip.';
export const LOGS_WHAT = 'The end of the server log, where most answers are.';
export const RECORDS_WHAT = 'What WatchTower knows about this server.';

export const COPIED_TOAST = 'Copied a short summary: the pack type, its size, what is in it, the loader and the port.';

// ---------------------------------------------------------------------------------------------------------------
// The catalog
// ---------------------------------------------------------------------------------------------------------------

type Options = SupportCatalog['presets'][number]['options'];

export type BuiltCatalog = {
  logs: Array<{ name: string; size: number; mtime: number; gz: boolean }>;
  /** Newest first. */
  crashes: Array<{ file: string; label: string; mtime: number; size: number }>;
  /** Newest first. */
  spark: Array<{ name: string; mtime: number; size: number; sourcePath: string }>;
  stores: SupportCatalog['stores'] | undefined;
  presets: Partial<Record<PresetId, Options>>;
};

function num(v: unknown): number {
  return typeof v === 'number' && Number.isFinite(v) && v > 0 ? v : 0;
}

/** Turns the raw catalog into sorted, safe lists. Anything the server leaves out reads as empty. */
export function buildCatalog(raw: SupportCatalog | undefined): BuiltCatalog {
  const presets: Partial<Record<PresetId, Options>> = {};
  for (const p of raw?.presets ?? []) {
    if (SUPPORT_PRESETS.some((s) => s.id === p.id)) presets[p.id as PresetId] = p.options;
  }
  return {
    logs: (raw?.logs ?? []).filter((l) => l && typeof l.name === 'string').map((l) => ({ name: l.name, size: num(l.size), mtime: num(l.mtime), gz: l.gz === true || l.name.endsWith('.gz') })),
    crashes: (raw?.crashes ?? [])
      .filter((c) => c && typeof c.file === 'string')
      .map((c) => ({ file: c.file, label: c.label, mtime: num(c.mtime), size: num(c.size) }))
      .sort((a, b) => b.mtime - a.mtime),
    spark: (raw?.spark ?? [])
      .filter((s) => s && typeof s.name === 'string')
      .map((s) => ({ name: s.name, mtime: num(s.mtime), size: num(s.size), sourcePath: typeof s.source_path === 'string' && s.source_path ? s.source_path : 'watchtower/spark-upload/' + s.name }))
      .sort((a, b) => b.mtime - a.mtime),
    stores: raw?.stores,
    presets,
  };
}

const RECORD_FLAGS = [
  'include_conf',
  'include_server_toml',
  'include_server_properties',
  'include_mods_list',
  'include_jvm_flags',
  'include_state',
  'include_rollups',
  'include_boot_excerpt',
  'include_snapshot',
  'include_live_history',
] as const;

function logSelections(o: Options): Array<{ file: string; mode: string; tail_lines: number }> {
  if (o.logs.length > 0) return o.logs.filter((l) => l.mode.toUpperCase() !== 'OFF');
  // The server falls back to the latest log when none is named (SupportComposer.java:460-464).
  return o.include_latest_log_tail ? [{ file: 'latest.log', mode: 'TAIL', tail_lines: o.log_tail_lines }] : [];
}

/** Which rows start on for a preset, read from the options the server sends for it. */
export function defaultSelection(cat: BuiltCatalog, id: PresetId): Selection {
  const o = cat.presets[id];
  if (!o) return { logs: false, crashes: false, spark: false, records: false };
  return {
    logs: logSelections(o).length > 0,
    crashes: o.include_crashes,
    spark: o.include_spark,
    records: RECORD_FLAGS.some((k) => o[k]),
  };
}

// ---------------------------------------------------------------------------------------------------------------
// Words and sizes
// ---------------------------------------------------------------------------------------------------------------

/** Board size words: under 1 MB in whole KB, else MB to one place. */
export function packSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 KB';
  if (bytes < MB) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / MB).toFixed(1)} MB`;
}

function safeZone(zone: string | undefined): string | undefined {
  if (!zone) return undefined;
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: zone });
    return zone;
  } catch {
    return undefined;
  }
}

function parts(ms: number, zone: string | undefined): Record<string, string> {
  const f = new Intl.DateTimeFormat('en-GB', {
    timeZone: safeZone(zone),
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  });
  const out: Record<string, string> = {};
  for (const p of f.formatToParts(new Date(ms))) out[p.type] = p.value;
  return out;
}

/** "Sat 31 Oct 21:46", in the account's zone (the browser's when none is saved). */
export function stampText(ms: number, zone?: string): string {
  const p = parts(ms, zone);
  return `${p.weekday} ${p.day} ${p.month} ${p.hour}:${p.minute}`;
}

/** The "Pack" line: "<hostname> · Sat 31 Oct 21:46". Without a host name, the time alone. */
export function packLine(hostname: string | undefined, ms: number, zone?: string): string {
  const when = stampText(ms, zone);
  return hostname ? `${hostname} · ${when}` : when;
}

function dayOf(ms: number, zone: string | undefined): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: safeZone(zone), year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date(ms));
}

function joinWords(items: string[]): string {
  if (items.length <= 1) return items.join('');
  return `${items.slice(0, -1).join(', ')} and ${items[items.length - 1]}`;
}

function lineCount(n: number): string {
  return n.toLocaleString('en-US');
}

function logsFiles(o: Options, present: Set<string>): string {
  const sels = logSelections(o).filter((s) => present.has(s.file));
  if (sels.length === 0) return 'No log file found on disk';
  const groups = new Map<string, { names: string[]; mode: string; tail: number }>();
  for (const s of sels) {
    const key = `${s.mode}:${s.tail_lines}`;
    const g = groups.get(key) ?? { names: [], mode: s.mode.toUpperCase(), tail: s.tail_lines };
    g.names.push(s.file);
    groups.set(key, g);
  }
  return [...groups.values()]
    .map((g) => {
      if (g.mode !== 'TAIL') return `${joinWords(g.names)}, the whole file`;
      return `${joinWords(g.names)}, last ${lineCount(g.tail)}${g.names.length > 1 ? ' each' : ' lines'}`;
    })
    .join('; ');
}

function rollupsWords(hours: number): string {
  if (hours >= 24 && hours % 24 === 0) {
    const d = hours / 24;
    return `${d} ${d === 1 ? 'day' : 'days'} of performance`;
  }
  return `${hours} ${hours === 1 ? 'hour' : 'hours'} of performance`;
}

function recordsFiles(o: Options): string {
  const items: string[] = [];
  if (o.include_conf) items.push('watchtower.conf');
  if (o.include_server_toml) items.push('watchtower-server.toml');
  if (o.include_server_properties) items.push('server.properties');
  if (o.include_mods_list) items.push('mod list');
  if (o.include_jvm_flags) items.push('Java flags');
  if (o.include_state) items.push('WatchTower’s state');
  if (o.include_rollups) items.push(rollupsWords(o.rollups_hours));
  if (o.include_boot_excerpt) items.push('the startup lines');
  if (o.include_snapshot) items.push('a performance snapshot');
  if (o.include_live_history) items.push(o.live_history_minutes > 0 ? `${o.live_history_minutes} minutes of live history` : 'all live history');
  return items.join(', ');
}

function storeBytes(cat: BuiltCatalog, key: keyof SupportCatalog['stores']): number {
  const s = cat.stores?.[key] as { present?: boolean; size?: number } | undefined;
  return s?.present ? num(s.size) : 0;
}

function recordsBytes(cat: BuiltCatalog, o: Options): number {
  let n = 0;
  if (o.include_conf) n += storeBytes(cat, 'watchtower_conf');
  if (o.include_server_toml) n += storeBytes(cat, 'server_toml');
  if (o.include_server_properties) n += storeBytes(cat, 'server_properties');
  if (o.include_state) n += storeBytes(cat, 'state');
  if (o.include_rollups) n += storeBytes(cat, 'performance_rollups');
  if (o.include_snapshot) n += storeBytes(cat, 'snapshot');
  if (o.include_live_history) n += storeBytes(cat, 'live_history');
  return n;
}

const DEFAULT_CRASHES = 3;

function crashesTaken(cat: BuiltCatalog, o: Options): BuiltCatalog['crashes'] {
  const n = o.crash_last_n > 0 ? o.crash_last_n : DEFAULT_CRASHES;
  return cat.crashes.slice(0, n);
}

export type PartRow = {
  id: PartId;
  name: string;
  what: string;
  files: string;
  bytes: number;
  on: boolean;
  /** "1.1 MB", or "left out" when the row is off. */
  sizeText: string;
};

/** The four rows of "2. What goes in" for a preset and the current switches. */
export function partRows(cat: BuiltCatalog, id: PresetId, sel: Selection, now: number, zone?: string): PartRow[] {
  const o = cat.presets[id];
  if (!o) return [];
  const present = new Set(cat.logs.map((l) => l.name));

  const logSize = (() => {
    let n = 0;
    for (const s of logSelections(o)) {
      const f = cat.logs.find((l) => l.name === s.file);
      if (!f) continue;
      const cap = o.max_log_bytes_total > 0 ? o.max_log_bytes_total : f.size;
      n += Math.min(f.size, s.mode.toUpperCase() === 'TAIL' ? s.tail_lines * AVG_LOG_LINE_BYTES : f.size, cap);
    }
    return n;
  })();

  const taken = crashesTaken(cat, o);
  const crashCap = o.max_crash_bytes_each > 0 ? o.max_crash_bytes_each : Number.MAX_SAFE_INTEGER;
  const crashBytes = taken.reduce((a, c) => a + Math.min(c.size, crashCap), 0);
  const crashWhat =
    taken.length === 0
      ? 'No crash reports on disk.'
      : `The last ${taken.length === 1 ? 'crash' : taken.length}: ${taken.map((c) => stampText(c.mtime * 1000, zone)).join(', ')}.`;

  const sparkBytes = cat.spark.reduce((a, s) => a + s.name.length + 1, 0);
  const sparkFiles = (() => {
    if (cat.spark.length === 0) return 'spark-profiles.txt, no profiles';
    const newest = cat.spark[0]!;
    const when = dayOf(newest.mtime * 1000, zone) === dayOf(now, zone) ? `${parts(newest.mtime * 1000, zone).hour}:${parts(newest.mtime * 1000, zone).minute} today` : `${parts(newest.mtime * 1000, zone).day} ${parts(newest.mtime * 1000, zone).month}`;
    return `spark-profiles.txt, ${cat.spark.length} ${cat.spark.length === 1 ? 'profile' : 'profiles'} from ${when}`;
  })();

  const rows: Array<Omit<PartRow, 'on' | 'sizeText'>> = [
    { id: 'logs', name: 'Logs', what: LOGS_WHAT, files: logsFiles(o, present), bytes: logSize },
    { id: 'crashes', name: 'Crash reports', what: crashWhat, files: 'crash-reports/', bytes: crashBytes },
    { id: 'spark', name: 'Spark profiles', what: SPARK_WHAT, files: sparkFiles, bytes: sparkBytes },
    { id: 'records', name: 'Settings and records', what: RECORDS_WHAT, files: recordsFiles(o), bytes: recordsBytes(cat, o) },
  ];
  return rows.map((r) => ({ ...r, on: sel[r.id], sizeText: sel[r.id] ? packSize(r.bytes) : 'left out' }));
}

/** Estimated bytes before the zip squeezes them: the rows that are on, plus the files every pack carries. */
export function estimateBytes(cat: BuiltCatalog, id: PresetId, sel: Selection, now = 0, zone?: string): number {
  const fixed = FIXED_FILES_BYTES + storeBytes(cat, 'ops_cache');
  return fixed + partRows(cat, id, sel, now, zone).reduce((a, r) => a + (r.on ? r.bytes : 0), 0);
}

/** The preset's own size, shown at the right of its card. */
export function presetSize(cat: BuiltCatalog, id: PresetId, now = 0, zone?: string): string {
  return packSize(estimateBytes(cat, id, defaultSelection(cat, id), now, zone));
}

export function fitsLine(bytes: number): string {
  if (bytes <= DISCORD_LIMIT) return 'It should fit on Discord.';
  if (bytes <= EMAIL_LIMIT) return 'Too big for Discord, but it should fit in an email.';
  return 'Too big for Discord and most email.';
}

/** The zipped size and what it fits, as the file picker's footer and the Build card say it. */
export function zippedFits(bytes: number): { text: string; fits: string } {
  const text = `About ${packSize(bytes)} zipped.`;
  if (bytes <= DISCORD_LIMIT) return { text, fits: 'Fits on Discord (10 MB).' };
  if (bytes <= EMAIL_LIMIT) return { text, fits: 'Too big for Discord; fine for email (25 MB).' };
  return { text, fits: 'Too big for Discord and most email. Untick some older logs.' };
}

export function presetLabel(id: PresetId | 'CUSTOM'): string {
  if (id === 'CUSTOM') return 'Custom';
  return SUPPORT_PRESETS.find((p) => p.id === id)?.label ?? 'Quick';
}

/** The answer line of the Build panel: "Quick pack, about 1.5 MB. It should fit on Discord." */
export function answerLine(id: PresetId, bytes: number): string {
  return `${presetLabel(id)} pack, about ${packSize(bytes)}. ${fitsLine(bytes)}`;
}

export type SizeMeter = {
  total: string;
  /** 0 to 100, one decimal. */
  fillPct: number;
  /** Over the Discord limit: the fill turns yellow, and the answer line says so in words. */
  over: boolean;
  ticks: Array<{ label: string; pct: number }>;
  aria: string;
};

const pctOf = (bytes: number, span: number) => Math.round(Math.min(100, (bytes / span) * 100) * 10) / 10;

/** The size bar: a 30 MB scale with ticks at the Discord and email limits. */
export function sizeMeters(bytes: number, discord = DISCORD_LIMIT, email = EMAIL_LIMIT, span = METER_SPAN): SizeMeter {
  const total = packSize(bytes);
  return {
    total,
    fillPct: pctOf(bytes, span),
    over: bytes > discord,
    ticks: [
      { label: `Discord ${Math.round(discord / MB)} MB`, pct: pctOf(discord, span) },
      { label: `Email ${Math.round(email / MB)} MB`, pct: pctOf(email, span) },
    ],
    aria: `Pack size ${total}. Discord usually takes up to ${Math.round(discord / MB)} MB, email ${Math.round(email / MB)} MB.`,
  };
}

// ---------------------------------------------------------------------------------------------------------------
// Who may build
// ---------------------------------------------------------------------------------------------------------------

export type ComposeGate = { state: 'ok' | 'viewer' | 'no_capability'; line?: string; title?: string };

/**
 * Compose needs the `support.compose` capability (ReportRoutes.java:61), the bundle needs an admin
 * (ReportRoutes.java:59), and a viewer has neither. The session carries `role` and `can_compose_support`
 * (DashboardAuthHttp.java:911); the owner always has the capability.
 */
export function composeBlocked(session: Pick<AuthSession, 'role' | 'can_compose_support'> | undefined): ComposeGate {
  const role = (session?.role ?? '').trim().toLowerCase();
  if (role !== 'owner' && role !== 'admin') return { state: 'viewer', line: VIEWER_LINE, title: VIEW_ONLY_TITLE };
  if (!session?.can_compose_support) return { state: 'no_capability', line: NO_CAPABILITY_LINE, title: NO_CAPABILITY_TITLE };
  return { state: 'ok' };
}

// ---------------------------------------------------------------------------------------------------------------
// What the request carries
// ---------------------------------------------------------------------------------------------------------------

/**
 * The body for the quality gate and for compose. Both routes read it with SupportComposeOptions.fromJson
 * (ReportRoutes.java:117 and :158), so only keys that method reads (SupportComposeOptions.java:249-322) count.
 * v2 sent include_logs, include_ops, include_settings and log_mode; fromJson ignores all four, so its switches
 * never changed the pack.
 */
export function composePayload(cat: BuiltCatalog, id: PresetId, sel: Selection, override = false): Record<string, unknown> {
  const base = cat.presets[id];
  const out: Record<string, unknown> = { ...(base ?? { preset: id }), preset: id };
  if (!sel.logs) {
    out.include_latest_log_tail = false;
    out.logs = [];
  }
  if (sel.crashes) {
    out.include_crashes = true;
    if (!base || base.crash_last_n <= 0) out.crash_last_n = DEFAULT_CRASHES;
  } else {
    out.include_crashes = false;
  }
  out.include_spark = sel.spark;
  if (!sel.records) for (const k of RECORD_FLAGS) out[k] = false;
  out.hide_player_names = false;
  out.all_evidence = false;
  out.quality_gate_override = override;
  return out;
}

export const qualityGatePayload = (cat: BuiltCatalog, id: PresetId, sel: Selection): Record<string, unknown> => composePayload(cat, id, sel, false);

// ---------------------------------------------------------------------------------------------------------------
// The check
// ---------------------------------------------------------------------------------------------------------------

const GATE_HEADS: Record<string, string> = {
  log_present: 'No log in this pack.',
  crash_if_relevant: 'No crash report picked.',
  incident_window: 'The log may not cover the crash.',
  mod_list: 'No mod list yet.',
  java_loader: 'Java or loader version missing.',
  secrets_redacted: 'The scrubber failed its own check.',
  hang_dump: 'No hang dump in this pack.',
  gate_error: 'Could not fully check this pack.',
};

export type GateWarning = { id: string; head: string; body: string };

/** The server's messages use a dash as a pause; the Desk writes a comma there. */
export function plainMessage(text: string): string {
  return text.replace(/\s+[\u2013\u2014]\s+/g, ', ').trim();
}

/** Every warn row of the server's check, with a short head. A pass or skip row says nothing. */
export function gateWarnings(reply: GateReply | undefined): GateWarning[] {
  const out: GateWarning[] = [];
  for (const c of reply?.checks ?? ([] as GateCheck[])) {
    if (!c || String(c.status).toLowerCase() !== 'warn') continue;
    out.push({ id: c.id, head: GATE_HEADS[c.id] ?? 'Check this pack.', body: plainMessage(String(c.message ?? '')) });
  }
  return out;
}

// ---------------------------------------------------------------------------------------------------------------
// The button, the end of the build, the copy
// ---------------------------------------------------------------------------------------------------------------

export function buildLabel(phase: Phase): string {
  switch (phase) {
    case 'checking':
    case 'building':
      return 'Building…';
    case 'warned':
      return 'Build anyway';
    case 'done':
      return 'Build again';
    default:
      return 'Download zip';
  }
}

export function doneLine(fileName: string, bytes: number): string {
  return `Saved ${fileName}, ${packSize(bytes)}, to your downloads.`;
}

/** The file name the server gave the zip, when it looks like one (names start "watchtower-support-", ReportRoutes.java:272-279). */
export function serverZipName(zipPath: string | undefined): string | undefined {
  const bare = (zipPath ?? '').split(/[\\/]/).pop() ?? '';
  return /^watchtower-support-[\w.-]+\.zip$/.test(bare) ? bare : undefined;
}

/** The name the zip is saved under: the server's own, or a stamped one when it gives none. */
export function zipName(zipPath: string | undefined, now: number): string {
  return serverZipName(zipPath) ?? `watchtower-support-${now}.zip`;
}

/** v2 loaderSubline, split into its two parts: "NeoForge 21.1.233 · :8787". */
export function loaderSubline(loader: string | undefined, port: number | string | undefined): string {
  const parts: string[] = [];
  const l = (loader ?? '').trim();
  if (l) parts.push(l);
  const p = port === undefined || port === null ? '' : String(port).trim();
  if (p) parts.push(`:${p}`);
  return parts.join(' · ');
}

/** The "Copy a summary for Discord" text, as v2 `discordSummaryLines` wrote it, with the pack's own words. */
export function discordSummary(id: PresetId | 'CUSTOM', sel: Selection, bytes: number, identity: Identity): string {
  const yes = (b: boolean) => (b ? 'yes' : 'no');
  const lines = [
    `**Pack:** ${presetLabel(id)}`,
    `**Size:** about ${packSize(bytes)}`,
    `**Logs:** ${yes(sel.logs)}`,
    `**Crashes:** ${yes(sel.crashes)}`,
    `**Spark:** ${yes(sel.spark)}`,
    `**Settings and records:** ${yes(sel.records)}`,
  ];
  const loader = (identity.loader ?? '').trim();
  if (loader) lines.push(`**Loader:** ${loader}`);
  const port = (identity.port ?? '').trim();
  if (port) lines.push(`**Port:** ${port}`);
  return lines.join('\n');
}

export const COPY_FAILED = 'Your browser wouldn’t let WatchTower copy that.';
export const WAIT_TIMED_OUT = 'The pack took too long to build. Try again.';

function serverMessage(err: ApiError): string | undefined {
  try {
    const m = (JSON.parse(err.body) as { message?: unknown }).message;
    return typeof m === 'string' && m.trim() ? plainMessage(m) : undefined;
  } catch {
    return undefined;
  }
}

/** Plain words for a failed check, build or download. */
export function supportErrorText(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.status === 403) return 'Your account can’t build support packs.';
    if (err.status === 409) return 'A pack is already being built. Wait for it to finish, then try again.';
    const m = serverMessage(err);
    if (m) return m;
    if (err.status === 0) return 'WatchTower couldn’t be reached. Check the connection and try again.';
  }
  if (err instanceof Error && err.message === WAIT_TIMED_OUT) return WAIT_TIMED_OUT;
  if (err instanceof Error && err.message.startsWith('compose_failed:')) return err.message.slice('compose_failed:'.length).trim() || 'The pack could not be built.';
  return 'The pack could not be built. Try again.';
}

export const COMPOSE_TIMEOUT_MS = 120_000;
export const COMPOSE_POLL_MS = 500;
