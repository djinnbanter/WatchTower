import type { WireOpsCache, WireOverviewMeta } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import type { BackupRow, RestoreJob } from '../backups/types';
import { ageParts, ageText, backupRows, buildBackups, clockText, dayKey, lateAfterText, restoreFailureText, sizeText } from '../backups/view';

// The Overview Backups card (design 1, picked by the maintainer for beta.3): one answer, one big age,
// a 14 day strip and one muted detail line. Everything comes from ops-cache backups_live (BackupWriters.java),
// overview meta, and the test restore job (GET /api/backups/test-restore/status).

export const STRIP_DAYS = 14;
/**
 * The collector lists the newest 15 files (CraftyCollector.buildBackupInventory(..., 15)). When the list is full, days
 * older than its oldest file are unknown, not empty. A server flag would be cleaner than counting: see the lane 4 report.
 */
export const INVENTORY_CAP = 15;

const DAY_MS = 86_400_000;

export type BackupCellState = 'made' | 'broken' | 'none' | 'nodata';

export type BackupCell = {
  key: string;
  state: BackupCellState;
  today: boolean;
  /** Spoken name of the cell. */
  aria: string;
  /** Short text shown on hover and focus. Empty for a day with nothing to say. */
  tip: string;
};

export type BackupsCardState = 'ok' | 'late' | 'cant_open' | 'looks_off' | 'restore_failed' | 'checking' | 'never' | 'not_set_up' | 'elsewhere';

export type BackupsCard = {
  state: BackupsCardState;
  ageHours: number | null;
  /** The status word at the top right. */
  word: string;
  tone: 'neutral' | 'needs' | 'serious';
  answer: string;
  big: { value: string; unit: string; serious: boolean } | null;
  strip: { count: string; aria: string; from: string; cells: BackupCell[] } | null;
  detail: string;
  watch: boolean;
  href: string;
};

export type BackupsCardInput = {
  ops?: WireOpsCache;
  meta?: WireOverviewMeta;
  /** The newest test restore job, if the page has read it. */
  restore?: RestoreJob;
  nowMs: number;
  zone: string | undefined;
};

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const plural = (n: number, one: string) => `${n} ${n === 1 ? one : `${one}s`}`;

function labelOf(key: string): { weekday: string; day: string; mon: string } {
  const d = new Date(`${key}T12:00:00Z`);
  const f = (o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', ...o }).format(d);
  return { weekday: f({ weekday: 'short' }), day: f({ day: 'numeric' }), mon: f({ month: 'short' }) };
}

function cellsFor(rows: BackupRow[], nowMs: number, zone: string | undefined, truncated = false): { cells: BackupCell[]; made: number; keys: string[] } {
  const todayKey = dayKey(nowMs, zone);
  const keys: string[] = [];
  for (let i = STRIP_DAYS - 1; i >= 0; i--) keys.push(dayKey(nowMs - i * DAY_MS, zone));
  const dated = rows.filter((r) => r.mtime !== null);
  const byDay = new Map<string, BackupRow[]>();
  for (const r of dated) {
    const k = dayKey(r.mtime! * 1000, zone);
    byDay.set(k, [...(byDay.get(k) ?? []), r]);
  }
  const coverFrom = truncated && dated.length > 0 ? dayKey(dated[dated.length - 1]!.mtime! * 1000, zone) : null;
  let made = 0;
  const cells = keys.map((key): BackupCell => {
    const { weekday, day, mon } = labelOf(key);
    const name = `${weekday} ${day} ${mon}`;
    const today = key === todayKey;
    const found = byDay.get(key);
    if (found) {
      made += found.length;
      const newest = found[0]!;
      const size = sizeText(newest.sizeBytes);
      const broken = newest.verify === 'broken';
      const many = found.length > 1 ? `, ${found.length} backups, newest first` : '';
      return {
        key,
        state: broken ? 'broken' : 'made',
        today,
        aria: `${name}${today ? ', today' : ''}, ${size}${many}${broken ? ", can't be opened" : ''}`,
        tip: `${name}: ${size}${broken ? ", can't be opened" : ''}`,
      };
    }
    if (coverFrom !== null && key < coverFrom) return { key, state: 'nodata', today, aria: `${name}${today ? ', today' : ''}, no data`, tip: '' };
    return { key, state: 'none', today, aria: `${name}${today ? ', today' : ''}, no backup`, tip: '' };
  });
  return { cells, made, keys };
}

function whenWord(ms: number, nowMs: number, zone: string | undefined): string {
  const key = dayKey(ms, zone);
  if (key === dayKey(nowMs, zone)) return 'today';
  if (key === dayKey(nowMs - DAY_MS, zone)) return 'yesterday';
  const { day, mon } = labelOf(key);
  return `on ${day} ${mon}`;
}

/** What the test restore job really proves: the archive unpacked, and (by the findings) level.dat and region files were in it. */
function restoreSentence(job: RestoreJob, nowMs: number, zone: string | undefined): { text: string; failed: boolean; running: boolean } | null {
  if (job.status === 'running') return { text: 'A test restore is running on it.', failed: false, running: true };
  if (job.status === 'error') return { text: restoreFailureText(job.error), failed: true, running: false };
  if (job.status !== 'ok') return null;
  const at = job.finished_at ? Date.parse(job.finished_at) : NaN;
  const when = Number.isNaN(at) ? '' : ` ${whenWord(at, nowMs, zone)}`;
  const findings = job.verify?.findings ?? [];
  const missing = findings.some((f) => f.startsWith('missing:'));
  if (missing) return { text: `Test restore unpacked it${when}, but some world files look missing.`, failed: false, running: false };
  const world = findings.includes('has_level.dat') && findings.includes('has_region_mca');
  return { text: `Test restore passed${when}. It unpacked${world ? ', and the world files were inside' : ''}.`, failed: false, running: false };
}

function checkSentence(row: BackupRow): string {
  if (row.verify === 'verified') return 'Checked: every file in the archive is listed.';
  if (row.verify === 'pending') return 'Being checked now.';
  if (row.verify === 'suspicious') return 'It opens, but something looks missing.';
  if (row.verify === 'broken') return "It can't be opened.";
  return 'Not checked yet.';
}

export function buildBackupsCard(input: BackupsCardInput): BackupsCard | null {
  const { ops, meta, nowMs, zone } = input;
  const href = hrefFor('backups');
  const nudge = meta?.backup_nudge?.active === true;
  const rows = backupRows(ops, nowMs);
  const last = rows[0] ?? null;
  const mode = meta?.backup_mode ?? '';
  const live = rec(ops?.backups_live);
  const bv = buildBackups({ ops, meta, now: nowMs, zone });
  const stale = lateAfterText(bv.staleHours);

  if (!last) {
    const looked = Boolean(meta?.backups_scanned_at) || ops?.backups_live !== undefined;
    if (!meta && !ops) return null;
    if (mode === 'external_only') {
      const tldr = meta?.backup_external_tldr;
      return {
        state: 'elsewhere', ageHours: null, word: 'Elsewhere', tone: tldr?.stale ? 'needs' : 'neutral',
        answer: tldr?.label?.trim() || 'WatchTower tracks a backup made somewhere else.',
        big: null, strip: null,
        detail: 'No backup folder on this server is watched. Add one on the Backups page if your backup tool also writes here.',
        watch: tldr?.stale === true || nudge, href,
      };
    }
    if (mode === 'none') {
      return {
        state: 'not_set_up', ageHours: null, word: 'Not set up', tone: 'neutral',
        answer: 'No backup folder is set up.',
        big: null, strip: null,
        detail: 'Add the folder your backup tool writes to and WatchTower will watch it.',
        watch: nudge, href,
      };
    }
    if (!looked && !nudge && mode === '') return null;
    const { cells } = cellsFor([], nowMs, zone);
    return {
      state: looked ? 'never' : 'checking', ageHours: null,
      word: looked ? 'None found' : 'Checking', tone: looked ? 'needs' : 'neutral',
      answer: looked ? `No backup found yet. Backups count as late after ${stale}.` : 'WatchTower has not looked in the backup folders yet.',
      big: null,
      strip: { count: '0 backups', aria: 'Backups in the last 14 days: none', from: `${labelOf(cells[0]!.key).day} ${labelOf(cells[0]!.key).mon}`, cells },
      detail: looked ? 'WatchTower has not found a backup file in the folders it watches.' : 'The first look happens shortly after the server starts.',
      watch: nudge || looked, href,
    };
  }

  const ageHours = last.ageHours;
  const job = input.restore && input.restore.path && input.restore.path === last.path ? input.restore : null;
  const restore = job ? restoreSentence(job, nowMs, zone) : null;
  const checking = last.verify === 'pending' || restore?.running === true;

  let state: BackupsCardState = 'ok';
  if (bv.status === 'cant_open') state = 'cant_open';
  else if (bv.status === 'late') state = 'late';
  else if (restore?.failed) state = 'restore_failed';
  else if (last.verify === 'suspicious') state = 'looks_off';
  else if (checking) state = 'checking';

  const parts = ageHours !== null ? ageParts(ageHours) : null;
  const dur = ageHours !== null ? ageText(ageHours) : null;
  let answer: string;
  if (state === 'cant_open') answer = "The newest backup can't be opened. Check the next one before you rely on it.";
  else if (dur === null) answer = 'WatchTower could not read when the newest backup was made.';
  else if (state === 'late') answer = `No backup for ${dur}. Backups count as late after ${stale}.`;
  else if (state === 'restore_failed') answer = `Last backup ${dur} ago. Its test restore failed.`;
  else if (state === 'looks_off') answer = `Last backup ${dur} ago. It opens, but something looks missing.`;
  else if (state === 'checking') answer = `Last backup ${dur} ago. WatchTower is checking it now.`;
  else answer = `Last backup ${dur} ago. Backups count as late after ${stale}.`;

  const word = { ok: 'OK', late: 'Late', cant_open: "Can't open", looks_off: 'Needs a look', restore_failed: 'Needs a look', checking: 'Checking', never: '', not_set_up: '', elsewhere: '' }[state];
  const tone: BackupsCard['tone'] = state === 'late' || state === 'cant_open' ? 'serious' : state === 'ok' || state === 'checking' ? 'neutral' : 'needs';

  const { cells, made } = cellsFor(rows, nowMs, zone, live.inventory_truncated === true);
  const first = labelOf(cells[0]!.key);
  const madeDays = cells.filter((c) => c.state === 'made' || c.state === 'broken').length;
  const aria = made === 0 ? 'Backups in the last 14 days: none' : `Backups in the last 14 days: ${plural(made, 'backup')} on ${plural(madeDays, 'day')}`;

  const sentences: string[] = [];
  if (last.mtime !== null) {
    const ms = last.mtime * 1000;
    const key = dayKey(ms, zone);
    const when = key === dayKey(nowMs, zone) ? `today ${clockText(ms, zone)}` : `${labelOf(key).day} ${labelOf(key).mon}`;
    sentences.push(`Last one: ${when}${last.sizeBytes !== null ? `, ${sizeText(last.sizeBytes)}` : ''}.`);
  }
  sentences.push(restore && !restore.running ? restore.text : checkSentence(last));
  if (restore?.running) sentences.push(restore.text);
  const lb = rec(live.last_backup);
  if (lb.same_volume === true) sentences.push('It sits on the same disk as the server.');
  else if (lb.volume_relation === 'separate') sentences.push('It sits on a different disk from the server.');
  if (mode === 'hybrid') sentences.push('A backup made somewhere else is tracked too.');
  if (cells.some((c) => c.state === 'nodata')) sentences.push(`Blank days are not known: WatchTower lists only the ${INVENTORY_CAP} newest files.`);

  return {
    state,
    ageHours,
    word,
    tone,
    answer,
    big: parts ? { value: String(parts.n), unit: `${parts.unit}${parts.n === 1 ? '' : 's'} old`, serious: state === 'late' || state === 'cant_open' } : null,
    strip: { count: plural(made, 'backup'), aria, from: `${first.day} ${first.mon}`, cells },
    detail: sentences.join(' '),
    watch: nudge || state === 'late' || state === 'cant_open' || state === 'restore_failed' || state === 'looks_off',
    href,
  };
}
