import { isProblem, statusFor, type StorageDoc } from '../../storage/storage-view';
import { storageView } from './settingsView';

/** Internet use, Storage and Checks: the parts of Settings Task 9 draws that settingsView.ts does not already hold. */

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const str = (v: unknown): string => (typeof v === 'string' ? v.trim() : '');

// ---------- Internet use ----------

export const INTERNET_INTRO = 'Each call says what it sends and where it goes. Only rulebook updates start on.';
export const INTERNET_FOOT = 'Only the owner can change these.';

/** The switch label every board switch carries. */
export const switchWord = (on: boolean): 'On' | 'Off' => (on ? 'On' : 'Off');

/** One plain line under an Internet use row: where the call goes, and the other calls the same switch covers. */
export function internetGoes(hostText: string, alsoFor: readonly string[]): string {
  return alsoFor.length ? `Goes to ${hostText}. Also covers: ${alsoFor.join(', ')}.` : `Goes to ${hostText}.`;
}

/** Toast after an Internet use switch saves. */
export const internetToast = (label: string, on: boolean): string => (on ? `${label} is on.` : `${label} is off.`);

// ---------- Rules ----------

export const RULE_LOCKED_TIP = 'This rule needs a newer WatchTower';

/** POST /api/rulebook/rules/switch takes `{id, on}` (RulebookRoutes.java:392-405). */
export const ruleSwitchBody = (id: string, on: boolean) => ({ id, on });
export const UNDONE = 'Undone. The old settings are back.';

// ---------- Checks ----------

/** One sentence per check, keyed by the conf key DetectorCheckCatalog.java:14-19 sends. The server sends the name and the state. */
const CHECK_HELP: Record<string, string> = {
  WORLD_PRESSURE_ENABLED: 'Too many entities or loaded chunks in one place, like an item pile.',
  CLIENT_ON_SERVER_ISSUES_ENABLED: 'A mod made only for players’ games is in the server’s mods folder.',
  JOIN_CLINIC_ENABLED: 'Someone keeps failing to join, for example from a mod version mismatch.',
  SILENT_FAIL_DETECT_ENABLED: 'A datapack or script keeps erroring in the log without crashing anything.',
  EXTERNAL_KILL_DETECT_ENABLED: 'The server stopped with no crash report, usually the host panel or the system running out of memory.',
  WORLD_RISK_ENABLED: 'A mod you turned off still has blocks or items saved in the world.',
};

export type CheckRow = { key: string; name: string; help: string; on: boolean };

/** The check rows from `settings.checks` (SettingsRoutes.java:659). */
export function checkRows(checks: unknown): CheckRow[] {
  return (Array.isArray(checks) ? checks : [])
    .map(rec)
    .filter((c) => str(c.key))
    .map((c) => ({ key: str(c.key), name: str(c.name) || str(c.key), help: CHECK_HELP[str(c.key)] ?? '', on: c.enabled === true }));
}

/** POST /api/settings takes the check switches as `{checks: {KEY: bool}}` (SettingsRoutes.java:375-379). */
export const checkBody = (key: string, on: boolean) => ({ checks: { [key]: on } });
export const checkToast = (name: string, on: boolean): string => (on ? `${name} is on again.` : `${name} is off. It no longer raises issues.`);

// ---------- Storage ----------

const SAVED_SWITCH = 'Set. The switch happens at the next restart.';
const CANCELLED = 'Switch cancelled. Records stay in the database.';
export const storageToasts = { switched: SAVED_SWITCH, cancelled: CANCELLED, cancelledJson: 'Switch cancelled. Records stay in JSON files.' } as const;
export const STORAGE_FOOT = 'Recovery choices show up here only if the database has a problem. Only the owner can change where records are kept.';
export const OLD_FILES_NOTE = 'The JSON files from before the switch, moved aside. WatchTower never deletes them; remove the folder yourself once you are happy.';
export const FULL_DETAIL_NOTE = 'How long the database keeps every reading before it thins them out to hourly ones.';
export const FULL_DETAIL_JSON = 'JSON files always keep 1 day of full detail. Switch to the database to keep more.';

/** POST /api/storage/engine takes `{engine}` (StorageRoutes.java:134). */
export const engineBody = (to: 'sqlite' | 'json') => ({ engine: to });
/** POST /api/storage/full-detail takes `{hours}`, one of the choices the server sent (StorageRoutes.java:202-228). */
export const fullDetailBody = (hours: number) => ({ hours });

const KB = 1024;
const MB = KB * 1024;
const GB = MB * 1024;
/** "412 MB", "1.6 GB", "387 GB": whole numbers from 10 up, one decimal under. */
export function sizeWord(bytes: unknown): string {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes < 0) return '';
  if (bytes >= GB) {
    const g = bytes / GB;
    return `${g >= 10 ? Math.round(g) : Math.round(g * 10) / 10} GB`;
  }
  if (bytes >= MB) return `${Math.round(bytes / MB)} MB`;
  return `${Math.max(bytes > 0 ? 1 : 0, Math.round(bytes / KB))} KB`;
}

const dayWord = (hours: number) => `${hours / 24} ${hours === 24 ? 'day' : 'days'}`;

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];

/** "Sat 17 Oct at 09:15" in the zone, from parts so the shape does not depend on the browser's locale. */
export function moveWhen(iso: string, timeZone?: string): string | null {
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return null;
  const parts = (zone?: string) => {
    const f = new Intl.DateTimeFormat('en-GB', { timeZone: zone, weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
    return Object.fromEntries(f.formatToParts(ms).map((p) => [p.type, p.value]));
  };
  let p: Record<string, string>;
  try {
    p = parts(timeZone);
  } catch {
    p = parts(undefined);
  }
  return `${p.weekday} ${p.day} ${p.month} at ${p.hour}:${p.minute}`;
}

/** The sentence under the engine head. The server sends kind, at, ok and message, no name (StorageApi.java:195-205, StorageFacts.java:18), so "by ella" is not drawn. */
export function lastMoveLine(doc: StorageDoc, timeZone?: string): string | null {
  const m = doc.lastMove;
  if (!m?.at) return null;
  const when = moveWhen(m.at, timeZone);
  if (!when) return null;
  const toDb = m.kind !== 'export';
  if (m.ok === false) {
    const said = (m.message ?? '').trim();
    return `The last move ${toDb ? 'to the database' : 'back to JSON files'}, on ${when}, did not finish.${said ? ` ${said.replace(/\.?$/, '.')}` : ''}`;
  }
  return toDb ? `Moved to the database on ${when}. Every page reads from it.` : `Moved back to JSON files on ${when}. Every page reads from the files.`;
}

export type OldFile = { date: string; folder: string; path: string; size: string };

/** `migrationBackups[]` rows (StorageApi.java:217-246). The folder is `yyyy-MM-dd-HHmmss` in UTC, with `-replaced` after it for a replaced set (StorageImport.java:602-609, StorageExport.java:352). */
export function oldFiles(doc: Pick<StorageDoc, 'migrationBackups'>): OldFile[] {
  return (Array.isArray(doc.migrationBackups) ? doc.migrationBackups : [])
    .filter((b) => typeof b.folder === 'string' && b.folder !== '')
    .map((b) => {
      const folder = b.folder as string;
      const m = /^(\d{4})-(\d{2})-(\d{2})-\d{6}/.exec(folder);
      const month = m ? MONTHS[Number(m[2]) - 1] : undefined;
      return {
        date: m && month ? `${Number(m[3])} ${month} ${m[1]}` : '',
        folder,
        path: `watchtower/.migration-backup/${folder}`,
        size: sizeWord(b.bytes),
      };
    });
}

export type Fact = { k: string; v: string };

/** Database size, total with the backup copies, free space (StorageUsage, storage.shape.json usage). Database size is live only and left out when the server did not send it. */
export function storageFacts(doc: Pick<StorageDoc, 'usage'>): Fact[] {
  const u = doc.usage;
  const out: Fact[] = [];
  if (typeof u?.databaseBytes === 'number') out.push({ k: 'Database size', v: sizeWord(u.databaseBytes) });
  const n = typeof u?.backupCount === 'number' ? u.backupCount : 0;
  const total = sizeWord(u?.totalBytes);
  if (total) out.push({ k: n > 0 ? `Total with ${n} backup ${n === 1 ? 'copy' : 'copies'}` : 'Total on disk', v: total });
  const free = sizeWord(u?.freeBytes);
  if (free) out.push({ k: 'Free on this disk', v: free });
  return out;
}

export type EngineModel = {
  engineLabel: string;
  /** The word on the tag: Working, Not checked, Damaged or Stopped saving. */
  health: string;
  problem: boolean;
  lastMove: string | null;
  pending: string | null;
  /** Cancel shows only while a switch waits, and only for the owner. */
  canCancel: boolean;
  /** The switch button shows for the owner when nothing waits and nothing blocks it. */
  canSwitch: boolean;
  /** Why the owner cannot switch right now. */
  blocked: string | null;
  switchLabel: string;
  switchTo: 'sqlite' | 'json';
  confirm: { text: string; yes: string; no: string };
  owner: boolean;
  facts: Fact[];
  detail: { note: string; running: string; locked: boolean; chips: { hours: number; label: string; pressed: boolean }[]; pendingLine: string | null };
  oldFiles: OldFile[];
};

const CONFIRM = {
  json: {
    text: 'WatchTower copies its records back to JSON files at the next restart and keeps the database as watchtower.db.disabled, so you can switch again later. The server keeps running on the database until then.',
    no: 'Keep the database',
  },
  sqlite: {
    text: 'WatchTower copies its JSON records into the database at the next restart and moves the old files aside, so you can switch again later. The server keeps running on JSON files until then.',
    no: 'Keep JSON files',
  },
} as const;

/** The Settings storage section for any role (board DeskSettings Storage). Built on storageView so the blocked reasons and the choices stay in one place. */
export function engineModel(doc: StorageDoc, role: string | undefined, timeZone?: string, now: Date = new Date()): EngineModel {
  const base = storageView(doc as never, role, timeZone, now);
  const owner = role === 'owner';
  const pending = doc.pending ?? null;
  const status = statusFor(doc, timeZone, now);
  const running = typeof doc.fullDetailHours === 'number' ? doc.fullDetailHours : 24;
  const picked = typeof doc.fullDetailPendingHours === 'number' ? doc.fullDetailPendingHours : running;
  return {
    engineLabel: base.engineLabel,
    health: status.word,
    problem: base.problem,
    lastMove: lastMoveLine(doc, timeZone),
    pending:
      pending === 'export'
        ? 'Switching back to JSON files at the next restart. Until then the server keeps using the database.'
        : pending === 'import'
          ? 'Switching to the database at the next restart. Until then the server keeps using JSON files.'
          : null,
    canCancel: owner && !!pending,
    canSwitch: owner && !pending && !base.switchBlocked,
    blocked: base.switchBlocked,
    switchLabel: base.switchTo === 'json' ? 'Switch back to JSON files' : 'Switch to the database',
    switchTo: base.switchTo,
    confirm: { text: CONFIRM[base.switchTo].text, yes: 'Switch at the next restart', no: CONFIRM[base.switchTo].no },
    owner,
    facts: storageFacts(doc),
    detail: {
      note: base.engine === 'sqlite' ? FULL_DETAIL_NOTE : FULL_DETAIL_JSON,
      running: dayWord(running),
      locked: base.detail.locked,
      chips: base.detail.choices.map((c) => ({ hours: c.hours, label: c.label, pressed: c.hours === picked })),
      pendingLine: doc.fullDetailPendingHours != null && doc.fullDetailPendingHours !== running ? `Changes to ${dayWord(doc.fullDetailPendingHours)} at the next restart.` : null,
    },
    oldFiles: oldFiles(doc),
  };
}

/** True when the Settings storage section is the recovery page instead (board DeskStorageProblem). */
export const storageNeedsRecovery = (doc: StorageDoc): boolean => isProblem(doc);
