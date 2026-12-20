/**
 * Pure rules for the Accounts list (Settings, panel `accounts`). Board: DeskSettings.dc.html, Accounts section.
 * Routes, all owner only (DashboardAuthHttp.requireOwner :1124, 403 owner_required; routes.gen.ts):
 *   GET  /api/accounts                {accounts[]}       handleAccountsList :618-641
 *   POST /api/accounts {username,role}                   handleAccountCreate :646-673, reply {ok,id,username,role,temp_password}
 *                                                        a duplicate or bad name is 400 invalid_account :670-672
 *   POST /api/accounts/update {id, role?, disabled?, mods_mutate?, mods_disable?, mods_config?, crashes_review?,
 *        support_compose?, capabilities?, minecraft_uuid?, minecraft_name?, clear_minecraft?}   :675-770; 409 last_owner :762
 *   POST /api/accounts/reset-password {id, clear_2fa?}   :961-992, reply {ok,temp_password}
 *   POST /api/accounts/delete {id}                       :994-1018; 400 cannot_delete_self :1008
 * A row: id, username, role, disabled, totp_enabled, created_at, last_login_at, is_you, minecraft_uuid and
 * minecraft_name (only when linked, putMinecraftLink :880-889), capabilities[] and can_* (putCapabilities :891-916).
 * Names: 3 to 32 of letters, digits, _ and - (DashboardAuthStore.java:769-777). A duplicate says "Username already in use"
 * (DashboardAuthStore.java:151, 275). Never fetch or store the temporary password in a query key: the panel keeps it in
 * component state only.
 */
import type { AuthSession } from '../../auth/types';
import { accountError, errorCode } from './accountView';
import { dayMonthLabel, stampLabel } from './whenLabels';

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const str = (v: unknown): string => (typeof v === 'string' ? v : '');

export type Role = 'owner' | 'admin' | 'viewer';
export const ROLE_LABEL: Record<Role, string> = { owner: 'Owner', admin: 'Admin', viewer: 'Viewer' };

/** DeskSettings add form: the three options, in board order. */
export const ROLE_CHOICES: Array<{ value: Role; label: string }> = [
  { value: 'viewer', label: 'Viewer, can only look' },
  { value: 'admin', label: 'Admin, can fix and change settings' },
  { value: 'owner', label: 'Owner, everything including accounts' },
];

/** DeskSettings legend under the table. */
export const LEGEND: Array<{ role: string; text: string }> = [
  { role: 'Owner', text: 'can do everything, including accounts.' },
  { role: 'Admin', text: 'can fix issues and change settings, plus the extras ticked for them.' },
  { role: 'Viewer', text: 'can only look.' },
];

export type ExtraKey = 'mods_mutate' | 'mods_disable' | 'mods_config' | 'crashes_review' | 'support_compose';

/** DeskSettings PERMS: body key, tick label, and the words for the toast. `flag` is the can_* field, `cap` the stored name. */
export const EXTRAS: Array<{ key: ExtraKey; label: string; verb: string; flag: string; cap: string }> = [
  { key: 'mods_mutate', label: 'Allow mod jar changes', verb: 'change mod jars', flag: 'can_mutate_mods', cap: 'mods.mutate' },
  { key: 'mods_disable', label: 'Allow disable and enable', verb: 'disable and enable mods', flag: 'can_disable_mods', cap: 'mods.disable' },
  { key: 'mods_config', label: 'Allow mod config edits', verb: 'edit mod configs', flag: 'can_edit_configs', cap: 'mods.config' },
  { key: 'crashes_review', label: 'Allow crash review', verb: 'review crashes', flag: 'can_review_crashes', cap: 'crashes.review' },
  { key: 'support_compose', label: 'Allow support packs', verb: 'make support packs', flag: 'can_compose_support', cap: 'support.compose' },
];

export type AccountRow = {
  id: string;
  name: string;
  role: Role;
  disabled: boolean;
  twoStep: boolean;
  createdAt: string;
  lastLoginAt: string;
  isYou: boolean;
  mcName: string;
  mcUuid: string;
  extras: Record<ExtraKey, boolean>;
};

const toRole = (v: unknown): Role => (v === 'owner' || v === 'admin' ? v : 'viewer');

/** Rows the list can use. A row with no id or name is dropped. An owner always has every extra (AccountCapabilities.has). */
export function parseAccounts(doc: unknown): AccountRow[] {
  const list = rec(doc).accounts;
  if (!Array.isArray(list)) return [];
  const out: AccountRow[] = [];
  for (const raw of list) {
    const r = rec(raw);
    const id = str(r.id);
    const name = str(r.username);
    if (!id || !name) continue;
    const role = toRole(r.role);
    const caps = Array.isArray(r.capabilities) ? r.capabilities.filter((c): c is string => typeof c === 'string') : [];
    const extras = {} as Record<ExtraKey, boolean>;
    for (const x of EXTRAS) extras[x.key] = role === 'owner' || r[x.flag] === true || caps.includes(x.cap);
    out.push({
      id,
      name,
      role,
      disabled: r.disabled === true,
      twoStep: r.totp_enabled === true,
      createdAt: str(r.created_at),
      lastLoginAt: str(r.last_login_at),
      isYou: r.is_you === true,
      mcName: str(r.minecraft_name),
      mcUuid: str(r.minecraft_uuid),
      extras,
    });
  }
  return out;
}

function joinNames(names: string[]): string {
  if (names.length <= 2) return names.join(' and ');
  return names.slice(0, -1).join(', ') + ' and ' + names[names.length - 1];
}

/** DeskSettings headline. A disabled account is counted but never named as lacking two-step. */
export function accountsHeadline(rows: AccountRow[]): string {
  const noTwoStep = rows.filter((a) => !a.twoStep && !a.disabled).map((a) => a.name);
  const off = rows.filter((a) => a.disabled).length;
  return (
    `${rows.length}${rows.length === 1 ? ' person can' : ' people can'} sign in.` +
    (off ? ` ${off} disabled.` : '') +
    (noTwoStep.length ? ` ${joinNames(noTwoStep)} ${noTwoStep.length === 1 ? 'has' : 'have'} no two-step sign-in.` : ' Everyone uses two-step sign-in.')
  );
}

export type StepCell = { text: 'On' | 'Off' | 'Disabled'; tone: 'body' | 'needs' | 'serious' };
/** The Two-step column. The word always shows, so colour never carries the meaning alone. */
export function twoStepCell(a: AccountRow): StepCell {
  if (a.disabled) return { text: 'Disabled', tone: 'serious' };
  return a.twoStep ? { text: 'On', tone: 'body' } : { text: 'Off', tone: 'needs' };
}

export const lastSignIn = (a: AccountRow, now: Date, zone: string | undefined): string => (a.lastLoginAt ? stampLabel(a.lastLoginAt, now, zone, true) || 'Never' : 'Never');

const CAN: Record<Role, string> = {
  owner: 'Everything, including accounts.',
  admin: 'Fix issues and change settings, plus the extras below.',
  viewer: 'Only look.',
};

/** The open row's three facts: Can, Minecraft player, Added. */
export function accountFacts(a: AccountRow, zone: string | undefined): Array<{ k: string; v: string }> {
  return [
    { k: 'Can', v: CAN[a.role] },
    { k: 'Minecraft player', v: a.mcName || 'Not linked' },
    { k: 'Added', v: dayMonthLabel(a.createdAt, zone) || 'Unknown' },
  ];
}

/** The five ticks for an admin. An owner has no ticks (it can do everything) and a viewer cannot be given any. */
export const extrasFor = (a: AccountRow): Array<{ key: ExtraKey; label: string; on: boolean }> =>
  a.role === 'admin' ? EXTRAS.map((x) => ({ key: x.key, label: x.label, on: a.extras[x.key] })) : [];

/** The toast after a tick, as DeskSettings words it. */
export function extraToast(a: AccountRow, key: ExtraKey, on: boolean): string {
  const verb = EXTRAS.find((x) => x.key === key)?.verb ?? 'do that';
  return `${a.name} can ${on ? 'now' : 'no longer'} ${verb}.`;
}

// ---------- row actions and the inline confirm ----------

export type ConfirmKind = 'reset' | 'disable' | 'delete';
export type ActionId = ConfirmKind | 'enable';
export type Confirm = { id: string; kind: ConfirmKind } | null;
export type OpenState = { open: string | null; confirm: Confirm };

export const OWN_ROW = 'This is you. Change your password or two-step sign-in under';

/** Buttons under an open row. Your own row has none: it points at Security instead. */
export function rowActions(a: AccountRow): Array<{ id: ActionId; label: string; tone: 'ghost' | 'redline' }> {
  if (a.isYou) return [];
  return [
    { id: 'reset', label: 'Reset password', tone: 'ghost' },
    a.disabled ? { id: 'enable', label: 'Enable', tone: 'ghost' } : { id: 'disable', label: 'Disable', tone: 'ghost' },
    { id: 'delete', label: 'Delete', tone: 'redline' },
  ];
}

/** Enable has no confirm step (the board enables at once). The other three ask first. */
export const needsConfirm = (id: ActionId): id is ConfirmKind => id !== 'enable';

const CONFIRMS: Record<ConfirmKind, (name: string) => { text: string; yes: string }> = {
  reset: (n) => ({ text: `Make a new temporary password for ${n}? Their current one stops working.`, yes: 'Reset password' }),
  disable: (n) => ({ text: `Disable ${n}? They cannot sign in until you enable them again.`, yes: 'Disable' }),
  delete: (n) => ({ text: `Delete ${n}? The account goes. Their entries stay in the audit log.`, yes: 'Delete' }),
};

/**
 * The reset confirm's opt-in box: also turn off the account's two-step sign-in, for someone who lost their phone.
 * Shown only on a reset of an account that has two-step on. Sends `clear_2fa` (DashboardAuthHttp.java:976-984,
 * which also writes "clear_2fa=true" to the audit log).
 */
export function resetTwoStepOffer(kind: ConfirmKind, a: AccountRow): { label: string; note: string } | null {
  if (kind !== 'reset' || !a.twoStep) return null;
  return {
    label: 'Also turn off their two-step sign-in',
    note: 'Use this when they have lost their phone. They can turn it on again after they sign in. The audit log records it.',
  };
}

export function confirmFor(kind: ConfirmKind, name: string): { text: string; yes: string; tone: 'needs' | 'serious' } {
  return { ...CONFIRMS[kind](name), tone: kind === 'delete' ? 'serious' : 'needs' };
}

/** Opening or closing a row always clears a half answered confirm (DeskSettings toggle). */
export function toggleRow(s: OpenState, id: string): OpenState {
  return { open: s.open === id ? null : id, confirm: null };
}
export const askConfirm = (s: OpenState, id: string, kind: ConfirmKind): OpenState => ({ ...s, confirm: { id, kind } });
export const cancelConfirm = (s: OpenState): OpenState => ({ ...s, confirm: null });

// ---------- add form ----------

export const NAME_RULE = 'Use 3 to 32 letters, numbers, _ or - for the username.';
export const ADD_HELP = 'WatchTower makes a temporary password and shows it once.';
const NAME_RE = /^[a-z0-9_-]{3,32}$/i;

/** DeskSettings add checks, in its order. Empty text means the name can be sent. */
export function newNameProblem(raw: string, rows: AccountRow[]): string {
  const name = raw.trim();
  if (!NAME_RE.test(name)) return NAME_RULE;
  if (rows.some((a) => a.name.toLowerCase() === name.toLowerCase())) return duplicateLine(name);
  return '';
}
export const duplicateLine = (name: string): string => `There is already an account called ${name}.`;

/** What the server said for a create that failed. A duplicate keeps the board sentence (Java answers 400 invalid_account). */
export function createError(err: unknown, name: string): string {
  if (errorCode(err) === 'invalid_account') {
    const said = accountError(err, '');
    if (/already in use/i.test(said)) return duplicateLine(name.trim());
    if (/3-32|may only contain/i.test(said)) return NAME_RULE;
    return said || 'That account could not be made. Try again.';
  }
  return accountError(err, 'That account could not be made. Try again.');
}

/** The sentence under a row action that failed. The last owner (409 last_owner) and deleting yourself keep the server's words. */
export function actionError(err: unknown): string {
  return accountError(err, 'That did not work. Try again.');
}

// ---------- request bodies ----------

export const createAccountPayload = (name: string, role: Role): { username: string; role: Role } => ({ username: name.trim(), role });

export type UpdatePatch = Partial<Record<ExtraKey, boolean>> & {
  role?: Role;
  disabled?: boolean;
  capabilities?: string[];
  minecraft_uuid?: string;
  minecraft_name?: string;
  clear_minecraft?: boolean;
};
/** `id` plus only the keys that were set. An empty patch is not sent (Java would answer ok and change nothing). */
export function updateAccountPayload(id: string, patch: UpdatePatch): Record<string, unknown> {
  const body: Record<string, unknown> = { id };
  for (const [k, v] of Object.entries(patch)) if (v !== undefined) body[k] = v;
  return body;
}
export const resetPayload = (id: string, clearTwoStep = false): { id: string; clear_2fa?: true } => (clearTwoStep ? { id, clear_2fa: true } : { id });
export const deletePayload = (id: string): { id: string } => ({ id });

// ---------- results ----------

export type Temp = { name: string; password: string };
export type Outcome = { toast: string; temp: Temp | null };

/** The temporary password line (DeskSettings). */
export const tempLine = (name: string): string => `Temporary password for ${name}. It is shown once. They pick their own when they sign in.`;

/** What to say and what to show once after a create, reset, disable, enable or delete (a tick says its own words: extraToast). */
export function outcomeOf(kind: ActionId | 'create' | 'update', name: string, role: Role, reply: unknown): Outcome {
  const password = str(rec(reply).temp_password);
  const temp = password ? { name, password } : null;
  switch (kind) {
    case 'create':
      return { toast: `${name} was added as ${ROLE_LABEL[role]}.`, temp };
    case 'reset':
      return { toast: '', temp };
    case 'disable':
      return { toast: `${name} is disabled and signed out.`, temp: null };
    case 'enable':
      return { toast: `${name} can sign in again.`, temp: null };
    case 'delete':
      return { toast: `${name} was deleted.`, temp: null };
    case 'update':
      return { toast: '', temp: null };
  }
}

/** Only an owner may use this panel (requireOwner). Everyone else gets a calm sentence, not a failed request. */
export function accountsGate(session: AuthSession | undefined): { kind: 'wait' | 'owner' | 'owner_only' } {
  if (!session) return { kind: 'wait' };
  return session.can_manage_accounts === true || session.role === 'owner' ? { kind: 'owner' } : { kind: 'owner_only' };
}
export const OWNER_ONLY = { title: 'Only the owner can manage accounts.', detail: 'Ask the owner to add, change or remove an account. You can still change your own password and two-step sign-in under Security.' };
