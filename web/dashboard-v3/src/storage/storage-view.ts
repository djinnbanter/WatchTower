import type { ApiError as ApiErrorType } from '../api/client';
import type { WireStorage } from '../api/wire.gen';
import { CROSS_SITE, formatBytes } from '../kit/format';
import { clock } from './clock';

export type RecoveryAction = 'restore' | 'new' | 'json';

/** WireStorage plus what StorageApi.java sends and storage.shape.json lacks. Remove when the shape catches up. */
export type StorageDoc = Omit<WireStorage, 'health' | 'latestBackup'> & {
  health: WireStorage['health'] & { cause?: string | null; since?: string | null };
  latestBackup?: { at?: string; file?: string } | null;
  pending?: string | null;
  recoveryPending?: RecoveryAction | null;
  fullDetailPendingHours?: number | null;
};

export type Choice = {
  action: RecoveryAction;
  /** The short name on the card (DeskStorageProblem). */
  heading: string;
  /** The action label: the button and the confirm dialog. */
  title: string;
  lose: string;
  /** Every choice loses data, so every confirm is a danger button. */
  danger: true;
  disabledReason?: string;
  /** Where the files are, only when the server says. */
  note?: string;
};

const NO_BACKUP = 'There is no backup to restore.';
export const OWNER_ONLY = 'Only the owner can pick how to recover.';
const FALLBACK = 'WatchTower could not make that change. Nothing was changed.';
const OWNER_REQUIRED = 'Only the owner can change where records are kept.';
const CROSS_SITE_SENTENCE = `${CROSS_SITE.title} ${CROSS_SITE.detail}`;

export const PENDING_NOTE = 'To change your mind before the restart, remove STORAGE_RECOVERY from watchtower/watchtower.conf.';
export const SAVED = 'Saved. WatchTower does this at the next restart.';
export const RESTART_SUFFIX = ' This happens at the next restart.';

const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** "Sat 17 Oct" from a `.migration-backup` folder name (`yyyy-MM-dd-HHmmss` in UTC, StorageApi.java:217-246). */
function folderDay(folder: string): string | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})-\d{6}/.exec(folder);
  if (!m) return null;
  const ms = Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
  const weekday = WEEKDAYS[new Date(ms).getUTCDay()];
  const month = MONTHS[Number(m[2]) - 1];
  return weekday && month ? `${weekday} ${Number(m[3])} ${month}` : null;
}

/** Whole MB for the size line, as the Settings Storage panel writes it. */
function wholeSize(bytes: number): string {
  return formatBytes(bytes).replace(/\.0 /, ' ');
}

export function choicesFor(storage: StorageDoc | WireStorage, timeZone?: string, now: Date = new Date()): Choice[] {
  const doc = storage as StorageDoc;
  const backup = doc.latestBackup ?? null;
  const at = backup?.at ? (clock(backup.at, timeZone, now) ?? backup.at) : null;
  const old = doc.migrationBackups?.find((b) => b.folder);
  const day = old?.folder ? folderDay(old.folder) : null;
  const oldNote = old
    ? `Old files kept: watchtower/.migration-backup/${old.folder}${typeof old.bytes === 'number' ? `, ${wholeSize(old.bytes)}` : ''}${day ? `, from the switch on ${day}` : ''}.`
    : undefined;
  const newest = backup?.file && at ? `Newest safe copy: watchtower/backups/${backup.file}, from ${at}.` : undefined;
  const jsonLose = `WatchTower goes back to JSON files and starts with them empty. ${
    day ? `Your old files from ${day} are in watchtower/.migration-backup/ if you want to copy them back by hand. ` : ''
  }Lost: everything saved in the database since then.`;
  return [
    {
      action: 'restore',
      danger: true,
      heading: 'Last backup',
      title: 'Restore the last backup',
      lose: 'The last backup becomes the database. Lost: everything since that backup, which is history, reviews, audit entries, incidents and reports.',
      ...(backup ? { note: newest } : { disabledReason: NO_BACKUP }),
    },
    {
      action: 'new',
      danger: true,
      heading: 'New database',
      title: 'Start a new database',
      lose: 'WatchTower starts an empty database. Chart history is rebuilt as the server runs. Lost: reviews, the audit trail, incidents and reports start empty. Settings and logins are kept.',
    },
    {
      action: 'json',
      danger: true,
      heading: 'JSON files',
      title: 'Go back to JSON files',
      lose: jsonLose,
      note: oldNote,
    },
  ];
}

const PENDING_WORDS: Record<RecoveryAction, string> = {
  restore: 'restore the last backup',
  new: 'start a new database',
  json: 'go back to JSON files',
};

export function pendingLine(action?: string): string | null {
  if (action === 'restore' || action === 'new' || action === 'json') return `Asked to ${PENDING_WORDS[action]} at the next restart.`;
  return null;
}

/** Storage routes send `{error: "<sentence>"}`. Guard codes such as owner_required are mapped; anything else gets one plain line. */
export function recoveryErrorText(err: unknown): string {
  const body = (err as Partial<ApiErrorType> | null)?.body;
  if (typeof body === 'string' && body) {
    try {
      const said = (JSON.parse(body) as { error?: unknown }).error;
      if (typeof said === 'string') {
        if (said === 'owner_required') return OWNER_REQUIRED;
        if (said === 'cross_site') return CROSS_SITE_SENTENCE;
        if (/\s/.test(said)) return said;
      }
    } catch {
      // Not JSON: fall through to the plain line.
    }
  }
  return FALLBACK;
}

export type Status = {
  problem: boolean;
  word: string;
  head: string;
  sub: string;
  sinceLabel: string | null;
  what: string | null;
  logHint: string | null;
};

export function isProblem(doc: StorageDoc): boolean {
  return doc.health.state === 'damaged' || doc.health.state === 'degraded';
}

/** "the last 38 hours are" for the stretch since `since`; plain words when the time is missing or very short. */
export function lostSpan(since: string | null | undefined, now: Date): string {
  const ms = since ? Date.parse(since) : Number.NaN;
  if (Number.isNaN(ms)) return 'changes since then are';
  const hours = Math.round((now.getTime() - ms) / 3_600_000);
  if (hours < 1) return 'the last few minutes are';
  if (hours === 1) return 'the last hour is';
  if (hours < 48) return `the last ${hours} hours are`;
  return `the last ${Math.round(hours / 24)} days are`;
}

export function statusFor(storage: StorageDoc | WireStorage, timeZone?: string, now: Date = new Date()): Status {
  const doc = storage as StorageDoc;
  const since = doc.health.since ? clock(doc.health.since, timeZone, now) : null;
  if (!isProblem(doc)) {
    const unchecked = doc.health.state === 'unknown';
    const said = doc.health.note?.trim();
    return {
      problem: false,
      word: unchecked ? 'Not checked' : 'Working',
      head: 'The database is fine.',
      sub: unchecked
        ? said || 'WatchTower has not checked the database yet. Nothing is wrong that it knows of.'
        : 'WatchTower is saving to it. There is nothing to recover.',
      sinceLabel: null,
      what: null,
      logHint: null,
    };
  }
  const damaged = doc.health.state === 'damaged' || doc.health.cause === 'DAMAGED';
  const at = since ? ` at ${since}` : '';
  if (damaged) {
    return {
      problem: true,
      word: 'Damaged',
      head: 'The database is damaged. Nothing new is saved.',
      sub: `WatchTower checked the database when the server started${at}, found it damaged and moved it aside. It has been watching from memory since then, so ${lostSpan(doc.health.since, now)} lost at the next restart unless you pick a way forward first.`,
      sinceLabel: since,
      what: `The file failed its check at start-up. WatchTower moved it into a folder named for the time under watchtower/corrupt-quarantine/ with a reason.txt beside it, and never deletes that folder. It doesn't start a new database on its own while a damaged file is waiting.`,
      logHint: 'The server log has the line that starts "The WatchTower database is damaged".',
    };
  }
  return {
    problem: true,
    word: 'Stopped saving',
    head: `WatchTower stopped saving${at}.`,
    sub: `Writing to the database failed${at}, so WatchTower switched to watching from memory. Everything since then is lost at the next restart. Check the server log for the reason, then pick a way forward.`,
    sinceLabel: since,
    what: `The database file is still in place. Writes to it started failing, so WatchTower copied what it had into memory and kept going.`,
    logHint: 'The server log has the line that starts "WatchTower stopped saving to its database", with the reason in brackets.',
  };
}
