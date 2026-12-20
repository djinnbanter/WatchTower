/**
 * Stage 7 mocks: Backups, Sources, Settings (with Account), Support. `handleStage7` answers a route or returns
 * undefined, so mock-api.ts can fall through to its own handlers and the mock/routes files.
 * Java paths below start at watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/ ("core/" is
 * watchtower-core/src/main/java/dev/mcstatus/watchtower/core/). Time is fixed at Sat 31 Oct 2026 21:46 UTC.
 */
import crypto from 'node:crypto';
import {
  AUDIT_SEED,
  BACKUP_FILES,
  BACKUP_ROOT,
  BOOL_SETTINGS,
  BROKEN_BACKUP,
  CHECKS,
  CONFIG,
  DATA_SOURCES,
  FS_ROOTS,
  FS_TREE,
  INTERNET_DEFAULTS,
  INTERNET_SETTINGS_KEY,
  JOBS,
  NOW,
  NUMBER_SETTINGS,
  PACK_SWITCHES,
  RULES_SEED,
  SETTINGS_BASE,
  HOST_CHOICES,
  hostFor,
  TEXT_SETTINGS,
  type AuditRow,
  type RuleRow,
} from './mock-stage7-data';

type Body = Record<string, unknown>;
type Role = 'owner' | 'admin' | 'viewer';
export type S7User = { name: string; role: Role; twoStep: boolean; mustChange: boolean; capabilities: string[]; password: string };
export type MockReq = { method: string; pathname: string; query: URLSearchParams; body: Body };
export type MockRes = { status: number; body: unknown; contentType?: string; headers?: Record<string, string> };
export type MockCtx = {
  user: S7User | null;
  /** False while a sign-in still waits for its two-step code. */
  fullyAuthed: boolean;
  accounts: Map<string, S7User>;
  state: Stage7State;
  load: (name: string) => Body;
  /** mock-api's own storage document, so the engine and full-detail replies keep its health and usage. */
  storageDoc: () => Body;
  /** The password every seed account starts with, and the code the mock accepts for two-step. */
  password: string;
  twoStepCode: string;
};

const CAPS = ['mods.mutate', 'mods.disable', 'mods.config', 'crashes.review', 'support.compose'];
const CAP_BOOLS: Record<string, string> = {
  mods_mutate: 'mods.mutate',
  mods_disable: 'mods.disable',
  mods_config: 'mods.config',
  crashes_review: 'crashes.review',
  support_compose: 'support.compose',
};
const OLD_OWNER_TEXT = 'Only the owner can change where records are kept.';

type Extra = {
  id: string;
  createdAt: string;
  lastLoginAt?: string;
  disabled: boolean;
  mcUuid?: string;
  mcName?: string;
  theme?: string;
  accent?: string;
  font?: string;
  spacing?: string;
  motion?: string;
  density?: string;
  timezone?: string;
  pendingSecret?: string;
  recovery: string[];
};
type Job = {
  id: string; path: string; dest: string; status: string; progress_pct: number; started_at: string; finished_at?: string; error?: string;
  step?: string; needed_bytes?: number; free_bytes?: number; by?: string; sandbox?: string;
};
type Verify = { status: string; findings: string[]; mode: string; checked_at: string; by?: string; step?: string; files_seen?: number };

export type Stage7State = {
  settings: Record<string, unknown>;
  internet: Record<string, boolean>;
  checks: Record<string, boolean>;
  dirs: string[];
  audit: AuditRow[];
  extras: WeakMap<object, Extra>;
  verify: Map<string, { polls: number; by?: string; done?: Verify }>;
  job: Job | null;
  jobPolls: number;
  jobCount: number;
  compose: { phase: 'idle' | 'running' | 'ready'; polls: number; preset: string; startedAt?: string; finishedAt?: string; zip?: string };
  rules: RuleRow[];
  orphans: string[];
  rulebook: RulebookState;
  storage: { pending: 'import' | 'export' | null; pendingHours: number | null };
  cloud: CloudSource;
  clock: number;
  /** The preview's ?bind=open switch: the dashboard listens on every interface (About's port warning). */
  bindOpen?: boolean;
};

/** `builtin` is the book inside the jar; `loaded` is the downloaded official book, null while none has been. */
type RulebookState = { builtin: string; pin: string | null; loaded: string | null; loadedAt: string | null; previous: string | null; lastCheckAt: string | null; lastResult: string | null; lastReason: string | null; published?: boolean };

/** Today at hh:mm on the machine running the preview, so About reads "today at 10:32". */
function todayAt(h: number, m: number, s = 0): string {
  const d = new Date();
  d.setHours(h, m, s, 0);
  return d.toISOString().replace(/\.\d+Z$/, 'Z');
}

/** The preview's ?rulebook= switch for Settings > About. `downloaded` (the default) is AMP on 15 Dec after the 08:30 publish. */
export const RULEBOOK_SCENARIOS = ['downloaded', 'not-published', 'pinned'] as const;
export function rulebookScenario(name: string): RulebookState {
  if (name === 'not-published') {
    return { builtin: '2026.12.16', pin: null, loaded: null, loadedAt: null, previous: null, lastCheckAt: todayAt(1, 0, 2), lastResult: 'failed', lastReason: 'Server answered 404.', published: false };
  }
  if (name === 'pinned') {
    return { builtin: '2026.12.16', pin: '2026.12.15', loaded: '2026.12.15', loadedAt: todayAt(9, 12), previous: '2026.12.16', lastCheckAt: todayAt(10, 32, 4), lastResult: 'ok', lastReason: 'Restored 2026.12.15 and pinned updates to it.' };
  }
  return { builtin: '2026.12.16', pin: null, loaded: '2026.12.16', loadedAt: todayAt(10, 32), previous: '2026.12.15', lastCheckAt: todayAt(10, 32, 4), lastResult: 'ok', lastReason: null };
}
export function applyRulebookScenario(s: Stage7State, name: string): void {
  s.rulebook = rulebookScenario(name);
  s.settings.rulebook_source = 'official';
  s.internet.RULEBOOK_UPDATES = true;
}

/** The one S3 style backup source (BackupSourceService). The keys are kept only as a yes or no, like the jar. */
type CloudResult = { id: string; label: string; state: string; count: number; newest_at?: string; newest_size_bytes?: number; checked_at: string; error?: string; truncated?: boolean };
type CloudSource = { enabled: boolean; endpoint: string; region: string; bucket: string; prefix: string; hasSecret: boolean; last?: CloudResult; history: CloudResult[] };

const CLOUD_GATE = 'BACKUP_CLOUD_CHECK_ENABLED';
const CLOUD_SEED = (): CloudSource => {
  const day = (d: string, n: number): CloudResult => ({ id: 's3', label: 'Cloud storage', state: 'ok', count: n, newest_at: `2026-10-${d}T03:00:41Z`, newest_size_bytes: 19757547520, checked_at: `2026-10-${d}T20:46:12Z` });
  const history = [day('31', 14), day('30', 14), day('29', 13), day('28', 13), day('27', 12)];
  return { enabled: true, endpoint: 's3.us-west-004.backblazeb2.com', region: 'us-west-004', bucket: 'ironvale-backups', prefix: 'world-nightly', hasSecret: true, last: history[0], history };
};

/** The preview's ?cloud= switch: each state of the Cloud storage block on Backups. Anything else keeps the default (ok). */
export const CLOUD_SCENARIOS = ['off', 'gate-off', 'unchecked', 'stale', 'empty', 'error', 'truncated'] as const;
export function applyCloudScenario(s: Stage7State, name: string): void {
  const base = CLOUD_SEED();
  const at = '2026-10-31T20:46:12Z';
  const res = (over: Partial<CloudResult>): CloudResult => ({ id: 's3', label: 'Cloud storage', state: 'ok', count: 0, checked_at: at, ...over });
  s.cloud = base;
  s.internet[CLOUD_GATE] = true;
  if (name === 'off') s.cloud = { enabled: false, endpoint: '', region: '', bucket: '', prefix: '', hasSecret: false, history: [] };
  else if (name === 'gate-off') s.internet[CLOUD_GATE] = false;
  else if (name === 'unchecked') s.cloud = { ...base, last: undefined, history: [] };
  else if (name === 'stale') s.cloud.last = res({ state: 'stale', count: 9, newest_at: '2026-10-29T03:00:39Z', newest_size_bytes: 19757547520 });
  else if (name === 'empty') s.cloud.last = res({ state: 'empty' });
  else if (name === 'error') s.cloud.last = res({ state: 'error', error: 'The storage refused the key. Check the key, the secret and the bucket name.' });
  else if (name === 'truncated') s.cloud.last = res({ state: 'ok', count: 2500, newest_at: '2026-10-31T03:00:41Z', newest_size_bytes: 19757547520, truncated: true });
  if (s.cloud.last && name !== 'unchecked') s.cloud.history = [s.cloud.last];
}

export function createStage7State(): Stage7State {
  return {
    settings: { ...SETTINGS_BASE, host_choices: HOST_CHOICES.map((h) => ({ ...h })) },
    internet: { ...INTERNET_DEFAULTS },
    checks: Object.fromEntries(CHECKS.map((c) => [c.key, c.enabled])),
    dirs: ['/srv/backups'],
    audit: AUDIT_SEED.map((r) => ({ ...r })),
    extras: new WeakMap(),
    verify: new Map(),
    job: null,
    jobPolls: 0,
    jobCount: 0,
    compose: { phase: 'idle', polls: 0, preset: 'QUICK' },
    rules: RULES_SEED.map((r) => ({ ...r })),
    orphans: ['crash.old.retired-rule'],
    rulebook: rulebookScenario('downloaded'),
    storage: { pending: null, pendingHours: null },
    cloud: CLOUD_SEED(),
    clock: 0,
  };
}

/** The fields mock-api's session() should add for this user (the saved zone and the Minecraft link). */
export function sessionExtras(state: Stage7State, user: S7User): Body {
  const e = extraOf(state, user);
  const out: Body = {};
  if (e.theme) out.ui_theme = e.theme;
  if (e.accent) out.ui_accent = e.accent;
  if (e.font) out.ui_font = e.font;
  if (e.spacing) out.ui_spacing = e.spacing;
  if (e.motion) out.ui_motion = e.motion;
  if (e.density) out.ui_density = e.density;
  if (e.timezone) out.ui_timezone = e.timezone;
  if (e.mcUuid) out.minecraft_uuid = e.mcUuid;
  if (e.mcName) out.minecraft_name = e.mcName;
  return out;
}

const SEED_EXTRAS: Record<string, Partial<Extra>> = {
  ella: { createdAt: '2026-09-02T10:15:00Z', lastLoginAt: '2026-10-31T21:30:12Z' },
  sam_ops: { createdAt: '2026-10-30T22:19:12Z', lastLoginAt: '2026-10-31T20:58:41Z' },
  marlowe: { createdAt: '2026-10-30T22:25:00Z', lastLoginAt: '2026-10-31T19:02:10Z' },
  watchtower: { createdAt: '2026-09-02T10:00:00Z' },
};

function extraOf(state: Stage7State, a: S7User): Extra {
  let e = state.extras.get(a);
  if (!e) {
    e = { id: `acct_${a.name}`, createdAt: NOW, disabled: false, recovery: [], ...SEED_EXTRAS[a.name.toLowerCase()] };
    state.extras.set(a, e);
  }
  return e;
}

// ---------------------------------------------------------------------------------------------------------------
// Access. RequestPolicy.java:40-215 and http/Route.java. The write check comes first for a non-GET on a writeChecked
// route (a viewer gets read_only_account), then the role check, then the capability check.
// ---------------------------------------------------------------------------------------------------------------

type Access = 'full' | 'admin' | 'owner' | { cap: string };
type Spec = { access: Access; write: boolean; run: (r: MockReq, c: MockCtx) => MockRes | undefined };

function fail(status: number, error: string, message?: string): MockRes {
  return { status, body: message ? { error, message } : { error } };
}
/** The jar's text/plain errors (sendText). */
function text(status: number, body: string): MockRes {
  return { status, body, contentType: 'text/plain; charset=utf-8' };
}
const ok = (body: unknown, status = 200): MockRes => ({ status, body });

const hasCap = (u: S7User, cap: string) => u.role === 'owner' || u.capabilities.includes(cap);

function gate(spec: Spec, req: MockReq, c: MockCtx): MockRes | undefined {
  const u = c.user;
  if (!u || !c.fullyAuthed) return fail(401, 'session_expired', 'Session expired, sign in again');
  if (spec.write && req.method !== 'GET' && u.role === 'viewer') {
    return fail(403, 'read_only_account', 'Your account can view WatchTower but not change it.');
  }
  const a = spec.access;
  if (a === 'admin' && u.role === 'viewer') return fail(403, 'forbidden', 'Your account cannot open this.');
  if (a === 'owner' && u.role !== 'owner') return fail(403, 'owner_required', 'Only the owner can do this.');
  if (typeof a === 'object' && !hasCap(u, a.cap)) {
    return { status: 403, body: { error: 'capability_required', capability: a.cap, message: `The owner has not given this account the ${a.cap} right.` } };
  }
  return undefined;
}

// ---------------------------------------------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------------------------------------------

/** A fake clock that moves on every write, so audit rows sort newest first and times differ. */
function tick(s: Stage7State): string {
  s.clock += 7;
  const t = new Date(Date.parse(NOW) + s.clock * 1000);
  return t.toISOString().replace(/\.\d+Z$/, 'Z');
}

function record(c: MockCtx, event: string, target?: string, detail?: string, result: AuditRow['result'] = 'ok'): void {
  const u = c.user;
  const row: AuditRow = { at: tick(c.state), event, actor: u?.name ?? 'system', ip: '10.0.0.14', result };
  if (u) {
    row.actorId = extraOf(c.state, u).id;
    row.role = u.role;
  }
  if (target) row.target = target;
  if (detail) row.detail = detail;
  c.state.audit.unshift(row);
}

const PW_ALPHABET = 'abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789';
function randomText(alphabet: string, n: number): string {
  const bytes = crypto.randomBytes(n);
  let out = '';
  for (let i = 0; i < n; i++) out += alphabet[bytes[i]! % alphabet.length];
  return out;
}
/** PasswordHasher.generatePassword(16), core auth. */
const tempPassword = () => randomText(PW_ALPHABET, 16);
/** RecoveryCodeService: eight codes, XXXXX-XXXXX, no 0 O 1 I. */
const recoveryCodes = () => Array.from({ length: 8 }, () => `${randomText('ABCDEFGHJKLMNPQRSTUVWXYZ23456789', 5)}-${randomText('ABCDEFGHJKLMNPQRSTUVWXYZ23456789', 5)}`);

/** DashboardAuthStore.validateUsername, as mock-api already copies it. */
function usernameProblem(name: string): string | null {
  if (name.length < 3 || name.length > 32) return 'Username must be 3-32 characters';
  if (!/^[a-zA-Z0-9_-]+$/.test(name)) return 'Username may only contain letters, numbers, _ and -';
  return null;
}

const str = (v: unknown): string => (typeof v === 'string' ? v : '');

function accountList(c: MockCtx): S7User[] {
  return [...c.accounts.values()];
}
function findAccount(c: MockCtx, id: string): S7User | undefined {
  return accountList(c).find((a) => extraOf(c.state, a).id === id);
}
function owners(c: MockCtx): S7User[] {
  return accountList(c).filter((a) => a.role === 'owner' && !extraOf(c.state, a).disabled);
}

function canFlags(a: S7User): Body {
  return {
    can_mutate_mods: hasCap(a, 'mods.mutate'),
    can_disable_mods: hasCap(a, 'mods.disable'),
    can_edit_configs: hasCap(a, 'mods.config'),
    can_review_crashes: hasCap(a, 'crashes.review'),
    can_compose_support: hasCap(a, 'support.compose'),
  };
}

// ---------------------------------------------------------------------------------------------------------------
// Accounts: DashboardAuthHttp.java:581-920
// ---------------------------------------------------------------------------------------------------------------

/** handleAccountsList, DashboardAuthHttp.java:581-644. */
function accountsGet(_r: MockReq, c: MockCtx): MockRes {
  const rows = accountList(c).map((a) => {
    const e = extraOf(c.state, a);
    const row: Body = {
      id: e.id,
      username: a.name,
      role: a.role,
      disabled: e.disabled,
      totp_enabled: a.twoStep,
      created_at: e.createdAt,
      is_you: a === c.user,
      capabilities: [...a.capabilities],
      ...canFlags(a),
    };
    if (e.lastLoginAt) row.last_login_at = e.lastLoginAt;
    if (e.mcUuid) row.minecraft_uuid = e.mcUuid;
    if (e.mcName) row.minecraft_name = e.mcName;
    return row;
  });
  return ok({ accounts: rows });
}

/** handleAccountCreate, DashboardAuthHttp.java:646-673. The duplicate answer is 400 invalid_account in Java, not 409. */
function accountCreate(r: MockReq, c: MockCtx): MockRes {
  const username = str(r.body.username).trim();
  const role = str(r.body.role);
  if (!['owner', 'admin', 'viewer'].includes(role)) return fail(400, 'invalid_account', 'Unknown role');
  const problem = usernameProblem(username);
  if (problem) return fail(400, 'invalid_account', problem);
  if (c.accounts.has(username.toLowerCase())) return fail(400, 'invalid_account', 'Username already in use');
  const temp = tempPassword();
  const acct: S7User = { name: username, role: role as Role, twoStep: false, mustChange: true, capabilities: [], password: temp };
  c.accounts.set(username.toLowerCase(), acct);
  const e = extraOf(c.state, acct);
  e.createdAt = tick(c.state);
  record(c, 'account_created', username, `role=${role}`);
  return ok({ ok: true, id: e.id, username, role, temp_password: temp });
}

/** handleAccountUpdate, DashboardAuthHttp.java:675-770. */
function accountUpdate(r: MockReq, c: MockCtx): MockRes {
  const id = str(r.body.id);
  if (!id) return fail(400, 'invalid_account', 'Missing id');
  const a = findAccount(c, id);
  if (!a) return fail(400, 'invalid_account', 'Unknown account');
  const e = extraOf(c.state, a);
  const onlyOwner = a.role === 'owner' && owners(c).length <= 1 && owners(c)[0] === a;
  const lastOwner = fail(409, 'last_owner', 'This is the only owner. Promote someone else first.');
  if (typeof r.body.role === 'string') {
    if (!['owner', 'admin', 'viewer'].includes(r.body.role)) return fail(400, 'invalid_account', 'Unknown role');
    if (r.body.role !== a.role) {
      if (onlyOwner) return lastOwner;
      a.role = r.body.role as Role;
      record(c, 'account_role_changed', a.name, `role=${a.role}`);
    }
  }
  if (typeof r.body.disabled === 'boolean' && r.body.disabled !== e.disabled) {
    if (r.body.disabled && onlyOwner) return lastOwner;
    e.disabled = r.body.disabled;
    record(c, e.disabled ? 'account_disabled' : 'account_enabled', a.name);
  }
  let capsTouched = false;
  if (Array.isArray(r.body.capabilities)) {
    a.capabilities = CAPS.filter((x) => (r.body.capabilities as unknown[]).includes(x));
    capsTouched = true;
  }
  for (const [flag, cap] of Object.entries(CAP_BOOLS)) {
    if (typeof r.body[flag] === 'boolean') {
      a.capabilities = a.capabilities.filter((x) => x !== cap);
      if (r.body[flag]) a.capabilities.push(cap);
      capsTouched = true;
    }
  }
  if (capsTouched) record(c, 'account_capabilities_changed', a.name, a.capabilities.join(', '));
  const out: Body = { ok: true };
  if (r.body.clear_minecraft === true) {
    delete e.mcUuid;
    delete e.mcName;
    out.clear_minecraft = true;
    record(c, 'account_minecraft_unlink', a.name);
  } else if (typeof r.body.minecraft_uuid === 'string' && r.body.minecraft_uuid) {
    const link = checkMinecraft(c, a, r.body.minecraft_uuid, str(r.body.minecraft_name));
    if (typeof link === 'string') return fail(400, 'invalid_minecraft_link', link);
    e.mcUuid = link.uuid;
    e.mcName = link.name;
    record(c, 'account_minecraft_link', a.name);
  }
  if (e.mcUuid) out.minecraft_uuid = e.mcUuid;
  if (e.mcName) out.minecraft_name = e.mcName;
  out.capabilities = [...a.capabilities];
  Object.assign(out, canFlags(a));
  return ok(out);
}

/** handleAccountResetPassword, DashboardAuthHttp.java:860-890. */
function accountReset(r: MockReq, c: MockCtx): MockRes {
  const a = findAccount(c, str(r.body.id));
  if (!a) return fail(400, 'invalid_account', r.body.id ? 'Unknown account' : 'Missing id');
  const temp = tempPassword();
  a.password = temp;
  a.mustChange = true;
  if (r.body.clear_2fa === true) a.twoStep = false;
  record(c, 'account_password_reset', a.name);
  return ok({ ok: true, temp_password: temp });
}

/** handleAccountDelete, DashboardAuthHttp.java:892-920. */
function accountDelete(r: MockReq, c: MockCtx): MockRes {
  const a = findAccount(c, str(r.body.id));
  if (!a) return fail(400, 'invalid_account', r.body.id ? 'Unknown account' : 'Missing id');
  if (a === c.user) return fail(400, 'cannot_delete_self', 'You cannot delete your own account');
  if (a.role === 'owner' && owners(c).length <= 1) return fail(409, 'last_owner', 'This is the only owner. Promote someone else first.');
  c.accounts.delete(a.name.toLowerCase());
  record(c, 'account_deleted', a.name);
  return ok({ ok: true });
}

const ZONES: Set<string> = new Set([...(Intl as unknown as { supportedValuesOf(k: string): string[] }).supportedValuesOf('timeZone'), 'UTC']);
const THEMES = ['light', 'dark', 'black', 'system'];
const FONTS = ['watchtower', 'system', 'atkinson', 'opendyslexic'];
const ACCENTS = ['signal', 'amber', 'teal', 'violet', 'rose', 'green', 'coral', 'slate'];

/** handleMyAppearance, DashboardAuthHttp.java:813-856. Any role may save their own. */
function appearancePut(r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  const e = extraOf(c.state, u);
  const has = (k: string) => Object.prototype.hasOwnProperty.call(r.body, k);
  const DISPLAY: Record<string, string[]> = { spacing: ['normal', 'roomy'], motion: ['system', 'reduce'], density: ['comfortable', 'compact'] };
  for (const k of Object.keys(DISPLAY)) {
    if (has(k) && !DISPLAY[k]!.includes(str(r.body[k]))) return fail(400, 'invalid_appearance', `"${str(r.body[k])}" is not a ${k} WatchTower has. Pick ${DISPLAY[k]!.join(' or ')}.`);
  }
  if (!has('theme') && !has('accent') && !has('font') && !has('timezone') && !has('spacing') && !has('motion') && !has('density')) {
    return fail(400, 'invalid_appearance', 'Nothing to save. Send a theme, an accent colour, a font or a time zone.');
  }
  if (has('theme') && !THEMES.includes(str(r.body.theme))) {
    return fail(400, 'invalid_appearance', `"${str(r.body.theme)}" is not a theme WatchTower has. Pick light, dark, black or system.`);
  }
  if (has('accent') && !ACCENTS.includes(str(r.body.accent))) {
    return fail(400, 'invalid_appearance', `"${str(r.body.accent)}" is not an accent WatchTower has. Pick signal, amber, teal, violet, rose, green, coral or slate.`);
  }
  if (has('font') && !FONTS.includes(str(r.body.font))) {
    return fail(400, 'invalid_appearance', `"${str(r.body.font)}" is not a font WatchTower has. Pick watchtower, system, atkinson or opendyslexic.`);
  }
  if (has('timezone') && r.body.timezone !== null && !ZONES.has(str(r.body.timezone))) {
    return fail(400, 'invalid_appearance', `"${str(r.body.timezone)}" is not a time zone WatchTower knows. Pick one from the list, for example Europe/Paris or America/New_York.`);
  }
  if (has('theme')) e.theme = str(r.body.theme);
  if (has('accent')) e.accent = str(r.body.accent);
  if (has('font')) e.font = str(r.body.font);
  if (has('spacing')) e.spacing = str(r.body.spacing);
  if (has('motion')) e.motion = str(r.body.motion);
  if (has('density')) e.density = str(r.body.density);
  if (has('timezone')) {
    if (r.body.timezone === null) delete e.timezone;
    else e.timezone = str(r.body.timezone);
  }
  record(c, 'appearance_saved', u.name);
  const out: Body = { ok: true };
  if (e.theme) out.ui_theme = e.theme;
  if (e.accent) out.ui_accent = e.accent;
  if (e.font) out.ui_font = e.font;
  if (e.spacing) out.ui_spacing = e.spacing;
  if (e.motion) out.ui_motion = e.motion;
  if (e.density) out.ui_density = e.density;
  if (e.timezone) out.ui_timezone = e.timezone;
  return ok(out);
}

/** The core DashboardAuthStore checks for a Minecraft link, with its messages. */
function checkMinecraft(c: MockCtx, who: S7User, uuidRaw: string, name: string): { uuid: string; name: string } | string {
  if (!uuidRaw.trim()) return 'Minecraft UUID is required';
  const hex = uuidRaw.trim().replace(/-/g, '').toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) return 'Invalid Minecraft UUID';
  if (name.length < 1 || name.length > 16) return 'Minecraft name must be 1-16 characters';
  const uuid = `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
  const other = accountList(c).find((a) => a !== who && extraOf(c.state, a).mcUuid === uuid);
  if (other) return 'Minecraft player already linked to another account';
  return { uuid, name };
}

/** handleMyMinecraftLink, DashboardAuthHttp.java:772-811. A viewer may link their own player. */
function minecraftPost(r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  const e = extraOf(c.state, u);
  if (r.body.clear === true) {
    delete e.mcUuid;
    delete e.mcName;
    record(c, 'account_minecraft_unlink', u.name);
    return ok({ ok: true });
  }
  const link = checkMinecraft(c, u, str(r.body.uuid), str(r.body.name));
  if (typeof link === 'string') return fail(400, 'invalid_minecraft_link', link);
  e.mcUuid = link.uuid;
  e.mcName = link.name;
  record(c, 'account_minecraft_link', u.name);
  return ok({ ok: true, minecraft_uuid: link.uuid, minecraft_name: link.name });
}

// ---------------------------------------------------------------------------------------------------------------
// Sign-in security: DashboardAuthHttp.java:345-512 and the recovery handler beside them
// ---------------------------------------------------------------------------------------------------------------

/** handleChangeUsername, DashboardAuthHttp.java:345-375. */
function changeUsername(r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  const wanted = str(r.body.username).trim();
  const problem = usernameProblem(wanted);
  if (problem) return fail(400, 'invalid_username', problem);
  const owner = c.accounts.get(wanted.toLowerCase());
  if (owner && owner !== u) return fail(400, 'invalid_username', 'Username already in use');
  extraOf(c.state, u);
  c.accounts.delete(u.name.toLowerCase());
  u.name = wanted;
  c.accounts.set(wanted.toLowerCase(), u);
  return ok({ ok: true, username: wanted });
}

/** A small real PNG (125 px, the board's QR look) so the preview shows the same image tag the server's data URL fills. */
const TINY_PNG = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAH0AAAB9CAAAAACq6zP5AAAA4klEQVR42u3aQQ4CIQwF0Ln/pXVpNAMCBSahb1YmmL5ZNPipXK8nn4tOp9N369f/5/O9n0/9Vej0Uq3iavEV+qrQ6V8Fi51+19+DVej0br3e1XT6PP2u0+n0qN5Qtb77LkwX9AP15lNINVUuPEnRz9IHxi7VPXf11IieUzcppU/Wiw09c4GeXe+fB8YX6Nn1ba9Ap+/dWhtOUvRMukxL36933T1YkyrpOfXIjHpmpqWn01v+SVuSKun0oRsvoUxLpw/deAmlSnpiveH3/dlUST9Lj9yfj6dKejrdzIpOpx+rvwFwpDMqKOg+UwAAAABJRU5ErkJggg==';

/** handleTotpSetup, DashboardAuthHttp.java:377-445. The secret only travels in this reply. */
function totpSetup(r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  if (str(r.body.current_password) !== u.password) return fail(403, 'password_required', 'Enter your current password.');
  if (u.twoStep && str(r.body.code).trim() !== c.twoStepCode) return fail(403, 'code_required', 'Enter a code from your authenticator app.');
  const secret = randomText('ABCDEFGHIJKLMNOPQRSTUVWXYZ234567', 32);
  extraOf(c.state, u).pendingSecret = secret;
  const uri = `otpauth://totp/WatchTower:${u.name}?secret=${secret}&issuer=WatchTower&algorithm=SHA1&digits=6&period=30`;
  return ok({ ok: true, secret, otpauth_uri: uri, qr_data_url: TINY_PNG });
}

/** handleTotpConfirm, DashboardAuthHttp.java:447-479. */
function totpConfirm(r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  const e = extraOf(c.state, u);
  if (!e.pendingSecret) return fail(400, 'invalid_code', 'This 2FA setup expired. Start it again.');
  if (str(r.body.code).trim() !== c.twoStepCode) return fail(400, 'invalid_code', 'Invalid authenticator code');
  delete e.pendingSecret;
  u.twoStep = true;
  e.recovery = recoveryCodes();
  record(c, 'totp_enabled');
  return ok({ ok: true, recovery_codes: [...e.recovery] });
}

/** handleTotpDisable, DashboardAuthHttp.java:481-512. */
function totpDisable(r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  const e = extraOf(c.state, u);
  const code = str(r.body.code).trim();
  const codeOk = code === c.twoStepCode || e.recovery.includes(code.toUpperCase());
  if (!u.twoStep || str(r.body.password) !== u.password || !codeOk) return fail(400, 'disable_failed', 'Invalid password or authenticator code');
  u.twoStep = false;
  e.recovery = [];
  record(c, 'totp_disabled');
  return ok({ ok: true });
}

/** handleRecoveryRegenerate, DashboardAuthHttp.java (beside the TOTP handlers). */
function recoveryRegenerate(_r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  if (!u.twoStep) return fail(400, 'regenerate_failed', '2FA is not enabled');
  const e = extraOf(c.state, u);
  e.recovery = recoveryCodes();
  record(c, 'recovery_codes_regenerated');
  return ok({ ok: true, recovery_codes: [...e.recovery] });
}

// ---------------------------------------------------------------------------------------------------------------
// Settings: http/routes/SettingsRoutes.java
// ---------------------------------------------------------------------------------------------------------------

const CAMEL_INTERNET: Record<string, string> = { modrinthLookup: 'MODRINTH_LOOKUP', rulebookUpdates: 'RULEBOOK_UPDATES', updateCheck: 'UPDATE_CHECK' };

/** buildSettingsJson, SettingsRoutes.java:548-659. */
function settingsDoc(s: Stage7State): Body {
  const out: Body = { ...s.settings };
  for (const [conf, key] of Object.entries(INTERNET_SETTINGS_KEY)) out[key] = s.internet[conf];
  out.checks = CHECKS.map((ck) => ({ key: ck.key, name: ck.name, enabled: s.checks[ck.key] }));
  return out;
}

class Refused extends Error {}

/** text.host.choice_refused in rulebook/text/host.yaml. */
const HOST_REFUSED = 'That is not a setup WatchTower knows. Pick one from the list, or choose auto.';

/** handleSettings POST, SettingsRoutes.java:148-209, with applySettingsToConf 211-345 and OutboundSettings.java:59-129. */
function settingsPost(r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  const b = r.body;
  const internetNext: Record<string, boolean> = {};
  const settingsNext: Record<string, unknown> = {};
  const checksNext: Record<string, boolean> = {};
  try {
    if (b.internetUse !== undefined) {
      if (!b.internetUse || typeof b.internetUse !== 'object' || Array.isArray(b.internetUse)) {
        throw new Refused('Internet use settings must be sent as a list of names and values.');
      }
      for (const [name, v] of Object.entries(b.internetUse as Body)) {
        if (!(name in INTERNET_DEFAULTS)) throw new Refused(`Internet use has no setting called ${name}.`);
        if (typeof v !== 'boolean') throw new Refused(`${name} must be true or false.`);
        internetNext[name] = v;
      }
    }
    for (const [camel, conf] of Object.entries(CAMEL_INTERNET)) {
      if (b[camel] === undefined) continue;
      if (typeof b[camel] !== 'boolean') throw new Refused(`${camel} must be true or false.`);
      internetNext[conf] = b[camel] as boolean;
    }
    for (const [camel, [key, min, max]] of Object.entries(NUMBER_SETTINGS)) {
      if (b[camel] === undefined) continue;
      if (typeof b[camel] !== 'number' || !Number.isFinite(b[camel])) throw new Refused(`${camel} needs a number.`);
      settingsNext[key] = Math.min(max, Math.max(min, b[camel] as number));
    }
    for (const [camel, key] of Object.entries(BOOL_SETTINGS)) {
      if (b[camel] === undefined) continue;
      if (typeof b[camel] !== 'boolean') throw new Refused(`${camel} must be true or false.`);
      settingsNext[key] = b[camel];
    }
    for (const [camel, [key, allowed]] of Object.entries(TEXT_SETTINGS)) {
      if (b[camel] === undefined) continue;
      if (camel === 'hostChoice') {
        if (b[camel] === null) continue; // the server skips a null
        if (typeof b[camel] === 'object') throw new Refused('HOST_CHOICE must be a single value, not a list or an object.');
        const v = String(b[camel]).trim().toLowerCase();
        if (!allowed!.includes(v)) throw new Refused(HOST_REFUSED);
        settingsNext[key] = v;
        continue;
      }
      if (typeof b[camel] !== 'string') throw new Refused(`${camel} must be a single value, not a list or an object.`);
      if (allowed && !allowed.includes(b[camel] as string)) throw new Refused(`${camel} is not a value WatchTower knows.`);
      settingsNext[key] = b[camel];
    }
    if (b.issueKeepResolvedDays !== undefined) {
      if (typeof b.issueKeepResolvedDays !== 'number' || !Number.isInteger(b.issueKeepResolvedDays)) {
        throw new Refused('issueKeepResolvedDays needs a whole number.');
      }
      if (b.issueKeepResolvedDays < 0 || b.issueKeepResolvedDays > 3650) {
        throw new Refused('Closed issues retention must be between 0 and 3650 days.');
      }
      settingsNext.issue_keep_resolved_days = b.issueKeepResolvedDays;
    }
    if (b.checks !== undefined) {
      if (!b.checks || typeof b.checks !== 'object' || Array.isArray(b.checks)) throw new Refused('checks must be a list of names and values.');
      for (const [k, v] of Object.entries(b.checks as Body)) {
        if (!(k in s.checks)) throw new Refused(`No check called ${k}.`);
        if (typeof v !== 'boolean') throw new Refused(`${k} must be true or false.`);
        checksNext[k] = v;
      }
    }
  } catch (e) {
    if (e instanceof Refused) return ok({ error: e.message }, 400);
    throw e;
  }
  // A resend of the value the server already holds is not a change (OutboundSettings.changes, 59-86).
  const changed = Object.entries(internetNext).filter(([k, v]) => s.internet[k] !== v);
  if (changed.length > 0 && c.user!.role !== 'owner') {
    return fail(403, 'owner_required', 'Only the owner can change Internet use.');
  }
  Object.assign(s.settings, settingsNext);
  if (typeof settingsNext.host_choice === 'string') s.settings.host = hostFor(settingsNext.host_choice);
  Object.assign(s.internet, internetNext);
  Object.assign(s.checks, checksNext);
  const names = [...Object.keys(settingsNext), ...changed.map(([k]) => k), ...Object.keys(checksNext)];
  if (names.length > 0) record(c, 'settings_changed', '/api/settings', `Changed ${names.join(', ')}`);
  return ok({ ok: true, settings: settingsDoc(s) });
}

function dataKeptCategories(s: Stage7State, engine: string): Body[] {
  const sqlite = engine === 'sqlite';
  const cur = (k: string, d: number) => (typeof s.settings[k] === 'number' ? (s.settings[k] as number) : d);
  return [
    {
      id: 'closed_issues', label: 'Closed issues',
      description: 'Issues that are fixed or closed, kept so you can look back. Open, reviewed and muted issues are never removed. Lower the days or the maximum and the oldest closed issues go.',
      unit: 'days', supports_until_full: true, current_count: 140, bytes: 44032,
      editable: true, owner_only: false, restart_required: false,
      days_key: 'issue_keep_resolved_days', days_conf_key: 'ISSUE_KEEP_RESOLVED_DAYS', days: cur('issue_keep_resolved_days', 30), days_default: 30, days_min: 0, days_max: 3650,
      cap_key: 'issue_max_rows', cap_conf_key: 'ISSUE_MAX_ROWS', cap: cur('issue_max_rows', 500), cap_default: 500, cap_min: 50, cap_max: 5000, cap_label: 'rows',
    },
    {
      id: 'mod_history', label: 'Mod history',
      description: 'A log of every change to your mods folder, whether you made it or WatchTower did. Lower the days or the maximum and the oldest entries go.',
      unit: 'days', supports_until_full: true, current_count: 64, bytes: 19456,
      editable: true, owner_only: false, restart_required: false,
      days_key: 'mod_history_days', days_conf_key: 'MOD_HISTORY_DAYS', days: cur('mod_history_days', 90), days_default: 90, days_min: 0, days_max: 3650,
      cap_key: 'mod_history_max_entries', cap_conf_key: 'MOD_HISTORY_MAX_ENTRIES', cap: cur('mod_history_max_entries', 500), cap_default: 500, cap_min: 10, cap_max: 5000, cap_label: 'entries',
    },
    {
      id: 'player_history', label: 'Player sessions',
      description: 'When each player joined and left. Lower the days or the maximum and the oldest sessions go.',
      unit: 'days', supports_until_full: true, current_count: 420, bytes: 86016,
      editable: true, owner_only: false, restart_required: false,
      days_key: 'player_history_days', days_conf_key: 'PLAYER_HISTORY_DAYS', days: cur('player_history_days', 90), days_default: 90, days_min: 0, days_max: 365,
      cap_key: 'player_history_max_rows', cap_conf_key: 'PLAYER_HISTORY_MAX_ROWS', cap: cur('player_history_max_rows', 25000), cap_default: 25000, cap_min: 100, cap_max: 250000, cap_label: 'rows',
    },
    {
      id: 'live_history', label: 'Live chart history',
      description: 'Thinned-out TPS, memory and player charts, kept for longer than the full-detail window. Lower the hours and the older chart points go.',
      unit: 'hours', supports_until_full: true, current_count: 0, bytes: sqlite ? 0 : 389120,
      editable: true, owner_only: false, restart_required: false,
      days_key: 'live_retention_hours', days_conf_key: 'LIVE_RETENTION_HOURS', days: cur('live_retention_hours', 2160), days_default: 2160, days_min: 0, days_max: 8760,
    },
    {
      id: 'chart_rollups', label: 'Hourly chart roll-ups',
      description: 'One summary per hour, used for the trends in Insights. Lower the days and the older hours go.',
      unit: 'days', supports_until_full: true, current_count: 0, bytes: sqlite ? 0 : 122880,
      editable: true, owner_only: false, restart_required: false,
      days_key: 'l1_retention_days', days_conf_key: 'L1_RETENTION_DAYS', days: cur('l1_retention_days', 90), days_default: 90, days_min: 0, days_max: 3650,
    },
    {
      id: 'live_raw', label: 'Full-detail chart window',
      description: sqlite
        ? 'High-resolution live samples in SQLite. Change this under Settings -> Storage (owner, restart required).'
        : 'Fixed at 24 hours in JSON storage mode. Switch to SQLite under Settings -> Storage for longer full-detail windows.',
      unit: 'hours', supports_until_full: false, current_count: 0, bytes: sqlite ? 1843200 : 0,
      editable: false, owner_only: true, restart_required: true,
      days_key: 'live_raw_hours', days_conf_key: 'LIVE_RAW_HOURS', days: 24, days_default: 24, days_min: 24, days_max: sqlite ? 336 : 24,
    },
    {
      id: 'saved_reports', label: 'Saved reports',
      description: 'Saved report files (facts and brief) in the watchtower folder. Lower the days or the count and the oldest files are deleted; the popup after Save lists them.',
      unit: 'days', supports_until_full: true, current_count: 14, bytes: 716800,
      editable: true, owner_only: false, restart_required: false,
      days_key: 'report_retention_days', days_conf_key: 'REPORT_RETENTION_DAYS', days: cur('report_retention_days', 90), days_default: 90, days_min: 0, days_max: 3650,
      cap_key: 'report_retention_count', cap_conf_key: 'REPORT_RETENTION_COUNT', cap: cur('report_retention_count', 30), cap_default: 30, cap_min: 1, cap_max: 500, cap_label: 'reports',
    },
    {
      id: 'audit_log', label: 'Audit log',
      description: 'Who signed in, changed settings or updated mods. Lower the days or the maximum and the oldest entries go.',
      unit: 'days', supports_until_full: true, current_count: 42, bytes: 18432,
      editable: true, owner_only: false, restart_required: false,
      days_key: 'audit_log_retention_days', days_conf_key: 'AUDIT_LOG_RETENTION_DAYS', days: cur('audit_log_retention_days', 90), days_default: 90, days_min: 0, days_max: 3650,
      cap_key: 'audit_log_max_entries', cap_conf_key: 'AUDIT_LOG_MAX_ENTRIES', cap: cur('audit_log_max_entries', 2000), cap_default: 2000, cap_min: 100, cap_max: 20000, cap_label: 'entries',
    },
    {
      id: 'incidents', label: 'Lag incidents',
      description: 'Saved lag incidents, kept so you can see what happened during a spike. Lower the maximum and the oldest incidents go.',
      unit: 'days', supports_until_full: false, current_count: 6, bytes: 147456,
      editable: true, owner_only: false, restart_required: false,
      cap_key: 'incident_max_files', cap_conf_key: 'INCIDENT_MAX_FILES', cap: cur('incident_max_files', 50), cap_default: 50, cap_min: 5, cap_max: 500, cap_label: 'incidents',
    },
    {
      id: 'weekly_digests', label: 'Weekly digests',
      description: 'The weekly summaries shown in Insights. Lower the maximum and the oldest weeks go.',
      unit: 'days', supports_until_full: false, current_count: 5, bytes: 24576,
      editable: true, owner_only: false, restart_required: false,
      cap_key: 'weekly_digest_history_max', cap_conf_key: 'WEEKLY_DIGEST_HISTORY_MAX', cap: cur('weekly_digest_history_max', 8), cap_default: 8, cap_min: 1, cap_max: 52, cap_label: 'digests',
    },
    {
      id: 'db_backups', label: 'Pre-upgrade database backups',
      description: 'Copies of the database made before an upgrade, so you can go back. Lower the number and the oldest copies are deleted; the popup after Save lists them.',
      unit: 'days', supports_until_full: false, current_count: 3, bytes: 933888,
      editable: true, owner_only: false, restart_required: false,
      cap_key: 'storage_pre_migrate_backups_keep', cap_conf_key: 'STORAGE_PRE_MIGRATE_BACKUPS_KEEP', cap: cur('storage_pre_migrate_backups_keep', 3), cap_default: 3, cap_min: 1, cap_max: 20, cap_label: 'backups',
    },
  ];
}

function dataKeptGet(_r: MockReq, c: MockCtx): MockRes {
  const doc = c.storageDoc();
  const engine = typeof doc.engine === 'string' ? doc.engine : 'json';
  const categories = dataKeptCategories(c.state, engine);
  const total_bytes = categories.reduce((sum, cat) => sum + Number(cat.bytes ?? 0), 0);
  return ok({ storage_engine: engine, total_bytes, categories });
}

function dataKeptPreview(r: MockReq, c: MockCtx): MockRes {
  const doc = c.storageDoc();
  const engine = typeof doc.engine === 'string' ? doc.engine : 'json';
  const cats = dataKeptCategories(c.state, engine);
  const body = r.body;
  const camel = (k: string) => k.replace(/_([a-z])/g, (_, ch: string) => ch.toUpperCase());
  const items: Body[] = [];
  let total_remove = 0;

  for (const cat of cats) {
    if (!cat.editable) continue;
    const count = Number(cat.current_count ?? 0);
    if (count <= 0) continue;
    let remove = 0;
    let reason = '';
    const daysKey = cat.days_key as string | undefined;
    if (daysKey && typeof body[camel(daysKey)] === 'number') {
      const before = Number(cat.days ?? 0);
      const after = Number(body[camel(daysKey)]);
      if ((before === 0 && after > 0) || (before > 0 && after > 0 && after < before)) {
        const est = Math.max(1, Math.floor((count * (before === 0 ? 0.4 : (before - after) / before))));
        remove = Math.max(remove, Math.min(count, est));
        reason = `older than ${after} ${String(cat.unit)}`;
      }
    }
    const capKey = cat.cap_key as string | undefined;
    if (capKey && typeof body[camel(capKey)] === 'number') {
      const afterCap = Number(body[camel(capKey)]);
      if (afterCap < count) {
        const excess = count - afterCap;
        if (excess > remove) {
          remove = excess;
          reason = `over the ${afterCap} ${String(cat.cap_label ?? 'items')} limit`;
        }
      }
    }
    if (remove > 0) {
      total_remove += remove;
      const unit = String(cat.cap_label ?? 'items');
      const item: Body = {
        id: cat.id,
        label: cat.label,
        remove_count: remove,
        unit,
        message: `${String(cat.label)}: removes ${remove.toLocaleString('en-US')} ${unit} (${reason}).`,
      };
      // Only saved reports and database backups are real files, so only they name them (oldest first, 20 at most).
      if (cat.id === 'saved_reports' || cat.id === 'db_backups') {
        const shown = Math.min(20, remove);
        item.names = Array.from({ length: shown }, (_, i) =>
          cat.id === 'saved_reports'
            ? `watchtower-facts-2026-11-${String(i + 1).padStart(2, '0')}.json`
            : `pre-migrate-3-4-202611${String(i + 1).padStart(2, '0')}-031500.db`);
        item.names_more = Math.max(0, remove - shown);
      }
      items.push(item);
    }
  }
  return ok({ total_remove, items });
}

/** handleList, OutboundRoutes.java:70-87. */
function outboundGet(_r: MockReq, c: MockCtx): MockRes {
  const doc = c.load('outbound.json');
  const calls = (doc.calls as Body[]).map((call) => ({ ...call, on: c.state.internet[String(call.conf_key)] ?? call.on }));
  return ok({ ...doc, calls });
}

// ---------------------------------------------------------------------------------------------------------------
// Jobs, data sources, audit log
// ---------------------------------------------------------------------------------------------------------------

/** HealthRoutes.java:50-110. */
function jobsGet(): MockRes {
  const failed = JOBS.filter((j) => j.failures > 0).length;
  return ok({
    all_running: failed === 0,
    failed_count: failed,
    summary: failed === 0 ? 'All jobs running' : `${failed} job(s) failed recently`,
    jobs: JOBS.map((j) => ({ ...j })),
    storage_dropped_rollups: 0,
    dropped_line: '',
  });
}

/** DataSourcesRoutes.java:35-118. */
const dataSourcesGet = (_r: MockReq, c: MockCtx): MockRes => ok({ ...DATA_SOURCES, ops_poll_sec: c.state.settings.ops_poll_sec, ops_log_scan_sec: c.state.settings.ops_log_scan_sec });

/** handleAuditLog, DashboardAuthHttp.java ~1030-1055. Java turns a viewer away with read_only_account before this runs. */
function auditGet(r: MockReq, c: MockCtx): MockRes {
  const u = c.user!;
  if (u.role === 'viewer') return fail(403, 'read_only_account', 'Your account can view WatchTower but not change it.');
  const limit = Math.max(1, Number(r.query.get('limit') ?? 200) || 200);
  const rows = c.state.audit;
  return ok({ entries: rows.slice(0, limit), truncated: rows.length > limit, retention_days: 90, max_entries: 2000 });
}

const configGet = (_r: MockReq, c: MockCtx): MockRes => ok({ ...CONFIG, ...(c.state.bindOpen ? { bind_exposed: true, dashboard_bind_host: '0.0.0.0' } : {}) });

// ---------------------------------------------------------------------------------------------------------------
// Backups: http/routes/BackupRoutes.java
// ---------------------------------------------------------------------------------------------------------------

function verifyOf(s: Stage7State, file: string, checkedAt: string): Verify {
  const v = s.verify.get(`${BACKUP_ROOT}/${file}`);
  if (v?.done) return v.done;
  // While a check runs the row also says which step it is on, who asked and how many files it has counted.
  if (v) return { status: 'pending', findings: [], mode: 'light', checked_at: checkedAt, step: 'listing', files_seen: 3200, ...(v.by ? { by: v.by } : {}) };
  return { status: 'verified', findings: [], mode: 'light', checked_at: checkedAt };
}

/** A check that is queued moves along on every scan: two looks, then the answer (BackupVerifier.java:27-31, 98-102). */
function advanceChecks(s: Stage7State): void {
  for (const [p, v] of s.verify) {
    if (v.done) continue;
    v.polls += 1;
    if (v.polls >= 2) {
      const broken = p.endsWith(`/${BROKEN_BACKUP}`);
      v.done = { status: broken ? 'broken' : 'verified', findings: broken ? ['truncated_or_unreadable'] : [], mode: 'light', checked_at: tick(s), ...(v.by ? { by: v.by } : {}) };
    }
  }
}

const GIB = 1073741824;
const iso = (sec: number): string => new Date(sec * 1000).toISOString().replace(/.d+Z$/, 'Z');
const tenth = (n: number): number => Math.round(n * 10) / 10;

/**
 * The stored rows, as GET /api/ops-cache sends them under backups_live.inventory: mtime, size_mb and the finished
 * verify (BackupWriters.applyBackupsLive, core ops/write/BackupWriters.java:28-93, with verify merged by
 * BackupVerifyAttacher.mergePreserving). Not advanced by calling it.
 */
export function opsInventoryRows(s: Stage7State): Body[] {
  return BACKUP_FILES.filter(() => s.dirs.some((d) => d === BACKUP_ROOT)).map((f) => ({
    age_hours: f.age_hours,
    file: f.file,
    file_count: 1,
    mtime: f.mtime,
    path: `${BACKUP_ROOT}/${f.file}`,
    size_bytes: f.size_bytes,
    size_mb: Math.round(f.size_bytes / 1048576),
    verify: verifyOf(s, f.file, f.checked_at),
  }));
}

/**
 * The scan and dirs replies. Java sends last_backup and backup_inventory as the collector built them (not the
 * stored rows): last_backup is CraftyCollector.java:557-583, the inventory is a JSON ARRAY of rows from
 * buildBackupInventory, CraftyCollector.java:653-684 (path, filename, size_gb, time, age_days, matches_server).
 * BackupPendingOverlay.onInventory (BackupPendingOverlay.java:41-54, called from BackupRoutes.java:142-145 and
 * :538-541) adds verify {status: pending, mode: light, findings: []} to a row whose check is queued, and to no other.
 */
function inventory(s: Stage7State): { last_backup: Body; backup_inventory: Body[] } {
  advanceChecks(s);
  const queued = (path: string): boolean => {
    const v = s.verify.get(path);
    return !!v && !v.done;
  };
  const rows = BACKUP_FILES.filter(() => s.dirs.some((d) => d === BACKUP_ROOT)).map((f) => {
    const path = `${BACKUP_ROOT}/${f.file}`;
    const row: Body = {
      path,
      filename: f.file,
      size_gb: tenth(f.size_bytes / GIB),
      time: iso(f.mtime),
      age_days: tenth(f.age_hours / 24),
      matches_server: true,
    };
    if (queued(path)) row.verify = { status: 'pending', mode: 'light', findings: [] };
    return row;
  });
  const n = rows.length > 0 ? BACKUP_FILES[0] : undefined;
  const warnDays = 1;
  const last: Body = n
    ? {
        status: n.age_hours / 24 > warnDays ? 'stale' : 'success',
        path: n.file,
        size_gb: tenth(n.size_bytes / GIB),
        time: iso(n.mtime),
        dir: BACKUP_ROOT,
        searched_dirs: s.dirs.length,
        newest_on_disk: iso(n.mtime),
        newest_size_gb: tenth(n.size_bytes / GIB),
        age_days: tenth(n.age_hours / 24),
        age_hours: n.age_hours,
        warn_days: warnDays,
        stale: n.age_hours / 24 > warnDays,
        in_lookback: true,
        inventory_count: rows.length,
        volume_relation: 'same',
        same_volume: true,
      }
    : {};
  return { last_backup: last, backup_inventory: rows };
}

/** handleBackupScan, BackupRoutes.java:101-153. */
function backupScan(_r: MockReq, c: MockCtx): MockRes {
  return ok({ ...inventory(c.state), refreshing: false });
}

/** The three path checks the verify and test-restore handlers share (BackupRoutes.java:156-232, 234-341). */
function backupPathProblem(r: MockReq, c: MockCtx): MockRes | string {
  const p = str(r.body.path).trim();
  if (!p) return fail(400, 'missing_path', 'Missing path');
  if (!c.state.dirs.some((d) => p === d || p.startsWith(`${d}/`))) return fail(403, 'path_not_allowed', 'That file is outside the backup folders.');
  const known = Object.values(FS_TREE).length > 0 && BACKUP_FILES.some((f) => `${BACKUP_ROOT}/${f.file}` === p);
  if (!known) return fail(404, 'not_found', 'No backup file at that path.');
  return p;
}

/** handleBackupVerify, BackupRoutes.java:156-232. */
function backupVerify(r: MockReq, c: MockCtx): MockRes {
  if (c.state.dirs.length === 0) return fail(409, 'backups_unconfigured', 'Backup checks are not running right now. Try again after the server finishes starting.');
  const p = backupPathProblem(r, c);
  if (typeof p !== 'string') return p;
  c.state.verify.set(p, { polls: 0, by: c.user?.name });
  record(c, 'backup_verify_queued', p);
  return ok({ ok: true, path: p, verify: { status: 'pending' } });
}

/** handleBackupTestRestore, BackupRoutes.java:234-341, with the job fields from core analyze/BackupTestRestore.java:264-273. */
function backupTestRestore(r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  if (s.job?.status === 'running') return fail(409, 'busy', 'A test restore is already running.');
  const p = backupPathProblem(r, c);
  if (typeof p !== 'string') return p;
  s.jobCount += 1;
  const id = `tr-20261031-${String(s.jobCount).padStart(3, '0')}`;
  s.job = {
    id, path: p, dest: `/srv/backups/.watchtower-test-restore/${id}`, status: 'running', progress_pct: 0, started_at: tick(s),
    step: 'checking_space', sandbox: `restore-verify/${id}`, ...(c.user ? { by: c.user.name } : {}),
  };
  s.jobPolls = 0;
  return ok({ ok: true, job: { ...s.job } });
}

/** handleBackupTestRestoreStatus, BackupRoutes.java:343-362. Each look moves the job on; the third finishes it. */
function backupTestRestoreStatus(_r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  const j = s.job;
  if (j && j.status === 'running') {
    s.jobPolls += 1;
    j.progress_pct = Math.min(100, s.jobPolls * 40);
    // The space the unpacked files add up to (the prescan total) and the free space seen on the first look.
    j.needed_bytes = 19757268992;
    j.free_bytes = 415585296384;
    j.step = s.jobPolls >= 3 ? 'done' : s.jobPolls === 2 ? 'reading_world' : 'unpacking';
    if (s.jobPolls >= 3) {
      j.finished_at = tick(s);
      if (j.path.endsWith(`/${BROKEN_BACKUP}`)) {
        j.status = 'error';
        j.step = 'unpacking';
        j.progress_pct = 70;
        j.error = 'The archive ends early, so WatchTower could not read every file.';
      } else {
        j.status = 'ok';
        j.progress_pct = 100;
      }
    }
  }
  return ok({ ok: true, job: j ? { ...j } : {} });
}

/** handleBackupTestRestoreCleanup, BackupRoutes.java:371-428. */
function backupCleanup(r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  const id = str(r.body.id) || s.job?.id || '';
  if (s.job?.status === 'running') return fail(409, 'busy', 'Test restore is still running. Wait for it to finish before Cleanup.');
  if (!id) return fail(400, 'missing_id', 'Missing id');
  s.job = null;
  record(c, 'backup_test_restore_cleanup', id);
  return ok({ ok: true });
}

/** handleBackupDirs, BackupRoutes.java:453-559. */
function backupDirs(r: MockReq, c: MockCtx): MockRes {
  const raw = Array.isArray(r.body.dirs) ? (r.body.dirs as unknown[]).map(str) : str(r.body.dirs).split(/[;\n]/);
  const dirs = raw.map((d) => d.trim()).filter(Boolean);
  if (dirs.length === 0) return text(400, 'Missing dirs');
  for (const d of dirs) {
    if (d.includes('"')) return ok({ error: 'A folder name cannot contain a double quote.' }, 400);
    if (!(d in FS_TREE)) return text(400, `Not a directory: ${d}`);
  }
  c.state.dirs = dirs;
  c.state.settings.backup_dirs_list = [...dirs];
  c.state.settings.backup_dirs = dirs.join(';');
  c.state.settings.backup_dir = dirs[0];
  record(c, 'settings_changed', '/api/backups/dirs', `Backup folders: ${dirs.join(', ')}`);
  return ok({ ok: true, backup_dirs: [...dirs], saved_dirs: dirs.join(';'), ...inventory(c.state), refreshing: false });
}

/** handleBackupExternal, BackupRoutes.java:561-590. The webhook token shows once, in this reply. */
function backupExternal(r: MockReq, c: MockCtx): MockRes {
  const st = c.state.settings;
  const b = r.body;
  if (typeof b.trackingEnabled === 'boolean') st.backup_tracking_enabled = b.trackingEnabled;
  if (typeof b.trackingMode === 'string') st.backup_tracking_mode = b.trackingMode;
  if (typeof b.backupSuppressLocalMissing === 'boolean') st.backup_suppress_local_missing = b.backupSuppressLocalMissing;
  if (typeof b.backupExternalMarker === 'string') {
    st.backup_external_marker = b.backupExternalMarker;
    st.backup_external_marker_rel = b.backupExternalMarker.replace(/^\/+/, '');
    st.backup_external_configured = b.backupExternalMarker.length > 0;
  }
  const out: Body = { ok: true };
  if (b.generateWebhookToken === true) {
    st.backup_webhook_enabled = true;
    out.backup_webhook_token = randomText('abcdef0123456789', 32);
  }
  if (b.clearWebhookToken === true) st.backup_webhook_enabled = false;
  out.settings = settingsDoc(c.state);
  record(c, 'settings_changed', '/api/backups/external', 'External backup tracker');
  return ok(out);
}

/** handleBackupExternalTest, BackupRoutes.java:592-620. */
function backupExternalTest(_r: MockReq, c: MockCtx): MockRes {
  if (!c.state.settings.backup_external_configured) return text(400, 'External backup not configured');
  return ok({ ok: true, backup_external: { marker: c.state.settings.backup_external_marker, present: true, checked_at: NOW } });
}

// ---------------------------------------------------------------------------------------------------------------
// Folder browser: http/routes/FsRoutes.java, core/fs/FsBrowseService.java
// ---------------------------------------------------------------------------------------------------------------

/** FsRoutes.java:29-41. */
const fsRoots = (): MockRes => ok({ roots: FS_ROOTS.map((x) => ({ ...x })) });

/** FsRoutes.java:43-58; the entry and breadcrumb fields come from FsBrowseService.java:149-186 and 235-259. */
function fsList(r: MockReq): MockRes {
  const raw = r.query.get('path');
  if (raw === null || raw === '') return text(400, 'Missing path parameter');
  const p = raw.length > 1 ? raw.replace(/\/+$/, '') : raw;
  if (!FS_ROOTS.some((x) => p === x.path || p.startsWith(`${x.path}/`))) return ok({ error: 'Path outside allowed browse roots' }, 400);
  const entries = FS_TREE[p];
  if (!entries) return ok({ error: 'Not a directory' }, 400);
  // breadcrumbs is an array of absolute path strings, the browse root first (FsBrowseService.java:149-164).
  const root = FS_ROOTS.find((x) => p === x.path || p.startsWith(`${x.path}/`))!.path;
  const rest = p.slice(root.length).split('/').filter(Boolean);
  const crumbs = [root, ...rest.map((_, i) => `${root}/${rest.slice(0, i + 1).join('/')}`)];
  const sorted = [...entries].sort((a, b) => (a.kind === b.kind ? a.name.localeCompare(b.name) : a.kind === 'dir' ? -1 : 1));
  return ok({
    path: p,
    breadcrumbs: crumbs,
    entries: sorted.map((e) => ({ ...e, path: `${p}/${e.name}` })),
    truncated: false,
    archive_count: entries.filter((e) => e.archive).length,
  });
}

// ---------------------------------------------------------------------------------------------------------------
// Support: http/routes/ReportRoutes.java and core/report/support
// ---------------------------------------------------------------------------------------------------------------

type Preset = 'QUICK' | 'SERVER_TRIAGE' | 'WATCHTOWER_BUG' | 'FULL_EVIDENCE';
const PRESETS: Preset[] = ['QUICK', 'SERVER_TRIAGE', 'WATCHTOWER_BUG', 'FULL_EVIDENCE'];
const MiB = 1024 * 1024;

/** SupportComposeOptions.forPreset (core/report/support/SupportComposeOptions.java:175-250) and toJson (325-371). */
function presetOptions(p: Preset): Body {
  const o: Body = {
    all_evidence: false,
    category: 'server',
    crash_files: [],
    crash_last_n: 0,
    hide_player_names: false,
    include_boot_excerpt: false,
    include_conf: true,
    include_crashes: false,
    include_jvm_flags: false,
    include_latest_log_tail: true,
    include_live_history: false,
    include_mods_list: true,
    include_rollups: true,
    include_server_properties: false,
    include_server_toml: true,
    include_snapshot: false,
    include_spark: false,
    include_state: false,
    live_history_minutes: 60,
    log_tail_lines: 2000,
    logs: [{ file: 'latest.log', mode: 'TAIL', tail_lines: 2000 }],
    max_crash_bytes_each: 2 * MiB,
    max_crash_files: 5,
    max_log_bytes_total: 50 * MiB,
    max_spark_bytes: 8 * MiB,
    max_zip_evidence_bytes: 100 * MiB,
    note: '',
    preset: p,
    quality_gate_override: false,
    rollups_hours: 24,
    spark_paths: [],
  };
  if (p === 'SERVER_TRIAGE') {
    Object.assign(o, {
      log_tail_lines: 5000,
      include_spark: true,
      include_crashes: true,
      crash_last_n: 3,
      include_boot_excerpt: true,
      include_snapshot: true,
      rollups_hours: 168,
      logs: [
        { file: 'latest.log', mode: 'TAIL', tail_lines: 5000 },
        { file: 'stderr.log', mode: 'TAIL', tail_lines: 2000 },
        { file: 'stderr_stream.log', mode: 'TAIL', tail_lines: 2000 },
      ],
    });
  } else if (p === 'WATCHTOWER_BUG') {
    Object.assign(o, { include_crashes: true, crash_last_n: 1, include_state: true, include_jvm_flags: true });
  } else if (p === 'FULL_EVIDENCE') {
    Object.assign(o, {
      log_tail_lines: 5000,
      include_spark: true,
      include_crashes: true,
      crash_last_n: 5,
      include_boot_excerpt: true,
      include_state: true,
      include_jvm_flags: true,
      include_server_properties: true,
      include_snapshot: true,
      include_live_history: true,
      live_history_minutes: 0,
      max_zip_evidence_bytes: 512 * MiB,
      rollups_hours: 168,
      logs: [{ file: 'latest.log', mode: 'TAIL', tail_lines: 5000 }],
    });
  }
  return o;
}

/** SupportBundleCatalog, served by ReportRoutes.java:93. */
/** The AMP server's logs folder (15 Dec): 37 logs. latest.log and debug.log are plain, the other 35 are packed (40 to 120 KB) and go back 30 days. */
function SUPPORT_LOGS() {
  const t = Math.floor(Date.now() / 1000);
  const h = 3600;
  const d = 24 * h;
  const out: Array<{ name: string; size: number; mtime: number; gz: boolean }> = [
    { name: 'latest.log', size: 329728, mtime: t - 120, gz: false },
    { name: 'debug.log', size: 4089856, mtime: t - 180, gz: false },
  ];
  const date = (ts: number) => new Date(ts * 1000).toISOString().slice(0, 10);
  // 35 packed logs, newest first: 18 dated server logs and 17 debug rollovers, spread over 30 days.
  for (let i = 0; i < 35; i++) {
    const at = t - Math.round((i + 0.4) * (30 * d / 35));
    const size = (40 + ((i * 37) % 81)) * 1024;
    const debug = i % 2 === 1;
    out.push({ name: debug ? `debug-${Math.floor(i / 2) + 1}.log.gz` : `${date(at)}-${(i % 3) + 1}.log.gz`, size, mtime: at, gz: true });
  }
  return out;
}

/** Crash reports: the three of 25 Nov (a mod loading failure, then two server crashes a minute apart). */
function SUPPORT_CRASHES() {
  const base = Math.floor(Date.parse('2026-11-25T13:29:05Z') / 1000);
  const row = (ts: number, file: string, label: string, size: number) => ({ file, label, mtime: ts, size });
  return [
    row(base, 'crash-2026-11-25_13.29.05-server.txt', 'Server crash on 2026-11-25', 59352),
    row(base - 59, 'crash-2026-11-25_13.28.06-server.txt', 'Server crash on 2026-11-25', 59340),
    row(base - 1240, 'crash-2026-11-25_13.08.25-fml.txt', 'Mod loading failed on 2026-11-25', 3711),
  ];
}

export function supportCatalog(): MockRes {
  return ok({
    bundle_version: 3,
    soft_budget_bytes: 25 * MiB,
    hard_budget_bytes: 100 * MiB,
    presets: PRESETS.map((id) => ({ id, options: presetOptions(id) })),
    logs: SUPPORT_LOGS(),
    crashes: SUPPORT_CRASHES(),
    spark: [{ name: 'tick-profile-2026-11-25.sparkprofile', size: 2516582, mtime: 1795609800, source_path: 'config/spark/tick-profile-2026-11-25.sparkprofile' }],
    hangs: [],
    rulebook: [],
    stores: {
      live_history: { present: true, size: 31457280 },
      ops_cache: { present: true, size: 4194304 },
      performance_rollups: { present: true, size: 9437184 },
      server_properties: { present: true, size: 1264, mtime: 1790000000 },
      server_toml: { present: false },
      snapshot: { present: true, size: 524288 },
      state: { present: true, size: 65536 },
      watchtower_conf: { present: true, size: 2048, mtime: 1792900000 },
    },
  });
}

/** handleSupportQualityGate, ReportRoutes.java:113-144; check ids and the pass, warn, skip words from core/report/SupportQualityGate.java. */
function qualityGate(r: MockReq): MockRes {
  const opts = (r.body.options && typeof r.body.options === 'object' ? r.body.options : r.body) as Body;
  const preset = str(r.body.preset || opts.preset) || 'QUICK';
  const crashRelevant = preset === 'SERVER_TRIAGE' || preset === 'FULL_EVIDENCE';
  const crashesOff = opts.include_crashes === false;
  const checks = [
    { id: 'log_present', status: 'pass', message: 'The latest log is in the pack.', required: true },
    { id: 'mod_list', status: 'pass', message: 'The mod list is in the pack.', required: false },
    { id: 'java_loader', status: 'pass', message: 'Java and loader versions are in the pack.', required: false },
    { id: 'secrets_redacted', status: 'pass', message: 'Secrets and player addresses are redacted.', required: true },
    crashRelevant && crashesOff
      ? { id: 'crash_if_relevant', status: 'warn', message: 'No crash report is selected, but this server has crashed recently.', required: false }
      : { id: 'crash_if_relevant', status: 'pass', message: 'Crash reports are included when they matter.', required: false },
    preset === 'FULL_EVIDENCE'
      ? { id: 'incident_window', status: 'warn', message: 'Pack the log after the crash so the incident is inside it.', required: false }
      : { id: 'incident_window', status: 'skip', message: 'No incident window needed for this pack.', required: false },
    { id: 'hang_dump', status: 'skip', message: 'No soft-hang dump to include.', required: false },
  ];
  const n = (s: string) => checks.filter((c) => c.status === s).length;
  return ok({ override_allowed: true, summary: { pass: n('pass'), warn: n('warn'), skip: n('skip') }, checks, ok: true });
}

/** handleSupportCompose, ReportRoutes.java:146-186. */
function supportCompose(r: MockReq, c: MockCtx): MockRes {
  const comp = c.state.compose;
  if (comp.phase === 'running') return ok({ status: 'already_running', running: true, mode: 'support_compose' }, 409);
  const preset = PRESETS.includes(str(r.body.preset) as Preset) ? str(r.body.preset) : 'QUICK';
  Object.assign(comp, { phase: 'running', polls: 0, preset, startedAt: tick(c.state), finishedAt: undefined, zip: undefined });
  return ok(
    { status: 'started', mode: 'support_compose', running: true, preset, message: 'Composing support bundle. Poll /api/reports/status, then GET /api/support/bundle.' },
    202,
  );
}

/** handleSupportBundle, ReportRoutes.java:188-222. */
function supportBundle(_r: MockReq, c: MockCtx): MockRes {
  const comp = c.state.compose;
  if (comp.phase === 'running') return fail(409, 'compose_running', 'Support compose still running. Wait for zip_ready.');
  if (comp.phase !== 'ready') return fail(404, 'not_ready', 'No support zip ready. POST /api/support/compose first.');
  const name = comp.zip!.split('/').pop()!;
  return {
    status: 200,
    body: 'PK\u0005\u0006' + '\u0000'.repeat(18),
    contentType: 'application/zip',
    headers: { 'content-disposition': `attachment; filename="${name}"` },
  };
}

const STAGES = [
  { stage: 'logs', label: 'Collecting logs', detail: 'Reading latest.log and the crash reports you picked.' },
  { stage: 'redact', label: 'Redacting', detail: 'Hiding secrets, addresses and player names.' },
  { stage: 'zip', label: 'Building the zip', detail: 'Writing the support pack.' },
];

/** handleReportsStatus, ReportRoutes.java:374-418. The stage fields are not in the shape; the jar sends them while it runs. */
function reportsStatus(_r: MockReq, c: MockCtx): MockRes {
  const comp = c.state.compose;
  if (comp.phase === 'idle') return ok({ running: false, success: false, message: '', mode: 'support_compose', zip_ready: false });
  if (comp.phase === 'running') {
    comp.polls += 1;
    if (comp.polls > STAGES.length) {
      comp.phase = 'ready';
      comp.finishedAt = tick(c.state);
      comp.zip = `/home/mc/server/watchtower/support/watchtower-support-${comp.finishedAt.replace(/[-:]/g, '')}.zip`;
    } else {
      const st = STAGES[comp.polls - 1]!;
      return ok({ running: true, success: false, message: 'Composing support bundle.', mode: 'support_compose', zip_ready: false, started_at: comp.startedAt, stage: st.stage, stage_label: st.label, stage_detail: st.detail });
    }
  }
  return ok({
    running: false,
    success: true,
    message: 'Support bundle ready.',
    mode: 'support_compose',
    zip_ready: true,
    started_at: comp.startedAt,
    finished_at: comp.finishedAt,
    facts_path: '/home/mc/server/watchtower/support/facts.json',
    zip_path: comp.zip,
  });
}

// ---------------------------------------------------------------------------------------------------------------
// Rulebook: http/routes/RulebookRoutes.java
// ---------------------------------------------------------------------------------------------------------------

const BAD_REQUEST = 'WatchTower could not read that request.';

/** summary, RulebookRoutes.java:146-190. */
function rulebookGet(_r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  const builtin = s.rules.filter((x) => x.source === 'builtin');
  const official = s.rules.filter((x) => x.source === 'official');
  const sources: Body[] = [{ source: 'builtin', version: s.rulebook.builtin, rules: builtin.length, diagnostics: 0, messages: [] }];
  if (official.length > 0) sources.push({ source: 'official', version: s.rulebook.loaded ?? '2026.11.0', rules: official.length, diagnostics: 0, messages: [] });
  return ok({
    merged_version: s.rulebook.loaded ?? s.rulebook.builtin,
    sources,
    switched_off: s.rules.filter((x) => !x.on).length,
    paused: s.rules.filter((x) => x.waiting_for_data).length,
    needs_newer: s.rules.filter((x) => x.needs_newer).length,
    update: {
      updates_enabled: s.internet.RULEBOOK_UPDATES === true,
      source: String(s.settings.rulebook_source),
      pin: s.rulebook.pin,
      loaded_version: s.rulebook.loaded,
      loaded_at: s.rulebook.loadedAt,
      current_version: s.rulebook.loaded ?? s.rulebook.builtin,
      previous_version: s.rulebook.previous,
      last_check_at: s.rulebook.lastCheckAt,
      last_result: s.rulebook.lastResult,
      last_reason: s.rulebook.lastReason,
      // RulebookRoutes.reasonCode: only the "answered 404" sentence has a code.
      last_reason_code: /\b404\b/.test(s.rulebook.lastReason ?? '') ? 'not_published' : null,
      import_result: null,
      import_reason: null,
    },
  });
}

/** Rule rows, RulebookRoutes.java:295-305; the groups and unknown_switches come with them. */
function rulebookRules(_r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  return ok({
    rules: s.rules.map((x) => ({ ...x })),
    groups: {
      detector_checks: CHECKS.map((ck) => ({ key: ck.key, name: ck.name, enabled: s.checks[ck.key] })),
      pack_switches: PACK_SWITCHES.map((p) => ({ ...p })),
    },
    unknown_switches: [...s.orphans],
  });
}

/** switchRule, RulebookRoutes.java:388-445. `on: null` on an orphan id clears it. */
function rulebookSwitch(r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  const id = str(r.body.id);
  if (!id || !(typeof r.body.on === 'boolean' || r.body.on === null)) return fail(400, BAD_REQUEST);
  const orphan = s.orphans.indexOf(id);
  if (r.body.on === null) {
    if (orphan < 0) return fail(404, 'No rule with that id.');
    s.orphans.splice(orphan, 1);
    record(c, 'rule_switch_cleared', id);
    return ok({ id, cleared: true });
  }
  const rule = s.rules.find((x) => x.id === id);
  if (!rule) return fail(404, 'No rule with that id.');
  if (rule.needs_newer && r.body.on === true) return fail(409, 'This rule needs a newer WatchTower.');
  rule.on = r.body.on;
  record(c, 'rule_switched', id, r.body.on ? 'on' : 'off');
  return ok({ ...rule });
}

/** update, RulebookRoutes.java:560-575. Replies are the update object plus result and applied. */
function rulebookUpdate(r: MockReq, c: MockCtx): MockRes {
  const s = c.state;
  const rb = s.rulebook;
  const action = str(r.body.action);
  if (!['check', 'builtin', 'official', 'pin', 'rollback'].includes(action)) return fail(400, BAD_REQUEST);
  let result = 'ok';
  let applied = false;
  if (action === 'pin') {
    const v = str(r.body.version);
    if (!/^[A-Za-z0-9._+-]+$/.test(v)) return fail(400, 'A pinned version can only use letters, numbers, dots, dashes, plus signs and underscores.');
    rb.pin = v;
    rb.lastReason = `Updates are pinned to ${v}.`;
  } else if (action === 'rollback') {
    if (!rb.previous) {
      rb.lastResult = 'failed';
      rb.lastReason = 'There is no previous rulebook to restore.';
      return ok({ ...(rulebookGet(r, c).body as Body).update as Body, result: 'failed', applied: false });
    }
    const was = rb.loaded;
    rb.loaded = rb.previous;
    rb.previous = was;
    rb.pin = rb.loaded;
    rb.lastReason = `Restored ${rb.loaded} and pinned updates to it.`;
    applied = true;
  } else if (action === 'builtin') {
    s.settings.rulebook_source = 'builtin';
    rb.lastReason = 'Using the rulebook that ships with WatchTower.';
  } else if (action === 'official') {
    s.settings.rulebook_source = 'official';
    rb.lastReason = 'Using the official rulebook.';
  } else {
    if (!s.internet.RULEBOOK_UPDATES) {
      rb.lastResult = 'skipped';
      rb.lastReason = 'Rulebook updates are off.';
      return ok({ ...(rulebookGet(r, c).body as Body).update as Body, result: 'skipped', applied: false });
    }
    rb.lastCheckAt = new Date().toISOString().replace(/\.\d+Z$/, 'Z');
    // The not-published state keeps answering 404, as the real host does for a jar with no rulebook folder yet.
    if (rb.published === false) result = 'failed';
    rb.lastReason = rb.published === false ? 'Server answered 404.' : 'Already on the newest rulebook.';
  }
  rb.lastResult = result;
  record(c, 'rulebook_update', action);
  const doc = rulebookGet(r, c).body as Body;
  return ok({ ...(doc.update as Body), result, applied });
}

// ---------------------------------------------------------------------------------------------------------------
// Storage: http/routes/StorageRoutes.java. The existing mock-api handlers keep /api/storage/recovery.
// ---------------------------------------------------------------------------------------------------------------

function storageWithPending(c: MockCtx): MockRes {
  return ok({ ...c.storageDoc(), pending: c.state.storage.pending, fullDetailPendingHours: c.state.storage.pendingHours });
}

/** Non-owners get the wording mock-api already uses for the storage routes (kept so its tests stay true). */
function storageOwner(c: MockCtx): MockRes | undefined {
  if (!c.user) return fail(401, 'session_expired', 'Session expired, sign in again');
  return c.user.role === 'owner' ? undefined : fail(403, OLD_OWNER_TEXT);
}

/** handleEngine, StorageRoutes.java. The engine only changes at the next restart, so the reply shows a pending move. */
function storageEngine(r: MockReq, c: MockCtx): MockRes {
  const denied = storageOwner(c);
  if (denied) return denied;
  const engine = str(r.body.engine);
  if (engine !== 'sqlite' && engine !== 'json') return fail(400, BAD_REQUEST);
  if (engine === 'sqlite') return fail(409, 'This server already keeps its records in the database.');
  if (c.state.storage.pending) return fail(409, 'A switch is already waiting for the next restart. Cancel it first.');
  c.state.storage.pending = 'export';
  record(c, 'storage_engine', engine, 'Move to JSON files at the next restart');
  return storageWithPending(c);
}

/** Cancel only undoes an engine switch. Without a pending one it answers like the existing mock did. */
function storageCancel(_r: MockReq, c: MockCtx): MockRes | undefined {
  if (!c.user || c.user.role !== 'owner') return undefined;
  if (!c.state.storage.pending) return fail(409, 'There is no switch waiting to cancel.');
  c.state.storage.pending = null;
  record(c, 'storage_cancel', undefined, 'Cancelled the waiting switch');
  return storageWithPending(c);
}

/** handleFullDetail, StorageRoutes.java:202-228. Choices are StorageApi.fullDetailChoices (24, 72, 168 hours). */
function storageFullDetail(r: MockReq, c: MockCtx): MockRes {
  const denied = storageOwner(c);
  if (denied) return denied;
  const hours = r.body.hours;
  if (typeof hours !== 'number' || !Number.isInteger(hours) || hours < 0 || hours > 100000) return fail(400, BAD_REQUEST);
  if (![24, 72, 168].includes(hours)) return fail(409, 'Pick 1, 3 or 7 days.');
  const running = 24;
  if (hours === running && c.state.storage.pendingHours === null) {
    return storageWithPending(c);
  }
  c.state.storage.pendingHours = hours === running ? null : hours;
  const days = hours / 24;
  record(c, 'storage_full_detail', undefined, `Set the full-detail window to ${days} ${days === 1 ? 'day' : 'days'}, from the next restart.`);
  return storageWithPending(c);
}

// ---------------------------------------------------------------------------------------------------------------
// Cloud backup source (BackupSourceRoutes, owner only)
// ---------------------------------------------------------------------------------------------------------------

const CLOUD_HOST = /^[A-Za-z0-9.-]+(:[0-9]{1,5})?$/;

/** BackupSourceService.allowedHost: no localhost, no 127/8, 0/8 or 169.254/16, a bare number must be four octets, port 1 to 65535. */
function cloudHostAllowed(endpoint: string): boolean {
  let host = endpoint;
  const colon = endpoint.indexOf(':');
  if (colon >= 0) {
    host = endpoint.slice(0, colon);
    const port = Number(endpoint.slice(colon + 1));
    if (port < 1 || port > 65535) return false;
  }
  host = host.toLowerCase();
  if (host === '' || host === 'localhost' || host.endsWith('.localhost')) return false;
  if (/^[0-9.]+$/.test(host)) {
    const parts = host.split('.');
    if (parts.length !== 4 || !parts.every((x) => /^[0-9]{1,3}$/.test(x) && Number(x) <= 255)) return false;
    const [a, b] = parts.map(Number);
    return a !== 127 && a !== 0 && !(a === 169 && b === 254);
  }
  return true;
}

function cloudView(c: MockCtx): MockRes {
  const k = c.state.cloud;
  const source: Body = { id: 's3', provider: 's3', label: 'Cloud storage', enabled: k.enabled, endpoint: k.endpoint, region: k.region, bucket: k.bucket, prefix: k.prefix, has_secret: k.hasSecret };
  if (k.last) {
    source.last = { ...k.last };
    source.history = k.history.map((h) => ({ ...h }));
  }
  return ok({ check_enabled: c.state.internet[CLOUD_GATE] ?? false, sources: [source] });
}

function cloudGet(_r: MockReq, c: MockCtx): MockRes {
  return cloudView(c);
}

function cloudPut(r: MockReq, c: MockCtx): MockRes {
  const b = r.body;
  const k = c.state.cloud;
  if (typeof b.endpoint === 'string' && b.endpoint.trim() !== '' && !CLOUD_HOST.test(b.endpoint.trim())) {
    return fail(400, 'bad_endpoint', 'The address must be a host name such as s3.example.com, with no https:// and no slashes.');
  }
  let endpoint = typeof b.endpoint === 'string' ? b.endpoint.trim() : null;
  if (endpoint !== null && endpoint.endsWith(':443')) endpoint = endpoint.slice(0, -4);
  if (endpoint !== null && endpoint !== '' && !cloudHostAllowed(endpoint)) {
    return fail(400, 'bad_endpoint', 'The address must be a host name such as s3.example.com, with no https:// and no slashes.');
  }
  if (typeof b.enabled === 'boolean') k.enabled = b.enabled;
  if (endpoint !== null) k.endpoint = endpoint;
  if (typeof b.region === 'string') k.region = b.region.trim();
  if (typeof b.bucket === 'string') k.bucket = b.bucket.trim();
  if (typeof b.prefix === 'string') k.prefix = b.prefix.trim();
  const hadKeys = k.hasSecret;
  if (typeof b.access_key === 'string' || typeof b.secret_key === 'string') {
    const a = typeof b.access_key === 'string' ? b.access_key.trim() : hadKeys ? 'x' : '';
    const sk = typeof b.secret_key === 'string' ? b.secret_key.trim() : hadKeys ? 'x' : '';
    k.hasSecret = a !== '' && sk !== '';
  }
  record(c, 'api_write', '/api/backups/sources');
  return cloudView(c);
}

function cloudDelete(_r: MockReq, c: MockCtx): MockRes {
  c.state.cloud = { enabled: false, endpoint: '', region: '', bucket: '', prefix: '', hasSecret: false, history: [] };
  record(c, 'api_write', '/api/backups/sources/s3');
  return cloudView(c);
}

function cloudCheck(_r: MockReq, c: MockCtx): MockRes {
  const k = c.state.cloud;
  if (!(c.state.internet[CLOUD_GATE] ?? false) || !k.enabled) return ok({ ran: false, results: [] });
  let res: CloudResult;
  if (!k.endpoint || !k.bucket || !k.hasSecret) {
    res = { id: 's3', label: 'Cloud storage', state: 'error', count: 0, checked_at: tick(c.state), error: 'The address, bucket and keys are not all filled in yet.' };
  } else {
    res = { id: 's3', label: 'Cloud storage', state: 'ok', count: 14, newest_at: '2026-10-31T03:00:41Z', newest_size_bytes: 19757547520, checked_at: tick(c.state) };
  }
  k.last = res;
  k.history = [res, ...k.history].slice(0, 30);
  record(c, 'api_write', '/api/backups/sources/check');
  return ok({ ran: true, results: [{ ...res }] });
}

// ---------------------------------------------------------------------------------------------------------------
// Route table
// ---------------------------------------------------------------------------------------------------------------

const ROUTES: Record<string, Spec> = {
  'POST /api/backups/scan': { access: 'full', write: true, run: backupScan },
  'POST /api/backups/verify': { access: 'full', write: true, run: backupVerify },
  'POST /api/backups/test-restore': { access: 'full', write: true, run: backupTestRestore },
  'GET /api/backups/test-restore/status': { access: 'full', write: true, run: backupTestRestoreStatus },
  'POST /api/backups/test-restore/cleanup': { access: 'full', write: true, run: backupCleanup },
  'POST /api/backups/dirs': { access: 'full', write: true, run: backupDirs },
  'POST /api/backups/external': { access: 'full', write: true, run: backupExternal },
  'POST /api/backups/external/test': { access: 'full', write: true, run: backupExternalTest },
  'GET /api/backups/sources': { access: 'owner', write: true, run: cloudGet },
  'PUT /api/backups/sources': { access: 'owner', write: true, run: cloudPut },
  'DELETE /api/backups/sources/s3': { access: 'owner', write: true, run: cloudDelete },
  'POST /api/backups/sources/check': { access: 'owner', write: true, run: cloudCheck },
  'GET /api/fs/roots': { access: 'admin', write: false, run: fsRoots },
  'GET /api/fs/list': { access: 'admin', write: false, run: fsList },
  'GET /api/settings': { access: 'full', write: true, run: (_r, c) => ok(settingsDoc(c.state)) },
  'POST /api/settings': { access: 'full', write: true, run: settingsPost },
  'GET /api/settings/data-kept': { access: 'full', write: false, run: dataKeptGet },
  'POST /api/settings/data-kept/preview': { access: 'full', write: true, run: dataKeptPreview },
  'GET /api/outbound': { access: 'owner', write: false, run: outboundGet },
  'GET /api/health/jobs': { access: 'owner', write: false, run: jobsGet },
  'GET /api/data-sources': { access: 'full', write: false, run: dataSourcesGet },
  'GET /api/audit-log': { access: 'full', write: false, run: auditGet },
  'GET /api/accounts': { access: 'owner', write: true, run: accountsGet },
  'POST /api/accounts': { access: 'owner', write: true, run: accountCreate },
  'POST /api/accounts/update': { access: 'owner', write: true, run: accountUpdate },
  'POST /api/accounts/delete': { access: 'owner', write: true, run: accountDelete },
  'POST /api/accounts/reset-password': { access: 'owner', write: true, run: accountReset },
  'PUT /api/accounts/me/appearance': { access: 'full', write: false, run: appearancePut },
  'POST /api/accounts/me/minecraft': { access: 'full', write: false, run: minecraftPost },
  'POST /api/auth/totp/setup': { access: 'full', write: false, run: totpSetup },
  'POST /api/auth/totp/confirm': { access: 'full', write: false, run: totpConfirm },
  'POST /api/auth/totp/disable': { access: 'full', write: false, run: totpDisable },
  'POST /api/auth/recovery/regenerate': { access: 'full', write: false, run: recoveryRegenerate },
  'POST /api/auth/change-username': { access: 'full', write: false, run: changeUsername },
  'POST /api/support/quality-gate': { access: 'full', write: true, run: qualityGate },
  'POST /api/support/compose': { access: { cap: 'support.compose' }, write: true, run: supportCompose },
  'GET /api/support/catalog': { access: 'full', write: true, run: supportCatalog },
  'GET /api/support/bundle': { access: 'admin', write: true, run: supportBundle },
  'GET /api/reports/status': { access: 'full', write: true, run: reportsStatus },
  'GET /api/rulebook': { access: 'full', write: true, run: rulebookGet },
  'GET /api/rulebook/rules': { access: 'full', write: true, run: rulebookRules },
  'POST /api/rulebook/rules/switch': { access: 'full', write: true, run: rulebookSwitch },
  'POST /api/rulebook/update': { access: 'full', write: true, run: rulebookUpdate },
  'POST /api/storage/engine': { access: 'full', write: false, run: storageEngine },
  'POST /api/storage/cancel': { access: 'full', write: false, run: storageCancel },
  'POST /api/storage/full-detail': { access: 'full', write: false, run: storageFullDetail },
};

/** /api/config is PUBLIC (no sign-in), so it skips the gate. */
const PUBLIC: Record<string, (r: MockReq, c: MockCtx) => MockRes> = { 'GET /api/config': configGet };

export function stage7Handles(method: string, pathname: string): boolean {
  const key = `${method} ${pathname}`;
  return key in ROUTES || key in PUBLIC;
}

export function handleStage7(req: MockReq, ctx: MockCtx): MockRes | undefined {
  const key = `${req.method} ${req.pathname}`;
  const open = PUBLIC[key];
  if (open) return open(req, ctx);
  const spec = ROUTES[key];
  if (!spec) return undefined;
  // The storage routes keep mock-api's own owner wording and its signed-out answer, so they check themselves.
  if (req.pathname.startsWith('/api/storage/')) return spec.run(req, ctx);
  return gate(spec, req, ctx) ?? spec.run(req, ctx);
}
