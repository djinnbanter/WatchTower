import type { PresetId, Selection } from './types';
import {
  DISCORD_LIMIT,
  FIXED_FILES_BYTES,
  packSize,
  presetLabel,
  zippedFits,
} from './view';
import type { BuiltCatalog } from './view';

// ---------------------------------------------------------------------------------------------------------------
// The custom pack. The four presets only fill these settings in. Every key sent below is one that
// SupportComposeOptions.fromJson reads (core/report/support/SupportComposeOptions.java:249-322).
// ---------------------------------------------------------------------------------------------------------------

/** 0 means left out, 'full' means the whole file. */
export type LogPick = 0 | 'full' | number;

export const DETAIL_KEYS = [
  'include_conf',
  'include_server_toml',
  'include_server_properties',
  'include_mods_list',
  'include_jvm_flags',
  'include_state',
  'include_snapshot',
  'include_boot_excerpt',
] as const;
export type DetailKey = (typeof DETAIL_KEYS)[number];

export const DETAIL_LABELS: Record<DetailKey, { name: string; what: string }> = {
  include_conf: { name: 'WatchTower settings', what: 'watchtower.conf' },
  include_server_toml: { name: 'WatchTower server settings', what: 'watchtower-server.toml' },
  include_server_properties: { name: 'Server properties', what: 'server.properties' },
  include_mods_list: { name: 'Mod list', what: 'Every mod and its version.' },
  include_jvm_flags: { name: 'Java flags', what: 'How Java was started.' },
  include_state: { name: 'WatchTower state', what: 'What WatchTower has noted about this server.' },
  include_snapshot: { name: 'Performance snapshot', what: 'One reading of memory, TPS and worlds.' },
  include_boot_excerpt: { name: 'Startup lines', what: 'The first lines of the last boot.' },
};

export type CustomSettings = {
  /** One entry per log file the server lists. */
  logs: Record<string, LogPick>;
  crashMode: 'newest' | 'pick';
  /** Newest N crash reports, 0 to 10. */
  crashN: number;
  crashFiles: string[];
  spark: boolean;
  /** Empty means every profile. */
  sparkFiles: string[];
  /** Hours of performance summaries; 0 leaves them out. */
  rollupsHours: number;
  /** Minutes of live chart history; -1 leaves it out, 0 means everything kept. */
  liveMinutes: number;
  details: Record<DetailKey, boolean>;
  hidePlayerNames: boolean;
  note: string;
};

export const CRASH_MAX = 10;
export const ROLLUP_HOURS_CHOICES: readonly number[] = [24, 72, 168, 336];
export const LIVE_MINUTES_CHOICES: readonly number[] = [15, 60, 180];
export const NOTE_MAX = 2000;

type Options = NonNullable<BuiltCatalog['presets'][PresetId]>;

/**
 * The logs a preset puts in: whole files only. Full evidence wants every log, the others the logs the server lists for them.
 * The newest ones go in until the pack would pass the Discord limit; latest.log always goes in.
 */
function presetLogPicks(cat: BuiltCatalog, o: Options, id: PresetId, budget: number): { out: Record<string, LogPick>; leftOut: ZipFile[] } {
  const out: Record<string, LogPick> = {};
  for (const l of cat.logs) out[l.name] = 0;
  const rows = o.logs.length > 0 ? o.logs.filter((r) => r.mode.toUpperCase() !== 'OFF').map((r) => r.file) : o.include_latest_log_tail ? ['latest.log'] : [];
  const wanted = id === 'FULL_EVIDENCE' || o.all_evidence ? cat.logs.map((l) => l.name) : rows;
  const files = cat.logs.filter((l) => wanted.includes(l.name)).map<ZipFile>((l) => ({ kind: 'log', name: l.name, size: l.size, mtime: l.mtime, gz: l.gz }));
  const r = pickNewestUnder(files, budget);
  for (const f of r.picked) out[f.name] = 'full';
  return { out, leftOut: r.leftOut };
}

/** The custom settings a preset stands for, and the logs it wanted but left out to stay under the Discord limit. */
function buildPreset(cat: BuiltCatalog, id: PresetId): { settings: CustomSettings; leftOut: ZipFile[] } {
  const o = cat.presets[id];
  const details = Object.fromEntries(DETAIL_KEYS.map((k) => [k, o ? Boolean(o[k]) : false])) as Record<DetailKey, boolean>;
  if (!o) {
    return {
      settings: { logs: Object.fromEntries(cat.logs.map((l) => [l.name, 0 as LogPick])), crashMode: 'newest', crashN: 0, crashFiles: [], spark: false, sparkFiles: [], rollupsHours: 0, liveMinutes: -1, details, hidePlayerNames: false, note: '' },
      leftOut: [],
    };
  }
  const picked = Array.isArray(o.crash_files) ? o.crash_files.filter((f): f is string => typeof f === 'string') : [];
  const base: CustomSettings = {
    logs: Object.fromEntries(cat.logs.map((l) => [l.name, 0 as LogPick])),
    crashMode: picked.length > 0 ? 'pick' : 'newest',
    crashN: o.include_crashes ? Math.min(CRASH_MAX, o.crash_last_n > 0 ? o.crash_last_n : 3) : 0,
    crashFiles: picked,
    spark: o.include_spark,
    sparkFiles: [],
    rollupsHours: o.include_rollups ? Math.max(1, o.rollups_hours || 24) : 0,
    liveMinutes: o.include_live_history ? Math.max(0, o.live_history_minutes) : -1,
    details,
    hidePlayerNames: o.hide_player_names,
    note: '',
  };
  const rest = estimateCustom(cat, id, base);
  const budget = rest ? Math.max(0, DISCORD_LIMIT - rest.total) : DISCORD_LIMIT;
  const picks = presetLogPicks(cat, o, id, budget);
  return { settings: { ...base, logs: picks.out }, leftOut: picks.leftOut };
}

/**
 * What the Custom card starts with (beta.5): latest.log and the three newest crash reports ticked, records as the Quick preset.
 * Custom is not a server preset. The request carries the explicit file lists with preset 'CUSTOM'.
 */
function customDefaults(cat: BuiltCatalog): CustomSettings {
  const base = buildPreset(cat, 'QUICK').settings;
  const logs: Record<string, LogPick> = Object.fromEntries(cat.logs.map((l) => [l.name, l.name === 'latest.log' ? ('full' as LogPick) : (0 as LogPick)]));
  return { ...base, logs, crashMode: 'newest', crashN: Math.min(3, cat.crashes.length), crashFiles: [] };
}

/** The custom settings a preset stands for. 'CUSTOM' gives the Custom card's starting ticks. */
export function customFromPreset(cat: BuiltCatalog, id: PresetId | 'CUSTOM'): CustomSettings {
  return id === 'CUSTOM' ? customDefaults(cat) : buildPreset(cat, id).settings;
}

/** Logs a preset wanted but did not fit under the Discord limit, newest first. */
export function presetLeftOut(cat: BuiltCatalog, id: PresetId): ZipFile[] {
  return buildPreset(cat, id).leftOut;
}

/** "Left out to stay under 10 MB: 29 older logs. Tick them in Choose files if you need them." Empty when nothing was left out. */
export function leftOutLine(count: number): string {
  if (count <= 0) return '';
  return `Left out to stay under ${DISCORD_LIMIT / (1024 * 1024)} MB: ${count} older ${count === 1 ? 'log' : 'logs'}. Tick ${count === 1 ? 'it' : 'them'} in Choose files if you need ${count === 1 ? 'it' : 'them'}.`;
}

/** The zipped size shown on a preset card. */
export function presetZipped(cat: BuiltCatalog, id: PresetId): string {
  const size = estimateCustom(cat, id, customFromPreset(cat, id));
  return size ? packSize(size.total) : 'size unknown';
}

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** "Has 6 logs, 3 crash reports, performance for 7 days and 8 server details." One line for what is in the pack. */
export function packSummaryLine(cat: BuiltCatalog, c: CustomSettings): string {
  const logs = cat.logs.filter((l) => (c.logs[l.name] ?? 0) !== 0).length;
  const crashes = c.crashMode === 'newest' ? Math.min(c.crashN, cat.crashes.length) : cat.crashes.filter((x) => c.crashFiles.includes(x.file)).length;
  const days = Math.max(1, Math.round(c.rollupsHours / 24));
  const details = DETAIL_KEYS.filter((k) => c.details[k]).length;
  const parts = [
    logs > 0 ? count(logs, 'log', 'logs') : '',
    crashes > 0 ? count(crashes, 'crash report', 'crash reports') : '',
    c.spark ? 'Spark profile names' : '',
    c.rollupsHours > 0 ? `performance for ${count(days, 'day', 'days')}` : '',
    details > 0 ? count(details, 'server detail', 'server details') : '',
  ].filter(Boolean);
  if (parts.length === 0) return 'Has nothing yet beyond the small files every pack carries.';
  const last = parts.length > 1 ? ` and ${parts[parts.length - 1]}` : '';
  return `Has ${parts.length > 1 ? parts.slice(0, -1).join(', ') + last : parts[0]}.`;
}

function sameList(a: string[], b: string[]): boolean {
  return a.length === b.length && [...a].sort().every((x, i) => x === [...b].sort()[i]);
}

export function sameSettings(a: CustomSettings, b: CustomSettings): boolean {
  if (a.crashMode !== b.crashMode || a.spark !== b.spark || a.rollupsHours !== b.rollupsHours || a.liveMinutes !== b.liveMinutes) return false;
  if (a.hidePlayerNames !== b.hidePlayerNames || a.note.trim() !== b.note.trim()) return false;
  if (a.crashMode === 'newest' ? a.crashN !== b.crashN : !sameList(a.crashFiles, b.crashFiles)) return false;
  if (!sameList(a.sparkFiles, b.sparkFiles)) return false;
  if (DETAIL_KEYS.some((k) => a.details[k] !== b.details[k])) return false;
  const names = new Set([...Object.keys(a.logs), ...Object.keys(b.logs)]);
  for (const n of names) if ((a.logs[n] ?? 0) !== (b.logs[n] ?? 0)) return false;
  return true;
}

/** The preset the settings still match, or 'CUSTOM' once any one setting has moved. */
export function currentLabel(cat: BuiltCatalog, from: PresetId, c: CustomSettings): PresetId | 'CUSTOM' {
  return sameSettings(c, customFromPreset(cat, from)) ? from : 'CUSTOM';
}

// ---------------------------------------------------------------------------------------------------------------
// What the request carries
// ---------------------------------------------------------------------------------------------------------------

/** The body for the quality gate and for compose: exactly the choices on the page. */
export function customPayload(cat: BuiltCatalog, from: PresetId, c: CustomSettings, override = false, forceCustom = false): Record<string, unknown> {
  const base = cat.presets[from];
  const label = forceCustom ? 'CUSTOM' : currentLabel(cat, from, c);
  const logs = Object.entries(c.logs)
    .filter(([name, pick]) => pick !== 0 && cat.logs.some((l) => l.name === name))
    .map(([file, pick]) => (pick === 'full' ? { file, mode: 'FULL', tail_lines: 0 } : { file, mode: 'TAIL', tail_lines: pick as number }));
  const crashesOn = c.crashMode === 'newest' ? c.crashN > 0 : c.crashFiles.length > 0;
  const out: Record<string, unknown> = {
    preset: label,
    category: base?.category ?? 'server',
    note: c.note.trim().slice(0, NOTE_MAX),
    include_latest_log_tail: logs.length > 0,
    logs,
    include_crashes: crashesOn,
    crash_last_n: crashesOn && c.crashMode === 'newest' ? c.crashN : 0,
    crash_files: crashesOn && c.crashMode === 'pick' ? c.crashFiles : [],
    max_crash_files: Math.max(base?.max_crash_files ?? 5, crashesOn ? (c.crashMode === 'newest' ? c.crashN : c.crashFiles.length) : 0),
    include_spark: c.spark,
    // Java resolves each entry under the server folder (SupportEvidenceCollector), so send the catalog source_path, not the bare name.
    spark_paths: c.spark ? c.sparkFiles.map((n) => cat.spark.find((s) => s.name === n)?.sourcePath ?? n) : [],
    include_rollups: c.rollupsHours > 0,
    include_live_history: c.liveMinutes >= 0,
    hide_player_names: c.hidePlayerNames,
    all_evidence: false,
    quality_gate_override: override,
  };
  if (c.rollupsHours > 0) out.rollups_hours = c.rollupsHours;
  if (c.liveMinutes >= 0) out.live_history_minutes = c.liveMinutes;
  const tails = logs.map((l) => l.tail_lines).filter((n) => n > 0);
  if (tails.length > 0) out.log_tail_lines = Math.max(...tails);
  for (const k of DETAIL_KEYS) out[k] = c.details[k];
  if (base) {
    out.max_log_bytes_total = base.max_log_bytes_total;
    out.max_crash_bytes_each = base.max_crash_bytes_each;
    out.max_spark_bytes = base.max_spark_bytes;
    out.max_zip_evidence_bytes = base.max_zip_evidence_bytes;
  }
  return out;
}

// ---------------------------------------------------------------------------------------------------------------
// Size
// ---------------------------------------------------------------------------------------------------------------

export type CustomSize = {
  logs: number;
  crashes: number;
  spark: number;
  history: number;
  details: number;
  total: number;
};

type StoreKey = keyof NonNullable<BuiltCatalog['stores']>;

/** A record file's size inside the zip. WatchTower's records are text (JSON, conf, toml), so they shrink like logs. */
function storeBytes(cat: BuiltCatalog, key: StoreKey): number {
  const s = cat.stores?.[key] as { present?: boolean; size?: number } | undefined;
  return s?.present && typeof s.size === 'number' && s.size > 0 ? Math.ceil(s.size * TEXT_ZIP_RATIO) : 0;
}

/** True when the server sent at least one file size. Without sizes there is nothing honest to add up. */
export function sizesKnown(cat: BuiltCatalog): boolean {
  return cat.logs.some((l) => l.size > 0) || cat.crashes.some((x) => x.size > 0) || cat.spark.some((s) => s.size > 0);
}

/**
 * How much smaller a plain text file gets in the zip. Measured on the AMP support pack of 14 Dec 2026
 * (.superpowers/sdd/2026-12-14-amp-beta3/pack-1014): latest.log 0.092, debug.log 0.073, crash reports 0.19.
 * 0.12 sits between the logs and the crashes and keeps the estimate on the cautious side.
 */
export const TEXT_ZIP_RATIO = 0.12;

/** What the size maths needs to know about a log or a crash report. */
export type ZipFile = { kind: 'log' | 'crash'; name: string; size: number; mtime: number; gz: boolean };

/** One file's size inside the zip: a .gz log is already packed and stays as is; plain text shrinks. */
export function zippedBytes(f: { size: number; gz: boolean }): number {
  return f.gz ? f.size : Math.ceil(f.size * TEXT_ZIP_RATIO);
}

/** The zipped size of a set of files plus the small files every pack carries. */
export function estimateZipped(files: ReadonlyArray<{ size: number; gz: boolean }>): number {
  return FIXED_FILES_BYTES + files.reduce((a, f) => a + zippedBytes(f), 0);
}

/**
 * Pick files newest first until the next one would pass the limit. latest.log always goes in first, then crash
 * reports, then the other logs. Everything after the stopping point is left out, oldest last.
 */
export function pickNewestUnder<T extends ZipFile>(files: readonly T[], limitBytes: number): { picked: T[]; leftOut: T[] } {
  const rank = (f: T) => (f.kind === 'log' && f.name === 'latest.log' ? 0 : f.kind === 'crash' ? 1 : 2);
  const sorted = [...files].sort((a, b) => rank(a) - rank(b) || b.mtime - a.mtime || a.name.localeCompare(b.name));
  const picked: T[] = [];
  const leftOut: T[] = [];
  let used = 0;
  let stopped = false;
  for (const f of sorted) {
    const z = zippedBytes(f);
    if (!stopped && (rank(f) === 0 || used + z <= limitBytes)) {
      picked.push(f);
      used += z;
    } else {
      stopped = true;
      leftOut.push(f);
    }
  }
  return { picked, leftOut };
}

/** A rough size of the zip. Logs and crash reports are counted by what they shrink to; the other files as they are. */
export function estimateCustom(cat: BuiltCatalog, from: PresetId, c: CustomSettings): CustomSize | null {
  if (!sizesKnown(cat)) return null;
  const base = cat.presets[from];
  let logs = 0;
  for (const [name, pick] of Object.entries(c.logs)) {
    const f = cat.logs.find((l) => l.name === name);
    if (!f || pick === 0) continue;
    logs += zippedBytes(f);
  }

  const cap = base && base.max_crash_bytes_each > 0 ? base.max_crash_bytes_each : Number.MAX_SAFE_INTEGER;
  const crashList = c.crashMode === 'newest' ? cat.crashes.slice(0, c.crashN) : cat.crashes.filter((x) => c.crashFiles.includes(x.file));
  const crashes = crashList.reduce((a, x) => a + zippedBytes({ size: Math.min(x.size, cap), gz: false }), 0);

  const sparkList = c.sparkFiles.length > 0 ? cat.spark.filter((s) => c.sparkFiles.includes(s.name)) : cat.spark;
  const spark = c.spark ? sparkList.reduce((a, s) => a + s.name.length + 8, 0) : 0;

  let history = 0;
  if (c.rollupsHours > 0) history += storeBytes(cat, 'performance_rollups');
  if (c.liveMinutes >= 0) history += storeBytes(cat, 'live_history');

  let details = 0;
  if (c.details.include_conf) details += storeBytes(cat, 'watchtower_conf');
  if (c.details.include_server_toml) details += storeBytes(cat, 'server_toml');
  if (c.details.include_server_properties) details += storeBytes(cat, 'server_properties');
  if (c.details.include_state) details += storeBytes(cat, 'state');
  if (c.details.include_snapshot) details += storeBytes(cat, 'snapshot');

  const total = FIXED_FILES_BYTES + storeBytes(cat, 'ops_cache') + logs + crashes + spark + history + details;
  return { logs, crashes, spark, history, details, total };
}

/** "about 1.2 MB", rounded so it does not look exact. */
export function aboutSize(bytes: number): string {
  return `about ${packSize(bytes)}`;
}

export function customAnswerLine(label: PresetId | 'CUSTOM', bytes: number | null): string {
  if (bytes === null) return `${presetLabel(label)} pack. WatchTower can’t tell the size before it is built.`;
  const z = zippedFits(bytes);
  return `${presetLabel(label)} pack. ${z.text} ${z.fits}`;
}

/** The four switches the Discord summary reports. */
export function customSelection(c: CustomSettings): Selection {
  return {
    logs: Object.values(c.logs).some((p) => p !== 0),
    crashes: c.crashMode === 'newest' ? c.crashN > 0 : c.crashFiles.length > 0,
    spark: c.spark,
    records: c.rollupsHours > 0 || c.liveMinutes >= 0 || DETAIL_KEYS.some((k) => c.details[k]),
  };
}
