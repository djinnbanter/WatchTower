import { formFromSettings, internetBody, withRulebookSource } from './settingsView';
import { VIEW_ONLY_TITLE } from '../mods/view';
import { stampLabel } from './whenLabels';

/**
 * Rulebook updates block at the top of Settings > Rules (stage 8, M5, P16). Ported from v2
 * features/rulebook/rulebookUpdate.ts. Fields are the ones GET /api/rulebook sends under `update`
 * (RulebookRoutes.java updateObject); the wire shape types every string as null, so each is read through a guard.
 */

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const text = (v: unknown): string | null => {
  if (typeof v !== 'string') return null;
  const t = v.trim();
  return t ? t : null;
};

export type UpdateAction = 'check' | 'builtin' | 'official' | 'pin' | 'rollback';
export type SourceWord = 'official' | 'builtin';

export type UpdateView = {
  updatesEnabled: boolean;
  source: string | null;
  pin: string | null;
  loadedVersion: string | null;
  loadedAt: string | null;
  previousVersion: string | null;
  lastCheckAt: string | null;
  lastResult: string | null;
  lastReason: string | null;
  /** Optional: newer servers name the failure (`not_published`); older ones send only the sentence. */
  lastReasonCode: string | null;
  importResult: string | null;
  importReason: string | null;
};

export type PlateLine = { label: string; value: string };

export const ROLLBACK_NOTE = 'Rolling back also pins updates to that version.';
export const NO_ROLLBACK_TIP = 'There is no previous rulebook to go back to yet.';

export const NO_ROLLBACK_TEXT = 'Roll back is off until a newer rulebook has replaced the first one.';
export const SETTINGS_LOADING_TIP = 'Still loading your settings.';
export const OWNER_ONLY_SWITCH_TEXT = 'Only the owner can turn rulebook updates on or off.';
export const PIN_PLACEHOLDER = 'e.g. 2026.12.15';
export const VIEW_ONLY_ACTIONS_TEXT = 'Only admins and the owner can change the rulebook.';

/** The pin field in the Advanced fold: a set pin shows with one Clear button; no pin shows the box and one Pin button. */
export type PinView = { pinned: string | null; button: 'Clear pin' | 'Pin'; canPress: boolean };
export function pinView(v: UpdateView, role: string | undefined, input: string): PinView {
  const can = role === 'owner' || role === 'admin';
  if (v.pin) return { pinned: v.pin, button: 'Clear pin', canPress: can };
  return { pinned: null, button: 'Pin', canPress: can && input.trim() !== '' && pinProblem(input) === null };
}

/** The source and rollback buttons worth showing: only the one that would change something. */
export function shownActions(v: UpdateView, source: SourceWord): Array<'builtin' | 'official' | 'rollback'> {
  const out: Array<'builtin' | 'official' | 'rollback'> = [source === 'official' ? 'builtin' : 'official'];
  if (v.previousVersion) out.push('rollback');
  return out;
}

export function parseUpdate(raw: unknown): UpdateView {
  const r = rec(raw);
  return {
    updatesEnabled: r.updates_enabled === true,
    source: text(r.source),
    pin: text(r.pin),
    loadedVersion: text(r.loaded_version),
    loadedAt: text(r.loaded_at),
    previousVersion: text(r.previous_version),
    lastCheckAt: text(r.last_check_at),
    lastResult: text(r.last_result),
    lastReason: text(r.last_reason),
    lastReasonCode: text(r.last_reason_code) ?? text(r.reason_code),
    importResult: text(r.import_result),
    importReason: text(r.import_reason),
  };
}

const RESULT_WORDS: Record<string, string> = { ok: 'Worked', skipped: 'Skipped', failed: 'Failed' };

/** Worked, Skipped, Failed; any other word the server sends is shown as sent. */
export const resultWord = (w: string): string => RESULT_WORDS[w] ?? w;

/** The reply's own source word wins; else the settings value; a missing or odd one reads as official (RulebookSettingsKeys.java:30). */
export function sourceWord(fromReply: unknown, fromSettings: unknown): SourceWord {
  const a = (text(fromReply) ?? '').toLowerCase();
  if (a === 'official' || a === 'builtin') return a;
  return (text(fromSettings) ?? '').toLowerCase() === 'builtin' ? 'builtin' : 'official';
}

/**
 * The facts in the Advanced fold: only what the card's version and meta line do not already say. The source shows only
 * when it is not one of the two plain words; the server's reason shows unless the meta line already carries it.
 */
export function plateLines(v: UpdateView, builtin: string | null): PlateLine[] {
  const lines: PlateLine[] = [
    { label: 'Built in', value: builtin ?? 'Unknown' },
    { label: 'Previous', value: v.previousVersion ?? 'None yet' },
  ];
  const raw = (v.source ?? '').toLowerCase();
  if (v.source && raw !== 'official' && raw !== 'builtin') lines.push({ label: 'From', value: v.source });
  const failedShown = v.lastResult === 'failed' && !isNotPublished(v);
  if (v.lastReason && !failedShown) lines.push({ label: 'Server said', value: v.lastReason });
  if (v.importResult === 'failed') lines.push({ label: 'Dropped-in file', value: v.importReason ? `Failed. ${v.importReason}` : 'Failed.' });
  return lines;
}

/** `today 10:32`, `Mon 14 Dec 10:32`. Empty when the time cannot be read. */
function shortWhen(iso: string, now: Date, zone?: string): string {
  const label = stampLabel(iso, now, zone, true);
  return label.startsWith('Today ') ? `today ${label.slice(6)}` : label;
}

/**
 * The card's lead: the version in use as the big figure, one meta line under it, and the server's reason when a check
 * failed. The server skips a check while updates are off, so `canCheck` (the reader may press Check now) adds how to get
 * one back.
 */
export type RulebookHead = { version: string; meta: string; tone: RulebookLine['tone']; detail: string | null };

export function rulebookHead(v: UpdateView, source: SourceWord, builtin: string | null, now: Date, zone?: string, canCheck = false): RulebookHead {
  const official = source === 'official' && v.loadedVersion !== null;
  const version = (official ? v.loadedVersion : builtin) ?? 'Built-in';
  const parts: string[] = [source === 'builtin' ? 'Built-in, by choice' : official ? 'Official' : 'Built-in'];
  if (v.pin) parts.push('pinned');
  const loadedAt = v.loadedAt ? Date.parse(v.loadedAt) : NaN;
  const checkAt = v.lastCheckAt ? Date.parse(v.lastCheckAt) : NaN;
  if (official && v.loadedAt && Number.isFinite(loadedAt)) parts.push(`downloaded ${shortWhen(v.loadedAt, now, zone)}`);
  let tone: RulebookLine['tone'] = 'normal';
  let detail: string | null = null;
  const at = v.lastCheckAt ? shortWhen(v.lastCheckAt, now, zone) : '';
  if (!v.updatesEnabled) parts.push('updates off');
  else if (!at) parts.push('not checked yet');
  else if (isNotPublished(v)) {
    parts.push(`checked ${at}, none published for this version yet`);
    tone = 'muted';
  } else if (v.lastResult === 'failed') {
    parts.push(`check failed ${at}`);
    tone = 'serious';
    detail = v.lastReason;
  } else if (v.lastResult === 'skipped') parts.push(`check skipped ${at}`);
  else if (official && Number.isFinite(loadedAt) && Math.abs(checkAt - loadedAt) <= SAME_CHECK_MS) parts.push('last check worked');
  else parts.push(`checked ${at}, nothing newer`);
  const meta = parts.join(' · ');
  return { version, meta: !v.updatesEnabled && canCheck ? `${meta}. ${UPDATES_OFF_CHECK_TEXT}` : meta, tone, detail };
}

/** Action buttons name the version they move to. */
export function actionLabel(action: 'builtin' | 'official' | 'rollback', v: UpdateView, builtin: string | null): string {
  if (action === 'builtin') return builtin ? `Use built-in ${builtin}` : 'Stay on built-in';
  if (action === 'official') return 'Use official';
  return v.previousVersion ? `Roll back to ${v.previousVersion}` : 'Roll back to previous';
}

/** One line under each action saying what it does. */
export const ACTION_HELP: Record<'builtin' | 'official' | 'rollback', string> = {
  builtin: 'Ignore downloaded rulebooks and use the one inside this jar.',
  official: 'Use rulebooks downloaded from the official site.',
  rollback: ROLLBACK_NOTE,
};

export const UPDATES_OFF_CHECK_TEXT = 'Turn on updates to check.';

export const PIN_HELP = 'Stay on one version and skip updates until you clear it.';

/** The same rule the server applies: empty clears, else 1 to 64 of letters, numbers and . _ + - */
export function pinProblem(input: string): string | null {
  const t = input.trim();
  if (t === '') return null;
  if (t.length > 64) return 'A version can be at most 64 characters.';
  if (!/^[A-Za-z0-9._+-]+$/.test(t)) return 'Use only letters, numbers and . _ + - in a version.';
  return null;
}

export const actionBody = (action: UpdateAction, version?: string): Rec => (action === 'pin' ? { action, version: (version ?? '').trim() } : { action });

export type ButtonStates = Record<UpdateAction, boolean>;

/** True means the button can be pressed. The server gate is any non-viewer, so admin and owner both can (RulebookRoutes.java:560). */
export function buttonStates(v: UpdateView, source: SourceWord, role: string | undefined, pinText: string): ButtonStates {
  const can = role === 'owner' || role === 'admin';
  return {
    check: can,
    builtin: can && source !== 'builtin',
    official: can && source !== 'official',
    rollback: can && v.previousVersion !== null,
    pin: can && pinProblem(pinText) === null && (pinText.trim() !== '' || v.pin !== null),
  };
}

/** One polite line after a press. The server's reason wins when it sent one. */
export function statusLine(action: UpdateAction, res: unknown): string {
  const r = rec(res);
  const reason = text(r.last_reason);
  const result = text(r.result);
  if (action === 'check' || action === 'rollback') {
    if (action === 'rollback' && result === 'ok' && reason) return reason;
    if (result === 'ok' && r.applied === true) return action === 'check' ? 'A new rulebook was installed and is now in use.' : 'Rolled back. Updates are pinned to this version.';
    if (reason) return reason;
    if (result === 'ok') return 'You already have the newest rulebook.';
    if (result === 'skipped') return action === 'check' ? 'The check was skipped.' : 'The rollback was skipped.';
    return action === 'check' ? 'The check did not finish.' : 'The rollback did not finish.';
  }
  if (action === 'builtin') return 'Now using the built-in rulebook.';
  if (action === 'official') return 'Now using the official rulebook.';
  const pin = text(r.pin);
  return pin ? `Updates are pinned to ${pin}.` : 'Pin removed.';
}

/** A failed press in plain words. The server answers {"error": "<sentence>"} (RulebookRoutes.java:108, BAD_PIN :550, CONF_FAILED :665); its sentence is shown as sent. A 403 without a sentence is the view-only gate. */
export function rulebookErrorLine(err: unknown): string {
  const e = err as { status?: number; body?: string } | null;
  let said = '';
  try {
    const body = rec(JSON.parse(e?.body ?? ''));
    const error = text(body.error) ?? '';
    const message = text(body.message) ?? '';
    said = message.includes(' ') ? message : error;
  } catch {
    /* not JSON */
  }
  if (said.includes(' ')) return said;
  if (e?.status === 403) return VIEW_ONLY_TITLE;
  return 'Could not do that. Nothing was changed.';
}

/** The body Internet use sends. Turning rulebook updates on also picks the official source (P17), or books would download and never load. */
export function rulebookTurnOnPayload(changes: Record<string, boolean>, settings: Rec | null | undefined): Rec {
  const base: Rec = internetBody(changes);
  if (changes.RULEBOOK_UPDATES !== true || !settings) return base;
  const withSource = withRulebookSource({ rulebookUpdates: true }, formFromSettings(settings), true);
  return typeof withSource.rulebookSource === 'string' ? { ...base, rulebookSource: withSource.rulebookSource } : base;
}

/** Old rulebook links (panel=rulebook, panel=rules) and the pin link land on the rulebook block in About and scroll to it. */
export const aboutFocusesRulebook = (focus: string | undefined): boolean => focus === 'rulebook' || focus === 'pin';

/** True when the last check failed only because no rulebook is published for this version (HTTP 404). Reads the code when the server sends one, else the sentence. */
export function isNotPublished(v: UpdateView): boolean {
  if (v.lastResult !== 'failed') return false;
  if (v.lastReasonCode) return v.lastReasonCode === 'not_published';
  return /\b404\b/.test(v.lastReason ?? '');
}

/** "today at 10:32", "on Mon 14 Dec at 10:32". Empty when the time cannot be read. */
export function whenWords(iso: string, now: Date, zone?: string): string {
  const label = stampLabel(iso, now, zone, true);
  if (label.startsWith('Today ')) return `today at ${label.slice(6)}`;
  const m = /^(.+) (\d\d:\d\d)$/.exec(label);
  return m ? `on ${m[1]} at ${m[2]}` : '';
}

/** A check within five minutes of the download is the check that fetched it. */
const SAME_CHECK_MS = 5 * 60_000;

export type RulebookLine = { text: string; tone: 'normal' | 'muted' | 'serious' };

/**
 * The one sentence About shows for the rulebook: which book is in use, and when the last check ran and what it found.
 * `builtin` is the version inside the jar.
 */
export function rulebookLine(v: UpdateView, source: SourceWord, builtin: string | null, now: Date, zone?: string): RulebookLine {
  const inside = builtin ? `Built-in rulebook ${builtin}` : 'The built-in rulebook';
  if (source === 'builtin') return { text: builtin ? `Staying on the built-in rulebook ${builtin}.` : 'Staying on the built-in rulebook.', tone: 'normal' };
  const inUse = v.loadedVersion ? `Rulebook ${v.loadedVersion}` : inside;
  if (!v.updatesEnabled) return { text: `${inUse}, with updates off.`, tone: 'normal' };
  const checked = v.lastCheckAt ? whenWords(v.lastCheckAt, now, zone) : '';
  if (isNotPublished(v)) {
    return { text: checked ? `${inUse}, checked ${checked}, none published for this version yet.` : `${inUse}, none published for this version yet.`, tone: 'muted' };
  }
  if (v.lastResult === 'failed') {
    const head = checked ? `The rulebook check ${checked} failed.` : 'The last rulebook check failed.';
    return { text: v.lastReason ? `${head} ${v.lastReason}` : head, tone: 'serious' };
  }
  if (v.pin) return { text: checked ? `${inUse}, pinned, last checked ${checked}.` : `${inUse}, pinned.`, tone: 'normal' };
  const loadedAt = v.loadedAt ? Date.parse(v.loadedAt) : NaN;
  const checkAt = v.lastCheckAt ? Date.parse(v.lastCheckAt) : NaN;
  if (v.loadedVersion && Number.isFinite(loadedAt) && (!Number.isFinite(checkAt) || Math.abs(checkAt - loadedAt) <= SAME_CHECK_MS)) {
    const at = whenWords(v.loadedAt as string, now, zone);
    return { text: `${inUse}, downloaded ${at}.`, tone: 'normal' };
  }
  if (!checked) return { text: `${inUse}, not checked yet.`, tone: 'normal' };
  if (v.lastResult === 'skipped') return { text: `${inUse}. The check ${checked} was skipped.`, tone: 'normal' };
  return { text: `${inUse}, checked ${checked}, nothing newer.`, tone: 'normal' };
}

/** Why a control in the Advanced fold is dimmed, for its tooltip. Null when it can be pressed. */
export function dimReason(action: UpdateAction, v: UpdateView, source: SourceWord, role: string | undefined, pinText: string): string | null {
  if (role !== 'owner' && role !== 'admin') return 'Only admins and the owner can change this.';
  if (action === 'builtin') return source === 'builtin' ? 'Already using the built-in rulebook.' : null;
  if (action === 'official') return source === 'official' ? 'Already using the official rulebook.' : null;
  if (action === 'rollback') return v.previousVersion === null ? 'There is no older rulebook to go back to yet.' : null;
  if (action === 'pin') {
    const bad = pinProblem(pinText);
    if (bad) return bad;
    return pinText.trim() === '' && v.pin === null ? 'Type a version first.' : null;
  }
  return null;
}
