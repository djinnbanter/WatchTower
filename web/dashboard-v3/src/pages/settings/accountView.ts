/**
 * Pure rules for the Account panels: password, two-step sign-in, Minecraft link and the time zone. No React, so
 * `tsx --test` can run it. Routes (watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/):
 *   POST /api/auth/change-password                 DashboardAuthHttp.java:322-408 (min 8 characters :338-341; 401 invalid_password,
 *                                                  429 too_many_attempts)
 *   POST /api/auth/totp/setup {current_password, code?}  :436-496; answers {ok, secret, otpauth_uri, qr_data_url} :487-494; code needed when on :462
 *   POST /api/auth/totp/confirm {code}             :498-530; answers {ok, recovery_codes[]} :525; 400 invalid_code :528
 *   POST /api/auth/totp/disable {password, code}   :532-563; 400 disable_failed :558-561
 *   POST /api/accounts/me/minecraft {uuid,name} | {clear:true}   :771-811; 400 invalid_minecraft_link
 *   PUT  /api/accounts/me/appearance {timezone}    :813-857; null clears, blank leaves, 400 invalid_appearance
 *   Route flags (every role may use them: none is write checked): http/routes/AuthRoutes.java:31-54.
 *   Errors are `{error: <code>, message: <sentence>}` (DashboardAuthHttp.java:1283-1288); the sentence is plain English.
 */
import { KEYS } from '../../api/keys';
import { hrefFor } from '../../app/pages';
import {
  normalizeAccent,
  normalizeDensity,
  normalizeFont,
  normalizeMotion,
  normalizeSpacing,
  normalizeTheme,
  type AccentChoice,
  type DensityChoice,
  type FontChoice,
  type MotionChoice,
  type SpacingChoice,
  type ThemeChoice,
} from '../../app/appearance';
import type { AppearanceReply } from '../../auth/replies';
import type { AuthSession } from '../../auth/types';
import { isValidZone } from './zoneSync';

export * from './zoneSync';

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const str = (v: unknown): string => (typeof v === 'string' ? v : '');
const digits = (v: string): string => v.replace(/\D/g, '');

const DASHES = new RegExp(' [' + String.fromCharCode(0x2013, 0x2014) + '] ', 'g');

/** The sentence the server sent, else the fallback. A dash in a server sentence becomes a full stop. */
export function accountError(err: unknown, fallback: string): string {
  try {
    const said = str(rec(JSON.parse(str(rec(err).body))).message).trim();
    return said ? said.replace(DASHES, '. ') : fallback;
  } catch {
    return fallback;
  }
}

/** The server's error code (`{error: <code>, message: <sentence>}`), or an empty string. */
export function errorCode(err: unknown): string {
  try {
    return str(rec(JSON.parse(str(rec(err).body))).error);
  } catch {
    return '';
  }
}

// ---------- password ----------

export const PASSWORD_MIN = 8;

/** DeskAccount toast after a change. */
export const PASSWORD_DONE = 'Password changed. Use the new one next time you sign in.';

/** The board's checks in the board's order. `field` is the input to mark invalid: 0 current, 1 new, 2 confirm, -1 none. */
export function passwordCheck(current: string, next: string, again: string): { ok: boolean; problem: string; field: -1 | 0 | 1 | 2 } {
  if (!current) return { ok: false, problem: 'Type your current password.', field: 0 };
  if (next.length < PASSWORD_MIN) return { ok: false, problem: `The new password needs at least ${PASSWORD_MIN} characters.`, field: 1 };
  if (next === current) return { ok: false, problem: 'The new password is the same as the current one.', field: 1 };
  if (again !== next) return { ok: false, problem: 'The two new passwords do not match.', field: 2 };
  return { ok: true, problem: '', field: -1 };
}

// ---------- two-step sign-in ----------

/** Setup needs the password, plus a current code when two-step is already on (DashboardAuthHttp.java:458-465). */
export const setupReady = (password: string, code: string, twoStepOn: boolean): boolean => password !== '' && (!twoStepOn || digits(code).length === 6);
export const confirmReady = (code: string): boolean => digits(code).length === 6;
/** Off takes the password and an authenticator or recovery code (DashboardAuthHttp.java:532-563). */
export const twoStepOffReady = (password: string, code: string): boolean => password !== '' && code.trim() !== '';
export const codeDigits = digits;

/** DeskAccount sentences for the two-step checks. */
export const confirmProblem = (code: string): string => (digits(code).length === 6 ? '' : 'The code is 6 digits.');
/** A recovery code is 10 characters from the server alphabet, shown as 5-5 with a dash; the server trims, upper-cases and drops the dash (RecoveryCodeService.java:10-12, 75). */
export function offProblem(password: string, code: string): string {
  const c = code.trim().replace(/-/g, '');
  const codeOk = digits(code).length === 6 || /^[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{10}$/i.test(c);
  return password && codeOk ? '' : 'Type your password and a 6-digit code or a recovery code.';
}
/** The board's wrong-code sentence for the server's `invalid_code` (DashboardAuthHttp.java:528), else the server's own words. */
export function confirmError(err: unknown): string {
  if (errorCode(err) === 'invalid_code') return 'That code did not match. Codes change every 30 seconds, so try the newest one.';
  return accountError(err, 'That code did not work. Try the next one.');
}

/** Head tag: On is ink, Setting up and Off are yellow (DeskAccount tfaTag). The codes screen already counts as on. */
export function twoStepTag(on: boolean, step: TotpState['step']): { label: 'On' | 'Setting up' | 'Off'; tone: 'ink' | 'needs' } {
  if (step === 'codes') return { label: 'On', tone: 'ink' };
  if (step === 'confirm') return { label: 'Setting up', tone: 'needs' };
  return on ? { label: 'On', tone: 'ink' } : { label: 'Off', tone: 'needs' };
}

/** The QR is the server's own PNG data URL (DashboardAuthHttp.java:491-494). Anything else never reaches an image tag. */
export const qrSrc = (url: unknown): string => (typeof url === 'string' && /^data:image\/png;base64,[A-Za-z0-9+/=]+$/.test(url) ? url : '');

/** The typed key in groups of four, as the board draws it. The server key has no spaces. */
export const groupKey = (secret: string): string => secret.replace(/\s+/g, '').replace(/(.{4})(?=.)/g, '$1 ');

/**
 * Setup, then confirm, then the recovery codes once. The key lives only in `confirm`; the codes only in `codes`.
 * Both are gone from state the moment the step moves on.
 */
export type TotpState = { step: 'idle' } | { step: 'confirm'; secret: string; qr: string } | { step: 'codes'; codes: string[] };
export type TotpEvent =
  | { type: 'started'; secret: string; qr?: string }
  | { type: 'confirmed'; codes: string[] }
  | { type: 'saved' }
  | { type: 'cancel' };

export function totpStep(state: TotpState, ev: TotpEvent): TotpState {
  if (ev.type === 'started') return state.step === 'idle' && ev.secret ? { step: 'confirm', secret: ev.secret, qr: qrSrc(ev.qr) } : state;
  if (ev.type === 'confirmed') return state.step === 'confirm' ? { step: 'codes', codes: ev.codes.filter((c) => typeof c === 'string') } : state;
  if (ev.type === 'saved') return state.step === 'codes' ? { step: 'idle' } : state;
  return state.step === 'confirm' ? { step: 'idle' } : state;
}

// ---------- time zone ----------

export const fontChoice = (session: AuthSession | undefined): FontChoice => normalizeFont(session?.ui_font) ?? 'watchtower';

/** The three display choices. The server may not send them yet (an older jar); the default then applies. */
type DisplayFields = { ui_spacing?: string; ui_motion?: string; ui_density?: string };
export const spacingChoice = (session: AuthSession | undefined): SpacingChoice => normalizeSpacing((session as DisplayFields | undefined)?.ui_spacing);
export const motionChoice = (session: AuthSession | undefined): MotionChoice => normalizeMotion((session as DisplayFields | undefined)?.ui_motion);
export const densityChoice = (session: AuthSession | undefined): DensityChoice => normalizeDensity((session as DisplayFields | undefined)?.ui_density);

export type AppearanceChange = {
  theme?: ThemeChoice;
  accent?: AccentChoice;
  font?: FontChoice;
  spacing?: SpacingChoice;
  motion?: MotionChoice;
  density?: DensityChoice;
  timezone?: string | null;
};

/** The body of PUT /api/accounts/me/appearance. null clears the zone. A blank or unknown zone gives no body at all. */
export function appearancePayload(zone: string | null): { timezone: string | null } | null {
  if (zone === null) return { timezone: null };
  const z = zone.trim();
  return isValidZone(z) ? { timezone: z } : null;
}

/** The select's value: empty means "Browser default", which clears the zone. */
export const zoneChoice = (value: string): string | null => (value === '' ? null : value);

export type ZoneMode = 'browser' | 'utc' | 'zone';
/** Which Time zone segment the saved zone lights: none is Browser, UTC is UTC, anything else is Pick one. */
export const zoneMode = (saved: string | undefined): ZoneMode => (!saved ? 'browser' : saved === 'UTC' ? 'utc' : 'zone');
/** The zone to save for a segment. Pick one keeps a real zone: a browser on UTC would read back as the UTC segment. */
export function zoneForMode(mode: ZoneMode, pick: string, browser: string): string | null {
  if (mode === 'browser') return null;
  if (mode === 'utc') return 'UTC';
  if (pick && pick !== 'UTC') return pick;
  return browser && browser !== 'UTC' ? browser : 'Europe/London';
}
/** The Zone row help tail: "<zone>, where it is 21:46 now" (DeskAccount zoneNow). */
export function showingIn(mode: ZoneMode, zone: string, browser: string, at: Date): string {
  const name = mode === 'utc' ? 'UTC' : mode === 'zone' ? zone : browser;
  let clock = '';
  try {
    clock = new Intl.DateTimeFormat('en-GB', { timeZone: name, hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(at);
  } catch {
    clock = '';
  }
  return (mode === 'browser' ? 'your browser\u2019s zone, ' + name : name) + (clock ? ', where it is ' + clock + ' now' : '');
}

/** Shown when a theme, accent or font save fails; the page goes back to the old look. */
export const APPEARANCE_SAVE_FAILED = 'That choice was not saved to your account, so the old look is back.';

export const themeChoice = (session: AuthSession | undefined): ThemeChoice => normalizeTheme(session?.ui_theme) ?? 'dark';
export const accentChoice = (session: AuthSession | undefined): AccentChoice => normalizeAccent(session?.ui_accent) ?? 'amber';

/** The body of PUT /api/accounts/me/appearance for a theme, an accent or a zone. Nothing valid to send gives null: an empty body is a 400. */
export function appearanceBody(change: AppearanceChange): AppearanceChange | null {
  const body: AppearanceChange = {};
  if (change.spacing !== undefined) {
    if (change.spacing !== normalizeSpacing(change.spacing)) return null;
    body.spacing = change.spacing;
  }
  if (change.motion !== undefined) {
    if (change.motion !== normalizeMotion(change.motion)) return null;
    body.motion = change.motion;
  }
  if (change.density !== undefined) {
    if (change.density !== normalizeDensity(change.density)) return null;
    body.density = change.density;
  }
  if (change.theme !== undefined) {
    if (!normalizeTheme(change.theme)) return null;
    body.theme = change.theme;
  }
  if (change.accent !== undefined) {
    if (!normalizeAccent(change.accent)) return null;
    body.accent = change.accent;
  }
  if (change.font !== undefined) {
    if (!normalizeFont(change.font)) return null;
    body.font = change.font;
  }
  if (change.timezone !== undefined) {
    const z = appearancePayload(change.timezone);
    if (!z) return null;
    body.timezone = z.timezone;
  }
  return Object.keys(body).length ? body : null;
}

/** The session after any appearance save. The reply lists every value still set (DashboardAuthHttp.java:846-855). */
export function sessionWithAppearance(session: AuthSession, reply: AppearanceReply): AuthSession {
  const next = { ...session };
  for (const k of ['ui_theme', 'ui_accent', 'ui_font', 'ui_timezone'] as const) {
    if (reply[k]) next[k] = reply[k];
    else delete next[k];
  }
  // Spacing, motion and density come back only on a server that stores them.
  const extra = next as unknown as Record<string, string | undefined>;
  for (const k of ['ui_spacing', 'ui_motion', 'ui_density'] as const) {
    if (reply[k]) extra[k] = reply[k];
    else delete extra[k];
  }
  return next;
}

export function zoneList(): string[] {
  try {
    const found = (Intl as unknown as { supportedValuesOf?: (k: string) => string[] }).supportedValuesOf?.('timeZone');
    if (found?.length) return found.includes('UTC') ? found : ['UTC', ...found];
  } catch {
    // older browser: the short list below
  }
  return ['UTC', 'America/New_York', 'America/Chicago', 'America/Denver', 'America/Los_Angeles', 'Europe/London', 'Europe/Paris', 'Europe/Berlin', 'Asia/Tokyo', 'Australia/Sydney'];
}

type Reply = { ok?: boolean; ui_timezone?: string; minecraft_uuid?: string; minecraft_name?: string };

/** The session after a zone save. The reply names the zone when one is set (DashboardAuthHttp.java:846-855). */
export function sessionWithZone(session: AuthSession, reply: Reply): AuthSession {
  const next = { ...session };
  if (reply.ui_timezone) next.ui_timezone = reply.ui_timezone;
  else delete next.ui_timezone;
  return next;
}

// ---------- Minecraft link ----------

export type PlayerOption = { uuid: string; name: string; online: boolean };

/** Roster rows can hold `online:<name>` placeholders; only a real 32 digit UUID can be linked. */
export const isLinkableUuid = (uuid: string): boolean => /^[0-9a-f]{32}$/.test(uuid.trim().replace(/-/g, '').toLowerCase());

/** From GET /api/players: `player_directory.players[]` rows of {name, uuid, online} (PlayerDirectoryCollector.java:252-256). */
export function playerOptions(doc: unknown): PlayerOption[] {
  const rows = rec(rec(doc).player_directory).players;
  return (Array.isArray(rows) ? rows : [])
    .map((r) => ({ uuid: str(rec(r).uuid), name: str(rec(r).name), online: rec(r).online === true }))
    .filter((p) => p.name && isLinkableUuid(p.uuid))
    .sort((a, b) => Number(b.online) - Number(a.online) || a.name.localeCompare(b.name));
}

export type McSelect = { value: string; options: Array<{ value: string; label: string }> };

/** The "Your minecraft player" select: Not linked, then the known players. A linked player the roster lacks stays in the list. */
export function mcSelect(session: AuthSession | undefined, players: PlayerOption[]): McSelect {
  const linked = session?.minecraft_uuid ?? '';
  const options = [{ value: '', label: 'Not linked' }, ...players.map((p) => ({ value: p.uuid, label: p.online ? p.name + ' (online)' : p.name }))];
  if (linked && !players.some((p) => p.uuid === linked)) options.splice(1, 0, { value: linked, label: session?.minecraft_name?.trim() || 'Linked player' });
  return { value: linked, options };
}

/** What the select sends: Not linked clears, a known player links, anything else sends nothing. */
export function mcChange(value: string, players: PlayerOption[]): { uuid: string; name: string } | { clear: true } | null {
  if (value === '') return minecraftClearPayload();
  const p = players.find((x) => x.uuid === value);
  return p ? minecraftLinkPayload(p.uuid, p.name) : null;
}

export const minecraftLinkPayload = (uuid: string, name: string) => ({ uuid, name });
export const minecraftClearPayload = () => ({ clear: true as const });

/** The session after a link or clear. The reply carries the link only while one exists (putMinecraftLink :880-889). */
export function sessionWithLink(session: AuthSession, reply: Reply): AuthSession {
  const next = { ...session };
  if (reply.minecraft_uuid) {
    next.minecraft_uuid = reply.minecraft_uuid;
    next.minecraft_name = reply.minecraft_name ?? '';
  } else {
    delete next.minecraft_uuid;
    delete next.minecraft_name;
  }
  return next;
}

// ---------- the Account heading ----------

const ROLES: Record<string, [string, string]> = {
  owner: ['Owner', 'Owner can do everything, including accounts.'],
  admin: ['Admin', 'Admin can fix issues and change settings, plus the extras ticked for them.'],
  viewer: ['Viewer', 'Viewer can only look.'],
};

export function accountTile(session: AuthSession | undefined) {
  const [roleLabel, roleHelp] = ROLES[session?.role ?? ''] ?? ['', ''];
  return {
    name: session?.username ?? '',
    roleLabel,
    roleHelp,
    player: session?.minecraft_name?.trim() || (session?.minecraft_uuid ? 'Linked player' : null),
    twoStep: session?.totp_enabled === true,
  };
}

/** The board's sentence about the other accounts. Owner only: `/api/accounts` is owner only, so anyone else gets nothing. */
export function othersLine(doc: unknown, role: string | undefined): string {
  if (role !== 'owner') return '';
  const rows = rec(doc).accounts;
  if (!Array.isArray(rows)) return '';
  const others = rows.filter((r) => rec(r).is_you !== true);
  if (!others.length) return 'You are the only account.';
  const each = others.map((r) => str(rec(r).username) + (rec(r).totp_enabled === true ? ' has two-step sign-in on.' : ' does not have two-step sign-in.'));
  return each.join(' ') + ' Each person turns it on for themselves.';
}

/** The two quiet links under the Account section. The audit log is refused to a viewer (handleAuditLog); Accounts is owner only. */
export function accountLinks(session: AuthSession | undefined): Array<{ id: 'audit' | 'accounts'; label: string; href: string }> {
  const out: Array<{ id: 'audit' | 'accounts'; label: string; href: string }> = [];
  if (session?.can_write) out.push({ id: 'audit', label: 'Your sign-ins and changes, in the Audit log', href: hrefFor('settings', { panel: 'audit' }) });
  if (session?.role === 'owner') out.push({ id: 'accounts', label: 'Other people, in Accounts', href: hrefFor('settings', { panel: 'accounts' }) });
  return out;
}

/** The queries the panels read. None can hold a secret: they are plain names, and the secrets live in component state. */
export const accountQueryKeys = (): ReadonlyArray<readonly string[]> => [KEYS.authSession, KEYS.players];
