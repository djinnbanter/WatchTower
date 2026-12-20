import type { CustomSettings, LogPick } from './custom';
import { CRASH_MAX, estimateCustom, zippedBytes } from './custom';
import type { PresetId } from './types';
import { DISCORD_LIMIT, packSize, zippedFits } from './view';
import type { BuiltCatalog } from './view';

/**
 * The support pack file picker: one list of the server's logs and crash reports, newest first, with search, date
 * chips and a type filter. Logs always go in whole. This file is the model; FilePicker.tsx draws it.
 * The catalog already carries what it needs: name, size and mtime (in seconds) for logs and crashes.
 */

export type FileKind = 'log' | 'crash';
export type FileType = 'latest' | 'debug' | 'archive' | 'other-log' | 'crash' | 'mod-load';

export type PickFile = {
  /** `log:<name>` or `crash:<file>`, unique across both kinds. */
  key: string;
  kind: FileKind;
  /** The file name the pack uses. */
  name: string;
  size: number;
  /** Seconds since 1970, 0 when the server did not send one. */
  mtime: number;
  type: FileType;
  gz: boolean;
  /** The server's own words for a crash ("Crash on 25 Nov, 13:29"); empty for a log. */
  label: string;
};

export const TYPE_LABELS: Record<FileType, string> = {
  latest: 'Current log',
  debug: 'Debug logs',
  archive: 'Older logs (.gz)',
  'other-log': 'Other logs',
  crash: 'Server crashes',
  'mod-load': 'Mod loading failures',
};

const TYPE_ORDER: readonly FileType[] = ['latest', 'debug', 'archive', 'other-log', 'crash', 'mod-load'];

export function logType(name: string): FileType {
  if (name === 'latest.log') return 'latest';
  if (/^debug/i.test(name)) return 'debug';
  if (name.endsWith('.gz')) return 'archive';
  return 'other-log';
}

export function crashType(file: string): FileType {
  return /-fml\.txt$/i.test(file) ? 'mod-load' : 'crash';
}

export const logKey = (name: string) => `log:${name}`;
export const crashKey = (file: string) => `crash:${file}`;

export function buildPickFiles(cat: BuiltCatalog): PickFile[] {
  const logs = cat.logs.map<PickFile>((l) => ({ key: logKey(l.name), kind: 'log', name: l.name, size: l.size, mtime: l.mtime, type: logType(l.name), gz: l.gz, label: '' }));
  const crashes = cat.crashes.map<PickFile>((c) => ({ key: crashKey(c.file), kind: 'crash', name: c.file, size: c.size, mtime: c.mtime, type: crashType(c.file), gz: false, label: c.label ?? '' }));
  return [...logs, ...crashes];
}

/** The files of one kind (or both), newest first. The picker opens on one kind; the Custom card shows one list per kind. */
export function pickerFiles(cat: BuiltCatalog, kind?: FileKind): PickFile[] {
  return buildPickFiles(cat)
    .filter((f) => !kind || f.kind === kind)
    .sort((a, b) => b.mtime - a.mtime || a.name.localeCompare(b.name));
}

/** The line under the size in the picker. */
export const ESTIMATE_NOTE = 'An estimate. Plain logs count at about a tenth of their size once zipped; .gz logs count at their own size.';

// ---------------------------------------------------------------------------------------------------------------
// The draft: what is ticked
// ---------------------------------------------------------------------------------------------------------------

export type Draft = { selected: string[] };

/** The files the pack holds now, as picker keys. A newest-N crash choice reads as the newest N crashes. */
export function selectedKeys(cat: BuiltCatalog, c: CustomSettings): string[] {
  const logs = cat.logs.filter((l) => (c.logs[l.name] ?? 0) !== 0).map((l) => logKey(l.name));
  const crashFiles =
    c.crashMode === 'newest' ? cat.crashes.slice(0, c.crashN).map((x) => x.file) : cat.crashes.filter((x) => c.crashFiles.includes(x.file)).map((x) => x.file);
  return [...logs, ...crashFiles.map(crashKey)];
}

/** The draft the picker opens with. */
export function initialDraft(cat: BuiltCatalog, c: CustomSettings): Draft {
  return { selected: selectedKeys(cat, c) };
}

/** The settings the draft stands for. A crash choice that equals the newest N goes back to "newest", so the preset label survives. */
export function applyDraft(cat: BuiltCatalog, c: CustomSettings, d: Draft): CustomSettings {
  const on = new Set(d.selected);
  const logs: Record<string, LogPick> = {};
  for (const l of cat.logs) logs[l.name] = on.has(logKey(l.name)) ? 'full' : 0;
  const crashFiles = cat.crashes.filter((x) => on.has(crashKey(x.file))).map((x) => x.file);
  const n = crashFiles.length;
  const isNewest = n <= CRASH_MAX && crashFiles.every((f, i) => cat.crashes[i]?.file === f);
  return isNewest ? { ...c, logs, crashMode: 'newest', crashN: n, crashFiles: [] } : { ...c, logs, crashMode: 'pick', crashFiles };
}

export function toggleKey(d: Draft, key: string, on: boolean): Draft {
  const rest = d.selected.filter((k) => k !== key);
  return { ...d, selected: on ? [...rest, key] : rest };
}

export function selectShown(d: Draft, shown: readonly PickFile[]): Draft {
  const have = new Set(d.selected);
  for (const f of shown) have.add(f.key);
  return { ...d, selected: [...have] };
}

export function clearShown(d: Draft, shown: readonly PickFile[]): Draft {
  const drop = new Set(shown.map((f) => f.key));
  return { ...d, selected: d.selected.filter((k) => !drop.has(k)) };
}

// ---------------------------------------------------------------------------------------------------------------
// What is shown
// ---------------------------------------------------------------------------------------------------------------

export type RangeId = 'any' | '24h' | '7d' | 'crash';
export type SortId = 'newest' | 'oldest' | 'largest' | 'name';
export type TypeFilter = 'all' | FileType;

export type Filter = { query: string; range: RangeId; sort: SortId; type: TypeFilter };
export const NO_FILTER: Filter = { query: '', range: 'any', sort: 'newest', type: 'all' };

export const RANGE_CHIPS: ReadonlyArray<{ id: RangeId; label: string }> = [
  { id: 'any', label: 'Any time' },
  { id: '24h', label: 'Last 24 hours' },
  { id: '7d', label: 'Last 7 days' },
  { id: 'crash', label: 'Around the crash' },
];

const HOUR = 3600;
/** "Around the crash": a log that covers a crash was last written just before it or up to a day after (it rotates later). */
export const AROUND_BEFORE_S = 2 * HOUR;
export const AROUND_AFTER_S = 24 * HOUR;

/** The crash the "Around the crash" chip points at: the newest ticked crash, else the newest crash. Null when there is none. */
export function crashAnchor(files: readonly PickFile[], selected: readonly string[]): number | null {
  const crashes = files.filter((f) => f.kind === 'crash' && f.mtime > 0);
  const ticked = crashes.filter((f) => selected.includes(f.key));
  const pool = ticked.length > 0 ? ticked : crashes;
  return pool.length === 0 ? null : Math.max(...pool.map((f) => f.mtime));
}

export function inRange(f: PickFile, range: RangeId, nowSec: number, anchor: number | null): boolean {
  if (range === 'any') return true;
  if (f.mtime <= 0) return false;
  if (range === '24h') return f.mtime >= nowSec - 24 * HOUR;
  if (range === '7d') return f.mtime >= nowSec - 7 * 24 * HOUR;
  return anchor !== null && f.mtime >= anchor - AROUND_BEFORE_S && f.mtime <= anchor + AROUND_AFTER_S;
}

const bySort: Record<SortId, (a: PickFile, b: PickFile) => number> = {
  newest: (a, b) => b.mtime - a.mtime || a.name.localeCompare(b.name),
  oldest: (a, b) => a.mtime - b.mtime || a.name.localeCompare(b.name),
  largest: (a, b) => b.size - a.size || a.name.localeCompare(b.name),
  name: (a, b) => a.name.localeCompare(b.name, undefined, { numeric: true }),
};

/** The files that pass the search, the date chip and the type filter, in the chosen order. Search matches the name and the crash label. */
export function visibleFiles(files: readonly PickFile[], f: Filter, nowSec: number, selected: readonly string[] = [], anchorFiles: readonly PickFile[] = files): PickFile[] {
  const q = f.query.trim().toLowerCase();
  const anchor = crashAnchor(anchorFiles, selected);
  return files
    .filter((x) => (f.type === 'all' || x.type === f.type) && inRange(x, f.range, nowSec, anchor) && (!q || x.name.toLowerCase().includes(q) || x.label.toLowerCase().includes(q)))
    .sort(bySort[f.sort]);
}

/** The type filter's choices: only types that exist, with a count each. */
export function typeChoices(files: readonly PickFile[]): Array<{ id: TypeFilter; label: string }> {
  const out: Array<{ id: TypeFilter; label: string }> = [{ id: 'all', label: `All types (${files.length})` }];
  for (const t of TYPE_ORDER) {
    const n = files.filter((x) => x.type === t).length;
    if (n > 0) out.push({ id: t, label: `${TYPE_LABELS[t]} (${n})` });
  }
  return out;
}

// ---------------------------------------------------------------------------------------------------------------
// Words and sizes
// ---------------------------------------------------------------------------------------------------------------

type Kind = FileKind;

/** The zipped bytes one file adds to the pack. Crashes are cut at the builder's per-crash cap first. */
export function fileBytes(cat: BuiltCatalog, from: PresetId, f: PickFile): number {
  if (f.kind === 'log') return zippedBytes(f);
  const base = cat.presets[from];
  const cap = base && base.max_crash_bytes_each > 0 ? base.max_crash_bytes_each : Number.MAX_SAFE_INTEGER;
  return zippedBytes({ size: Math.min(f.size, cap), gz: false });
}

/** "Logs: 3 of 8, 4.5 MB", for the row on the page. */
export function summaryLine(cat: BuiltCatalog, from: PresetId, c: CustomSettings, kind: Kind): string {
  const files = buildPickFiles(cat).filter((f) => f.kind === kind);
  const picked = new Set(selectedKeys(cat, c));
  const on = files.filter((f) => picked.has(f.key));
  const bytes = on.reduce((a, f) => a + fileBytes(cat, from, f), 0);
  const name = kind === 'log' ? 'Logs' : 'Crash reports';
  return on.length === 0 ? `${name}: none of ${files.length}` : `${name}: ${on.length} of ${files.length}, ${packSize(bytes)}`;
}

export type FooterSize = { total: number; text: string; fits: string; pct: number; over: boolean } | null;

/** The footer: the whole pack as it would be with this draft, against the Discord limit (and the email one in words). */
export function footerSize(cat: BuiltCatalog, from: PresetId, c: CustomSettings, d: Draft): FooterSize {
  const size = estimateCustom(cat, from, applyDraft(cat, c, d));
  if (!size) return null;
  const over = size.total > DISCORD_LIMIT;
  return {
    total: size.total,
    text: zippedFits(size.total).text,
    fits: zippedFits(size.total).fits,
    pct: Math.round(Math.min(100, (size.total / DISCORD_LIMIT) * 100) * 10) / 10,
    over,
  };
}

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** "4 logs and 3 crash reports ticked." The page summary counts the same files. */
export function countLine(logs: number, crashes: number): string {
  if (logs === 0 && crashes === 0) return 'Nothing ticked.';
  const parts = [logs > 0 ? plural(logs, 'log', 'logs') : '', crashes > 0 ? plural(crashes, 'crash report', 'crash reports') : ''].filter(Boolean);
  return `${parts.join(' and ')} ticked.`;
}
