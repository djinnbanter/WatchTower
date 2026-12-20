/** Pure screen logic for the setup wizard: the rail, the footer, the look-back and the switch rows. */
import { ACCENT_CHOICES, THEME_CHOICES, normalizeAccent, normalizeTheme, resolveTheme } from '../../app/appearance';
import { ACCENT_NAMES, BUTTONS, CHECK, DONE, HISTORY, REVIEW, S3, THEME_NAMES } from './setupCopy';
import { STEPS, finishRecord, minutesLeft, type ConnectionRow, type DiscoveryState, type ReviewRow, type SetupRecord } from './setupView';

export type RailState = 'done' | 'current' | 'locked';

/** One rail row per step. A passed optional step that was put off reads as skipped. */
export function railStates(current: number, deferred: { backups?: boolean; totp?: boolean }): { id: string; title: string; state: RailState; skipped: boolean }[] {
  return STEPS.map((s, i) => ({
    id: s.id,
    title: s.title,
    state: i < current ? 'done' : i === current ? 'current' : 'locked',
    skipped: i < current && ((s.id === 'backups' && deferred.backups === true) || (s.id === 'two-step' && deferred.totp === true)),
  }));
}

/** You can only go back to a finished step. */
export const canJump = (target: number, current: number): boolean => target >= 0 && target < current;

export const progressLabel = (idx: number): string => `Step ${idx + 1} of ${STEPS.length}`;
export const progressPercent = (idx: number): number => Math.round((Math.max(0, idx) / STEPS.length) * 100);
export function timeLeftLabel(idx: number): string {
  const m = minutesLeft(idx);
  return m <= 1 ? 'About a minute left' : `About ${m} minutes left`;
}

/** The footer: Back hidden on the first step, the primary label, and why Next is off. */
export function footerModel(idx: number, reason: string): { showBack: boolean; nextLabel: string; blocked: boolean; reason: string } {
  return {
    showBack: idx > 0,
    nextLabel: idx === 0 ? BUTTONS.start : idx === STEPS.length - 1 ? BUTTONS.finish : BUTTONS.next,
    blocked: reason !== '',
    reason,
  };
}

/** A bad own look-back number stops Continue and says why; otherwise the step's own reason stands. */
export const historyReason = (daysInvalid: boolean, base: string): string => (daysInvalid ? HISTORY.badDays : base);

/** Pause records are posted only when the saved record was read, so an old completedAt is never overwritten blind. */
export const shouldPostPause = (readFailed: boolean): boolean => !readFailed;

/** Continue on Connections waits for both reads, but a failed read ends the wait: the step then shows its own read-failed line. */
export const connectionsReadiness = (owner: boolean, outbound: unknown, settings: unknown, outboundFailed: boolean, settingsFailed: boolean): boolean =>
  !owner || (!!outbound && !!settings) || outboundFailed || settingsFailed;

/** Chains a write behind the ones before it. A failed write settles quietly, so a later write can still wait on the chain. */
export function queueWrite(prev: Promise<void>, run: () => Promise<unknown>): Promise<void> {
  return prev.then(run).then(
    () => undefined,
    () => undefined,
  );
}

/** The "Your own" box: a whole number of days, 1 to 30, or null. */
export function customDays(text: string): number | null {
  const t = text.trim();
  if (!/^\d+$/.test(t)) return null;
  const n = Number(t);
  return n >= 1 && n <= 30 ? n : null;
}

export const lookbackPreset = (days: number): 1 | 7 | 30 | null => (days === 1 || days === 7 || days === 30 ? days : null);

/** The saved look-back as whole days, 1 to 30. */
export function daysFromSettings(settings: { lookback_hours?: unknown } | undefined): number {
  const h = settings?.lookback_hours;
  if (typeof h !== 'number' || !Number.isFinite(h)) return 1;
  return Math.min(30, Math.max(1, Math.round(h / 24)));
}

/** The engine POST goes out only when SQLite was picked, can start here, and is not the engine already. */
/** New installs start on SQLite when it can start here; plain files are the fallback. */
/**
 * New installs start on SQLite. A server already running on plain files stays preselected on plain files (maintainer, 14 Dec
 * 2026: nothing moves behind the owner's back); the owner can still pick SQLite.
 */
export const defaultEngine = (canPickSqlite: boolean, current?: string): 'json' | 'sqlite' =>
  current === 'json' ? 'json' : canPickSqlite ? 'sqlite' : 'json';

export const engineWriteNeeded = (picked: 'json' | 'sqlite', current: string | undefined, canPickSqlite: boolean): boolean =>
  picked === 'sqlite' && canPickSqlite && current !== 'sqlite';

type Picked = Record<string, boolean>;
const parentOf = (rows: readonly ConnectionRow[], r: ConnectionRow): ConnectionRow | undefined => (r.parent ? rows.find((x) => x.key === r.parent) : undefined);

/** What the switch shows: the pick if there is one, else the server value, and always off while the parent is off. */
export function rowOn(rows: readonly ConnectionRow[], picked: Picked, r: ConnectionRow): boolean {
  const up = parentOf(rows, r);
  return (picked[r.key] ?? r.on) && (!up || rowOn(rows, picked, up));
}

export const rowDisabled = (rows: readonly ConnectionRow[], picked: Picked, r: ConnectionRow): boolean => {
  const up = parentOf(rows, r);
  return r.locked || (!!up && !rowOn(rows, picked, up));
};

export function togglePick(rows: readonly ConnectionRow[], picked: Picked, r: ConnectionRow): Picked {
  if (rowDisabled(rows, picked, r)) return picked;
  return { ...picked, [r.key]: !rowOn(rows, picked, r) };
}

/** Colours for the static preview card. */
export function previewPalette(theme: string, accent: string, systemLight: boolean): { bg: string; card: string; ink: string; accent: string } {
  const choice = normalizeTheme(theme) ?? 'dark';
  const applied = resolveTheme(choice, systemLight);
  const t = THEME_CHOICES.find((x) => x.id === applied) ?? THEME_CHOICES[0]!;
  const a = ACCENT_CHOICES.find((x) => x.id === (normalizeAccent(accent) ?? 'amber')) ?? ACCENT_CHOICES[0]!;
  return { bg: t.previewBg, card: t.previewCard, ink: t.previewInk, accent: a.hex };
}

// ---------- first check, backups, two-step, review, finish ----------

type Rec = Record<string, unknown>;

/** The finish write. Only this body sets completedAt (REQ, P1): pause and defer never do. */
export const finishBody = (prev: SetupRecord | undefined, now: number): { state: SetupRecord } => ({ state: finishRecord(prev, now) });

/** A finished first check saves discovery: ok in the record. Anything else saves nothing. */
export const discoveryPatch = (s: DiscoveryState): Rec => (s.phase === 'done' ? { discovery: 'ok' } : {});
export const issuesCount = (s: DiscoveryState): number | null => (s.phase === 'done' ? s.counts.issues : null);

export { s3Body, s3Outcome, s3Problem, type S3Form } from '../backups/cloudForm';
import { s3Body, type S3Form } from '../backups/cloudForm';

/** The three writes in the order they must run: the storage details first, then the cloud check switch, then the check. */
export const s3Requests = (f: S3Form): { method: 'PUT' | 'POST'; path: '/api/backups/sources' | '/api/settings' | '/api/backups/sources/check'; body?: unknown }[] => [
  { method: 'PUT', path: '/api/backups/sources', body: s3Body(f) },
  { method: 'POST', path: '/api/settings', body: { internetUse: { BACKUP_CLOUD_CHECK_ENABLED: true } } },
  { method: 'POST', path: '/api/backups/sources/check' },
];

export const webhookAddress = (origin: string): string => origin.replace(/\/+$/, '') + '/api/backups/heartbeat';

export function backupSummary(kind: 'folder' | 's3' | 'other' | 'none', detail: string): string {
  if (kind === 'folder') return 'Folder: ' + detail.trim();
  if (kind === 's3') return 'S3-style storage, bucket ' + detail.trim();
  return kind === 'other' ? 'Reported by a script' : 'Not tracked';
}

/** Recovery codes: none yet, on screen and not ticked, ticked. An account that was already enrolled needs none. */
export type CodesPhase = 'none' | 'shown' | 'saved';
export const tfaGate = (already: boolean, phase: CodesPhase): { on: boolean; codesSaved: boolean } =>
  already ? { on: true, codesSaved: true } : { on: phase !== 'none', codesSaved: phase === 'saved' };

export const laterNames = (rows: readonly ReviewRow[]): string[] => rows.filter((r) => r.later).map((r) => (r.step === 'backups' ? 'backups' : 'two-step sign-in'));
export const laterNote = (names: readonly string[]): string => (names.length ? REVIEW.laterNote(names.join(' and '), names.length > 1) : '');

/** reviewRows writes a code count. With none to show (already enrolled before this visit) the row just says On. */
export const rowsWithCodes = (rows: readonly ReviewRow[], codes: number): ReviewRow[] =>
  rows.map((r) => (r.step === 'two-step' && !r.later && codes === 0 ? { ...r, v: REVIEW.tfaOn } : r));

export const doneBadge = (n: number | null): string => (n ? DONE.badge(n) : '');

// ---------- rail sub labels and the finished rail (board DeskSetup subFor) ----------

export type RailFacts = { theme: string; accent: string; days: number; engine: 'json' | 'sqlite'; internetOn: number; issues: number | null; backup: string; tfa: boolean };

/** The small line under each step name. Steps ahead show Optional on the two optional ones; passed steps say what was picked. `finished` treats every step as passed. */
export function railSubs(current: number, finished: boolean, deferred: { backups?: boolean; totp?: boolean }, f: RailFacts): { text: string; warn: boolean }[] {
  const states = railStates(finished ? STEPS.length : current, deferred);
  return STEPS.map((s, i) => {
    const row = states[i]!;
    if (row.state !== 'done') return { text: s.optional ? 'Optional' : '', warn: false };
    if (s.id === 'look') return { text: `${THEME_NAMES[f.theme]?.[0] ?? f.theme} · ${ACCENT_NAMES[f.accent] ?? f.accent}`, warn: false };
    if (s.id === 'history') return { text: `${f.days === 1 ? '1 day' : `${f.days} days`} · ${f.engine === 'sqlite' ? 'SQLite database' : 'Plain files'}`, warn: false };
    if (s.id === 'connections') return { text: f.internetOn > 0 ? `${f.internetOn} turned on` : 'Nothing online', warn: false };
    if (s.id === 'first-check') {
      if (f.issues === null) return { text: '', warn: false };
      return { text: f.issues === 0 ? 'Nothing to look at' : `${f.issues} ${f.issues === 1 ? 'thing' : 'things'} to look at`, warn: false };
    }
    if (s.id === 'backups') return f.backup && !row.skipped ? { text: f.backup, warn: false } : { text: 'Set up later', warn: true };
    if (s.id === 'two-step') return f.tfa && !row.skipped ? { text: 'On', warn: false } : { text: 'Skipped for now', warn: true };
    return { text: '', warn: false };
  });
}

/** The rail's progress block. Finished reads "Setup finished" and "All done" with a full bar. */
export function railProgress(idx: number, finished: boolean): { label: string; time: string; percent: number; finished: boolean } {
  if (finished) return { label: 'Setup finished', time: 'All done', percent: 100, finished: true };
  return { label: progressLabel(idx), time: timeLeftLabel(idx), percent: progressPercent(idx), finished: false };
}

/** The failure heading names the stage the first check stopped in, when it is known (board: stopped while analysing server health). */
export const checkFailHead = (stageIndex: number | undefined): string => {
  const what = stageIndex === undefined ? undefined : CHECK.failWhile[stageIndex];
  return what ? `The first check stopped while it was ${what}.` : CHECK.failHead;
};
