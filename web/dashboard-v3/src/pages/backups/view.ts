import type { WireBackupsSources, WireOpsCache, WireOverviewMeta, WireSettings } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { formatAgo } from '../../kit/format';
import { CLOUD } from './cloudCopy';
import type { AuthSession } from '../../auth/types';
import { VIEW_ONLY_TITLE } from '../mods/view';
import { meterAxisLabels } from '../../kit/vitalFormat';
import type { BackupRow, BackupStatus, DayState, DayTone, RestoreJob, StatTile, VerifyWord, WeekDay } from './types';

export { VIEW_ONLY_TITLE };

const GIB = 1073741824;
const MIB = 1048576;
const DAY_MS = 86_400_000;
/** The "late" line when the server does not send its own limit (board: "late after 24h"). */
export const DEFAULT_STALE_HOURS = 24;
/** Used when /api/rulebook/limits has no limit.backup.verify_warn_files (v2 DEFAULT_VERIFY_WARN_FILES). */
export const DEFAULT_VERIFY_WARN_FILES = 50_000;

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
const str = (v: unknown): string => (typeof v === 'string' ? v : '');

// ---------------------------------------------------------------------------------------------------------------
// Rows
// ---------------------------------------------------------------------------------------------------------------

function verifyWord(status: string): VerifyWord {
  if (status === 'verified' || status === 'suspicious' || status === 'broken' || status === 'pending') return status;
  return 'none';
}

/**
 * Stored rows (BackupWriters.java:28-93 via ops-cache): file, mtime, size_mb, age_hours, verify, and after a first
 * check file_count plus size_bytes (BackupVerifyAttacher.java:82-83, the unpacked count, not the archive size).
 * Collector rows (CraftyCollector.java:653-684): filename, time, size_gb, age_days, age_unknown. Both are read.
 */
export function normalizeRow(raw: unknown, now: number): BackupRow | null {
  const r = rec(raw);
  const path = str(r.path);
  const file = str(r.file) || str(r.filename) || path.split(/[\\/]/).pop() || '';
  if (!path && !file) return null;
  let mtime = num(r.mtime);
  if (mtime === null && str(r.time)) {
    const t = Date.parse(str(r.time));
    if (!Number.isNaN(t)) mtime = Math.round(t / 1000);
  }
  const mb = num(r.size_mb);
  const gb = num(r.size_gb);
  const sizeBytes = mb !== null ? mb * MIB : gb !== null ? gb * GIB : null;
  let ageHours: number | null = null;
  if (r.age_unknown !== true) {
    if (mtime !== null) ageHours = Math.max(0, (now / 1000 - mtime) / 3600);
    else ageHours = num(r.age_hours) ?? (num(r.age_days) !== null ? (num(r.age_days) as number) * 24 : null);
  }
  const v = rec(r.verify);
  const findings = Array.isArray(v.findings) ? v.findings.filter((x): x is string => typeof x === 'string') : [];
  return {
    path: path || file,
    file,
    mtime,
    sizeBytes,
    ageHours,
    verify: verifyWord(str(v.status)),
    findings,
    checkedAt: str(v.checked_at) || null,
    fileCount: num(r.file_count),
    unpackedBytes: num(r.size_bytes),
  };
}

/** Newest first. A row with no readable time goes last. */
export function backupRows(ops: WireOpsCache | undefined, now: number): BackupRow[] {
  const inv = rec(ops?.backups_live).inventory;
  if (!Array.isArray(inv)) return [];
  const rows: BackupRow[] = [];
  for (const raw of inv) {
    const row = normalizeRow(raw, now);
    if (row) rows.push(row);
  }
  return rows.sort((a, b) => (b.mtime ?? -1) - (a.mtime ?? -1));
}

// ---------------------------------------------------------------------------------------------------------------
// Words and rules
// ---------------------------------------------------------------------------------------------------------------

export function isLate(ageHours: number | null | undefined, staleHours: number | null | undefined): boolean {
  if (typeof ageHours !== 'number' || !Number.isFinite(ageHours)) return false;
  const limit = typeof staleHours === 'number' && Number.isFinite(staleHours) && staleHours > 0 ? staleHours : DEFAULT_STALE_HOURS;
  return ageHours > limit;
}

/** audit-004: the check lists every file in the archive; a failed check says the archive can't be opened. */
export function checkLabel(v: VerifyWord): string {
  if (v === 'verified') return 'Checked, all files listed';
  if (v === 'suspicious') return 'Opens, but something looks missing';
  if (v === 'broken') return "Can't open archive";
  if (v === 'pending') return 'Checking now';
  return 'Not checked yet';
}

const FINDINGS: Record<string, string> = {
  truncated_or_unreadable: 'The archive ends early or cannot be read.',
  archive_ok: 'The archive opens.',
  'has_level.dat': 'level.dat is inside.',
  has_region_mca: 'Region files are inside.',
  'missing:level.dat': 'level.dat is not inside.',
  'missing:region_mca': 'No region files are inside.',
  missing_path: 'No file was named.',
  not_a_file: 'That is not a file.',
  unsupported_format: 'Only .zip and .tar.gz files can be checked.',
};

/** BackupVerifier finding codes (core analyze/BackupVerifier.java:65-217) in plain words. */
export function findingText(code: string): string {
  return FINDINGS[code] ?? code.replace(/[_:]+/g, ' ').trim();
}

/** The sandbox failure reasons the test restore writes (v2 restore-status.ts), reworded. */
export function restoreFailureText(error: string | undefined): string {
  const raw = (error ?? '').trim();
  const base = 'The test restore failed.';
  if (raw === 'insufficient_disk') return `${base} There is not enough free disk space to unpack this archive.`;
  if (raw === 'archive_missing') return `${base} The archive file was not found.`;
  if (raw === 'unsupported_format') return `${base} Only .zip and .tar.gz files can be test restored.`;
  if (raw === 'size_mismatch') return `${base} A file came out bigger than the archive says, so the archive may be damaged.`;
  if (raw === 'zip_slip') return `${base} The archive holds a path that points outside the sandbox, so nothing was unpacked.`;
  if (!raw || /^[a-z0-9]+(_[a-z0-9]+)+$/.test(raw)) return base;
  return `${base} ${raw}`;
}

export function verifyWarnThreshold(limits: { limits?: { name: string; value: number }[] } | undefined): number {
  const hit = limits?.limits?.find((l) => l.name === 'limit.backup.verify_warn_files');
  return hit && Number.isFinite(hit.value) && hit.value > 0 ? hit.value : DEFAULT_VERIFY_WARN_FILES;
}

/** A big backup gets a warning first. With no file count there is no honest number, so no warning. */
export function needsVerifyWarning(fileCount: number | null | undefined, threshold: number): boolean {
  return typeof fileCount === 'number' && Number.isFinite(fileCount) && fileCount > threshold;
}

/** Poll delay while a check runs: 3 s, then 10 s after a minute, then 15 s after five (v2 verifyPollDelay). */
export function verifyPollDelay(elapsedMs: number): number {
  if (elapsedMs < 60_000) return 3_000;
  if (elapsedMs < 300_000) return 10_000;
  return 15_000;
}

/** The folder list to save after one more is picked. The server keeps exactly the list it is sent. */
export function dirsWithNew(current: string[], added: string): string[] {
  const next = added.trim();
  const norm = (p: string) => p.trim().replace(/\\/g, '/').replace(/\/+$/, '');
  const win = (p: string) => /^[a-zA-Z]:/.test(p.trim()) || p.includes('\\');
  const same = (a: string, b: string) => (win(a) && win(b) ? norm(a).toLowerCase() === norm(b).toLowerCase() : norm(a) === norm(b));
  if (!next || current.some((d) => same(d, next))) return [...current];
  return [...current, next];
}

/** Tracked folders: backup_dirs_list (SettingsRoutes.java buildSettingsJson), with backup_dir first when missing. */
export function trackedDirs(settings: WireSettings | undefined): string[] {
  const s = rec(settings);
  const list = Array.isArray(s.backup_dirs_list) ? s.backup_dirs_list.map((d) => String(d).trim()).filter(Boolean) : [];
  const primary = str(s.backup_dir).trim();
  if (primary && !list.includes(primary)) list.unshift(primary);
  return list;
}

export function backupWriteGate(session: Pick<AuthSession, 'can_write'> | undefined): { disabled: boolean; title: string | undefined } {
  const ok = Boolean(session?.can_write);
  return { disabled: !ok, title: ok ? undefined : VIEW_ONLY_TITLE };
}

// ---------------------------------------------------------------------------------------------------------------
// Times and the week strip
// ---------------------------------------------------------------------------------------------------------------

function safeZone(zone: string | undefined): string | undefined {
  if (!zone) return undefined;
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: zone });
    return zone;
  } catch {
    return undefined;
  }
}

/** YYYY-MM-DD in the account's zone (the browser's when none is saved). */
export function dayKey(ms: number, zone?: string): string {
  const p = new Intl.DateTimeFormat('en-CA', { timeZone: safeZone(zone), year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date(ms));
  return p;
}

export function clockText(ms: number, zone?: string): string {
  return new Intl.DateTimeFormat('en-GB', { timeZone: safeZone(zone), hour: '2-digit', minute: '2-digit', hour12: false }).format(new Date(ms));
}

function headText(ms: number, zone?: string): string {
  return new Intl.DateTimeFormat('en-GB', { timeZone: safeZone(zone), weekday: 'short', day: 'numeric' }).format(new Date(ms));
}

/** "Fri 30 Oct": the full day, for a sentence. */
function fullDayText(ms: number, zone?: string): string {
  return new Intl.DateTimeFormat('en-GB', { timeZone: safeZone(zone), weekday: 'short', day: 'numeric', month: 'short' }).format(new Date(ms));
}

/** "25 Oct": the day and month the board puts in the week title. */
function dayMonthText(ms: number, zone?: string): string {
  return new Intl.DateTimeFormat('en-GB', { timeZone: safeZone(zone), day: 'numeric', month: 'short' }).format(new Date(ms));
}

/** Seven days ending today, shifted back a week for each step of offsetWeeks. Oldest first. */
export function weekRange(offsetWeeks: number, now: number, zone?: string): { keys: string[]; heads: string[]; label: string } {
  const off = Math.max(0, Math.floor(offsetWeeks));
  const keys: string[] = [];
  const heads: string[] = [];
  for (let i = 6; i >= 0; i--) {
    const ms = now - (i + off * 7) * DAY_MS;
    keys.push(dayKey(ms, zone));
    heads.push(headText(ms, zone));
  }
  const first = dayMonthText(now - (6 + off * 7) * DAY_MS, zone);
  const last = dayMonthText(now - off * 7 * DAY_MS, zone);
  const label = `${off === 0 ? 'This week, ' : ''}${first} to ${last}`;
  return { keys, heads, label };
}

export function sizeText(bytes: number | null): string {
  if (bytes === null || !Number.isFinite(bytes) || bytes < 0) return 'Size not known';
  if (bytes >= GIB / 2) return `${(Math.round((bytes / GIB) * 10) / 10).toFixed(1)} GB`;
  return `${Math.max(1, Math.round(bytes / MIB))} MB`;
}

/** Change in size against the backup made just before this one. */
export function deltaText(cur: number | null, prev: number | null): string {
  if (cur === null || prev === null) return 'No earlier backup to compare';
  const d = Math.round(((cur - prev) / GIB) * 10) / 10;
  if (d === 0) return 'Same size as the one before';
  return `${d > 0 ? '+' : '-'}${Math.abs(d).toFixed(1)} GB on the one before`;
}

/** The day card's change line: "+0.1 GB", as the board draws it. */
export function dayDeltaText(cur: number | null, prev: number | null): string {
  if (cur === null || prev === null) return '';
  const d = Math.round(((cur - prev) / GIB) * 10) / 10;
  if (d === 0) return 'Same size';
  return `${d > 0 ? '+' : '-'}${Math.abs(d).toFixed(1)} GB`;
}

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** The age in the one unit a person would say: minutes under an hour, hours under two days, then days. */
export function ageParts(hours: number): { n: number; unit: 'minute' | 'hour' | 'day' } {
  if (hours < 1) return { n: Math.max(1, Math.round(hours * 60)), unit: 'minute' };
  if (hours < 48) return { n: Math.floor(hours), unit: 'hour' };
  return { n: Math.floor(hours / 24), unit: 'day' };
}

/** "18 days", "4 hours", "1 minute". */
export function ageText(hours: number): string {
  const { n, unit } = ageParts(hours);
  return `${n} ${unit}${n === 1 ? '' : 's'}`;
}

/** The late limit as people say it: "1 day", "2 days", "36 hours". Used by the Overview card and this page. */
export function lateAfterText(hours: number): string {
  return Number.isInteger(hours / 24) && hours >= 24 ? plural(hours / 24, 'day', 'days') : plural(hours, 'hour', 'hours');
}

/** "18 hours 46 minutes old, late at 24 hours": the age bar's accessible name (DeskBackups role=img label). */
export function ageLabelText(ageHours: number, staleHours: number): string {
  const mins = Math.max(0, Math.round(ageHours * 60));
  const h = Math.floor(mins / 60);
  const m = mins % 60;
  const age = h > 0 ? `${plural(h, 'hour', 'hours')}${m > 0 ? ` ${plural(m, 'minute', 'minutes')}` : ''}` : plural(m, 'minute', 'minutes');
  return `${age} old, late at ${plural(staleHours, 'hour', 'hours')}`;
}

/** The week card's check word and its colour. The word never says "verify" (audit-004). */
function dayWord(v: VerifyWord): { word: string; tone: DayTone } {
  if (v === 'verified') return { word: 'Checked', tone: 'ink' };
  if (v === 'broken') return { word: "Can't open archive", tone: 'red' };
  if (v === 'suspicious') return { word: 'Needs a look', tone: 'warn' };
  if (v === 'pending') return { word: 'Checking now', tone: 'mute' };
  return { word: 'Not checked', tone: 'mute' };
}

function daysLeftText(days: number | null): string | null {
  if (days === null || days < 0) return null;
  if (days < 1) return 'Under a day';
  const d = Math.round(days);
  return d === 1 ? '1 day' : `${d} days`;
}

// ---------------------------------------------------------------------------------------------------------------
// The page
// ---------------------------------------------------------------------------------------------------------------

export type BackupsView = {
  status: BackupStatus;
  statusLabel: string;
  headline: string;
  /** The line under the meter: when it was made, how big, and the late limit. */
  headlineDetail: string;
  lastBackup: BackupRow | null;
  staleHours: number;
  weekLabel: string;
  weekDays: WeekDay[];
  canGoLater: boolean;
  /** Accessible name of the age bar, and its mono axis row. Empty when there is no backup to measure. */
  ageLabel: string;
  axis: string[];
  /** The stat row under the disk line. A tile with no server number behind it is not drawn. */
  stats: StatTile[];
  picked: BackupRow | null;
  pickedDelta: string;
  pickedMade: string;
  pickedFolder: string;
  pickedVerdict: string;
  pickedTag: { text: string; tone: 'good' | 'needs' | 'serious' | 'neutral' };
  pickedSteps: { checked: boolean; restored: boolean };
  checkState: string;
  restoreState: string;
  countLine: string;
  externalNote: string;
  canTestRestore: boolean;
  restore: { state: 'idle' | 'running' | 'ok' | 'error'; text: string; pct: number | null; id: string | null; forPicked: boolean };
};

export function buildBackups(input: {
  ops?: WireOpsCache;
  settings?: WireSettings;
  meta?: WireOverviewMeta;
  job?: RestoreJob;
  now: number;
  zone?: string;
  weekOffset?: number;
  pickedPath?: string | null;
}): BackupsView {
  const { now, zone } = input;
  const rows = backupRows(input.ops, now);
  const live = rec(input.ops?.backups_live);
  // BackupWriters.java:46-47 writes stale_hours (the server's own limit) next to the inventory.
  const staleHours = num(live.stale_hours) ?? num(rec(input.settings).backup_stale_hours) ?? DEFAULT_STALE_HOURS;
  const last = rows[0] ?? null;

  let status: BackupStatus = 'none';
  if (last) status = last.verify === 'broken' ? 'cant_open' : isLate(last.ageHours, staleHours) ? 'late' : 'healthy';

  const offset = Math.max(0, input.weekOffset ?? 0);
  const range = weekRange(offset, now, zone);
  const todayKey = dayKey(now, zone);
  const byDay = new Map<string, BackupRow>();
  for (const r of rows) {
    if (r.mtime === null) continue;
    const k = dayKey(r.mtime * 1000, zone);
    if (!byDay.has(k)) byDay.set(k, r);
  }
  const weekDays: WeekDay[] = range.keys.map((key, i) => {
    const r = byDay.get(key) ?? null;
    if (!r) {
      const overdue = key === todayKey && status === 'late';
      const state: DayState = overdue ? 'late' : 'none';
      return { key, head: range.heads[i], today: key === todayKey && offset === 0, tone: overdue ? 'warn' : 'mute', state, path: null, time: '', size: '', delta: '', word: overdue ? 'Late' : 'None kept' };
    }
    const idx = rows.indexOf(r);
    const prev = rows[idx + 1] ?? null;
    const state: DayState = r.verify === 'broken' ? 'cant_open' : 'made';
    const dw = dayWord(r.verify);
    return {
      key,
      head: range.heads[i],
      today: key === todayKey && offset === 0,
      tone: dw.tone,
      state,
      path: r.path,
      time: r.mtime === null ? '' : clockText(r.mtime * 1000, zone),
      size: sizeText(r.sizeBytes),
      delta: prev ? dayDeltaText(r.sizeBytes, prev.sizeBytes) : '',
      word: dw.word,
    };
  });

  const inWeek = weekDays.map((d) => d.path).filter((p): p is string => p !== null);
  const picked = rows.find((r) => r.path === input.pickedPath) ?? rows.find((r) => r.path === inWeek[inWeek.length - 1]) ?? null;
  const pIdx = picked ? rows.indexOf(picked) : -1;
  const prevOfPicked = pIdx >= 0 ? rows[pIdx + 1] ?? null : null;

  const lastWhen = last && last.mtime !== null ? `${dayKey(last.mtime * 1000, zone) === todayKey ? 'today' : fullDayText(last.mtime * 1000, zone)} at ${clockText(last.mtime * 1000, zone)}` : null;
  // The hero is one short line. The meter and the line under it carry the rest.
  let headline = 'WatchTower has not found a backup yet.';
  let headlineDetail = 'It looks in the folders listed under Disk and settings.';
  if (last) {
    const ago = last.ageHours !== null ? `Last backup ${ageText(last.ageHours)} ago.` : 'Last backup time is not known.';
    const size = sizeText(last.sizeBytes);
    const made = `Made ${lastWhen ?? 'at a time that is not known'}, ${size}.`;
    if (status === 'cant_open') {
      headline = `${ago} It can't be opened.`;
      headlineDetail = `${made} Check the next one before you rely on it.`;
    } else if (status === 'late') {
      headline = `${ago} Late.`;
      headlineDetail = `${made} WatchTower counts a backup as late after ${lateAfterText(staleHours)}.`;
    } else {
      headline = ago;
      headlineDetail = `${made}${last.verify === 'verified' ? ' It was checked.' : ''}`;
    }
  }

  const summary = rec(live.inventory_summary);
  const fileCount = num(summary.file_count) ?? rows.length;
  const countLine = rows.length === 0 && fileCount === 0
    ? 'No backups are in the folders WatchTower watches.'
    : `${fileCount} ${fileCount === 1 ? 'backup is' : 'backups are'} in the folder. Your backup tool decides what to keep.`;

  // ops-cache carries the whole projection (DiskProjectionAnalyzer.java:116-124); overview-meta is the older home of free space.
  const projOps = rec(rec(input.ops).disk_projection);
  const projMeta = rec(input.meta?.disk_projection);
  const free = num(projOps.disk_free_gb) ?? num(projMeta.disk_free_gb);
  const lasts = daysLeftText(num(projOps.days_until_full) ?? num(projMeta.days_until_full));
  const folders = trackedDirs(input.settings).length;
  // Four facts, always four, so the grid stays even. One with no server number says so.
  const stats: StatTile[] = [
    free !== null ? { label: 'Free space', value: `${(Math.round(free * 10) / 10).toLocaleString('en-US', { maximumFractionDigits: 1 })} GB`, unit: 'on the server disk' } : { label: 'Free space', value: 'Not known', muted: true },
    lasts ? { label: 'Disk lasts', value: lasts, ...(lasts === 'Under a day' ? {} : { unit: 'at this rate' }) } : { label: 'Disk lasts', value: 'Not known', muted: true },
    { label: 'Late after', value: lateAfterText(staleHours) },
    folders > 0 ? { label: 'Folders watched', value: String(folders) } : { label: 'Folders watched', value: 'None', muted: true },
  ];

  const s = rec(input.settings);
  const externalNote = s.backup_external_configured === true
    ? 'WatchTower also tracks a backup made somewhere else.'
    : 'No backup made somewhere else is tracked.';

  const job = rec(input.job) as RestoreJob;
  const js = str(job.status);
  const state = js === 'running' ? 'running' : js === 'ok' ? 'ok' : js === 'error' ? 'error' : 'idle';
  const forPicked = !job.path || !picked || job.path === picked.path;
  const restored = state === 'ok' && forPicked;
  const checked = picked?.verify === 'verified';
  const text = state === 'ok' ? 'The copy unpacked into the sandbox. Your live world was not touched.' : state === 'error' ? restoreFailureText(job.error) : state === 'running' ? 'Unpacking a copy into the sandbox.' : '';

  const stampAt = (iso: string | null) => {
    const t = iso ? Date.parse(iso) : NaN;
    return Number.isNaN(t) ? null : `${dayKey(t, zone) === todayKey ? 'today' : headText(t, zone)} at ${clockText(t, zone)}`;
  };
  const checkedWhen = picked ? stampAt(picked.checkedAt) : null;
  let pickedVerdict = '';
  let pickedTag: BackupsView['pickedTag'] = { text: 'Not checked', tone: 'neutral' };
  if (picked) {
    const pv = picked.verify;
    if (pv === 'broken') {
      pickedVerdict = "Can't open archive. It may be cut short. Make a new backup, then check that one.";
      pickedTag = { text: "Can't open archive", tone: 'serious' };
    } else if (pv === 'verified') {
      pickedVerdict = restored ? 'Checked and test restored.' : 'Checked: every file in the archive is listed. Not test restored yet.';
      pickedTag = { text: 'Checked', tone: 'good' };
    } else if (pv === 'suspicious') {
      pickedVerdict = 'The archive opens, but something looks missing. Check it again, or make a new backup.';
      pickedTag = { text: 'Needs a look', tone: 'needs' };
    } else if (pv === 'pending') {
      pickedVerdict = 'Checking now.';
      pickedTag = { text: 'Checking now', tone: 'neutral' };
    } else {
      pickedVerdict = restored ? 'Test restored. Not checked yet.' : 'Not checked yet, and not test restored.';
    }
  }
  const checkState = !picked ? '' : picked.verify === 'verified' && checkedWhen ? `Checked ${checkedWhen}, all files listed` : picked.verify === 'none' ? 'Not yet' : checkLabel(picked.verify);
  const restoreState = restored ? 'Unpacked into the sandbox' : forPicked && state === 'error' ? 'Failed' : forPicked && state === 'running' ? 'Running now' : 'Not yet';
  const pickedPath = picked?.path ?? '';
  const ageH = last?.ageHours ?? null;

  return {
    status,
    statusLabel: status === 'healthy' ? 'Healthy' : status === 'late' ? 'Late' : status === 'cant_open' ? "Can't open archive" : 'No backups',
    headline,
    headlineDetail,
    lastBackup: last,
    staleHours,
    weekLabel: range.label,
    weekDays,
    canGoLater: offset > 0,
    ageLabel: ageH !== null ? ageLabelText(ageH, staleHours) : '',
    axis: last && last.mtime !== null && ageH !== null ? meterAxisLabels(clockText(last.mtime * 1000, zone), clockText(now, zone), clockText((last.mtime + staleHours * 3600) * 1000, zone)) : [],
    stats,
    picked,
    pickedFolder: pickedPath.replace(/[\\/][^\\/]*$/, ''),
    pickedVerdict,
    pickedTag,
    pickedSteps: { checked, restored },
    checkState,
    restoreState,
    pickedDelta: picked ? deltaText(picked.sizeBytes, prevOfPicked?.sizeBytes ?? null) : '',
    pickedMade: picked && picked.mtime !== null ? `${fullDayText(picked.mtime * 1000, zone)} at ${clockText(picked.mtime * 1000, zone)}` : 'Time not known',
    countLine,
    externalNote,
    canTestRestore: picked !== null && state !== 'running',
    restore: { state, text, pct: num(job.progress_pct), id: str(job.id) || null, forPicked },
  };
}

/**
 * A failed write in plain words. 503 verify_unavailable carries its own sentence (BackupRoutes.java:197-205) and is
 * shown calmly; 409 test_restore_disabled and busy are BackupRoutes.java:243-258.
 */
export function backupErrorText(err: unknown): { kind: 'unavailable' | 'error'; text: string } {
  const e = rec(err);
  const raw = str(e.body);
  let body: Rec = {};
  try {
    body = rec(JSON.parse(raw));
  } catch {
    /* not JSON */
  }
  const code = str(body.error) || str(e.code);
  if (code === 'verify_unavailable') return { kind: 'unavailable', text: str(body.message).trim() || 'Backup checks are not running right now. Try again after the server finishes starting.' };
  if (code === 'test_restore_disabled') return { kind: 'error', text: 'Test restore is turned off on this server.' };
  if (code === 'busy') return { kind: 'error', text: 'A test restore is already running.' };
  if (code === 'path_not_allowed') return { kind: 'error', text: 'That file is outside the backup folders.' };
  if (code === 'not_found') return { kind: 'error', text: 'That backup file is no longer there. Scan the folders again.' };
  if (code === 'backups_unconfigured') return { kind: 'error', text: 'No backup folder is set yet. Add one first.' };
  if (e.status === 403) return { kind: 'error', text: VIEW_ONLY_TITLE };
  const said = str(body.error);
  if (said && !/^[a-z0-9_]+$/.test(said)) return { kind: 'error', text: said };
  const sentence = str(body.message).trim();
  return { kind: 'error', text: /\s/.test(sentence) ? sentence : 'That did not work. Try again.' };
}

// ---------------------------------------------------------------------------------------------------------------
// Cloud storage block (GET /api/backups/sources, owner only; BackupSourceService.view, SourceResult.java)
// ---------------------------------------------------------------------------------------------------------------

export type CloudKind = 'not-set-up' | 'check-off' | 'not-checked' | 'ok' | 'stale' | 'empty' | 'error' | 'unknown';
export type CloudLink = { text: string; href: string };
export type CloudRow = {
  kind: CloudKind;
  tone: 'good' | 'needs' | 'serious' | 'neutral';
  tag: string;
  /** Sentences in reading order. */
  lines: string[];
  link: CloudLink | null;
};

/** Where "Set up cloud backups" goes: its section in Settings > Backups. */
export const CLOUD_SETUP_HREF = hrefFor('settings', { panel: 'backups', focus: 'cloud' });

/**
 * One row for the block. "Set up" means a source that is on and holds a bucket, a key and a secret. `stale` means backups
 * exist but the newest is more than CLOUD.staleHours old (BackupSourceCheck.FRESH_HOURS); the server sends the error sentence.
 * A state word this page does not know gets its own neutral row.
 */
export function cloudRow(data: WireBackupsSources | undefined, now: Date): CloudRow | null {
  if (!data) return null;
  const s = data.sources.find((x) => x.id === 's3');
  if (!s || !s.enabled || !s.has_secret || !s.bucket.trim()) {
    return { kind: 'not-set-up', tone: 'neutral', tag: CLOUD.tags.notSetUp, lines: [CLOUD.notSetUp], link: { text: CLOUD.setUp, href: CLOUD_SETUP_HREF } };
  }
  const notChecked: CloudRow = { kind: 'not-checked', tone: 'neutral', tag: CLOUD.tags.notChecked, lines: [CLOUD.notChecked], link: null };
  if (!data.check_enabled) {
    return { kind: 'check-off', tone: 'neutral', tag: CLOUD.tags.off, lines: [CLOUD.off], link: { text: CLOUD.turnOn, href: hrefFor('settings', { panel: 'internet' }) } };
  }
  const last = s.last;
  if (!last) return notChecked;
  const bucket = s.bucket.trim();
  const count = typeof last.count === 'number' ? last.count : 0;
  const cut = last.truncated === true && count > 0;
  const size = typeof last.newest_size_bytes === 'number' ? sizeText(last.newest_size_bytes) : sizeText(null);
  const newestAge = last.newest_at ? formatAgo(last.newest_at, now) : '';
  const tail = [...(cut ? [CLOUD.stopped(count)] : []), ...(last.checked_at ? [CLOUD.checked(formatAgo(last.checked_at, now))] : [])];
  const row = (kind: CloudKind, tone: CloudRow['tone'], tag: string, lines: string[]): CloudRow => ({ kind, tone, tag, lines: [...lines, ...tail], link: null });
  if (last.state === 'ok') return row('ok', 'good', CLOUD.tags.ok, [CLOUD.found(count, bucket, cut), ...(newestAge ? [CLOUD.newest(newestAge, size)] : [])]);
  if (last.state === 'stale') {
    return row('stale', 'needs', CLOUD.tags.stale, [CLOUD.found(count, bucket, cut), ...(newestAge ? [CLOUD.newestOld(newestAge, size, CLOUD.staleHours)] : [])]);
  }
  if (last.state === 'empty') return row('empty', 'needs', CLOUD.tags.empty, [CLOUD.none(bucket)]);
  if (last.state === 'error') return row('error', 'serious', CLOUD.tags.error, [(last.error ?? '').trim() || CLOUD.errorFallback]);
  return row('unknown', 'neutral', CLOUD.tags.unknown, [CLOUD.unknown]);
}
