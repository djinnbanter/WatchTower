/**
 * Pure rules for the Audit log (Settings, panel `audit`). Board: DeskSettings.dc.html, Audit log section.
 * Route: GET /api/audit-log?limit=N (default 200) answers {entries[], truncated, retention_days, max_entries}
 * (DashboardAuthHttp.handleAuditLog :1029-1054). Java refuses any account that cannot write with 403 read_only_account
 * (:1034-1037, sendReadOnly :1118), so a viewer is shown a calm state and the request is never made.
 * An entry is {at, event, actor, actorId?, role?, target?, detail?, ip, result} (core/audit/AuditEvent.java record, :9-18);
 * result is ok, denied or failed (:20-22). Event names are the ones DashboardAudit and the route files write; unknown
 * ones are shown by name, so a new event never breaks the list.
 */
import { stampLabel } from './whenLabels';

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const text = (v: unknown): string => (typeof v === 'string' ? v.trim() : '');

export type AuditRow = {
  id: string;
  at: string;
  event: string;
  actor: string;
  role: string;
  target: string;
  detail: string;
  ip: string;
  result: string;
};

export type AuditDoc = { rows: AuditRow[]; truncated: boolean; retentionDays: number; maxEntries: number };

const num = (v: unknown): number => (typeof v === 'number' && Number.isFinite(v) ? v : 0);

/** The rows the list can show. A row with no time or no event is dropped; no actor reads "unknown", as Java writes it. */
export function parseAuditRows(doc: unknown): AuditDoc {
  const d = rec(doc);
  const rows: AuditRow[] = [];
  const entries = Array.isArray(d.entries) ? d.entries : [];
  entries.forEach((raw, i) => {
    const r = rec(raw);
    const at = text(r.at);
    const event = text(r.event);
    if (!at || !event) return;
    rows.push({
      id: `${at}#${i}`,
      at,
      event,
      actor: text(r.actor) || 'unknown',
      role: text(r.role),
      target: text(r.target),
      detail: text(r.detail),
      ip: text(r.ip),
      result: text(r.result) || 'ok',
    });
  });
  return { rows, truncated: d.truncated === true, retentionDays: num(d.retention_days), maxEntries: num(d.max_entries) };
}

const or = (v: string, fallback: string): string => v || fallback;
const tail = (v: string): string => (v ? `: ${v}` : '');

/** What happened, without the actor (the board shows the actor in its own column). */
const SAY: Record<string, (r: AuditRow) => string> = {
  login_ok: () => 'Signed in',
  login: () => 'Signed in',
  logout: () => 'Signed out',
  login_failed: (r) => {
    if (r.detail === '2fa_code') return 'Entered a wrong two-step code';
    if (r.detail === '2fa_locked') return 'Locked out after too many wrong two-step codes';
    const n = /count=(\d+)/.exec(r.detail)?.[1];
    if (n) return `Sign-in as ${r.actor} failed ${n} ${n === '1' ? 'time' : 'times'}${r.ip ? ' from ' + r.ip : ''}`;
    return 'Sign-in failed';
  },
  password_changed: () => 'Changed their password',
  totp_enabled: () => 'Turned on two-step sign-in',
  totp_disabled: () => 'Turned off two-step sign-in',
  recovery_codes_regenerated: () => 'Made new recovery codes',
  appearance_saved: () => 'Changed their look or time zone',
  settings_changed: (r) => `Changed settings${tail(r.detail)}`,
  conf_line_written: (r) => `Wrote ${or(r.target, 'a setting')} to watchtower.conf`,
  config_saved: (r) => `Saved the config file ${r.target}`.trim(),
  config_undone: (r) => `Undid a change to ${or(r.target, 'a config file')}`,
  rule_switched: (r) => `Turned rule ${r.target} ${r.detail}`.replace(/\s+/g, ' ').trim(),
  rule_switch_cleared: (r) => `Reset the switch for rule ${r.target}`.trim(),
  rulebook_update: (r) => `Changed rulebook updates${tail(r.detail)}`,
  rulebook_rollback: (r) => `Rolled back the rulebook${tail(r.detail)}`,
  storage_switch: (r) => or(r.detail, 'Asked to switch the storage engine at the next restart'),
  storage_cancel: (r) => or(r.detail, 'Cancelled the pending storage switch'),
  storage_recovery: (r) => `Storage recovery: ${or(r.detail, 'the database was handled')}`,
  storage_full_detail: (r) => or(r.detail, 'Changed the full-detail window'),
  issue_acked: (r) => `Marked reviewed: ${or(r.target, 'an issue')}`,
  issue_unacked: (r) => `Reopened ${or(r.target, 'an issue')}`,
  issue_suppressed: (r) => `Hid ${or(r.target, 'a rule')}`,
  issue_unsuppressed: (r) => `Showed ${or(r.target, 'a rule')} again`,
  crash_acked: (r) => `Marked crash ${r.target} reviewed`.replace('  ', ' ').trim(),
  crash_unacked: (r) => `Reopened crash ${r.target}`.trim(),
  account_created: (r) => `Added the account ${r.target}${r.detail ? ` (${r.detail.replace('role=', '')})` : ''}`.trim(),
  account_role_changed: (r) => `Changed the role for ${or(r.target, 'an account')}${tail(r.detail)}`,
  account_disabled: (r) => `Disabled ${or(r.target, 'an account')}`,
  account_enabled: (r) => `Enabled ${or(r.target, 'an account')} again`,
  account_deleted: (r) => `Deleted ${or(r.target, 'an account')}`,
  account_password_reset: (r) => `Reset the password for ${or(r.target, 'an account')}`,
  account_capabilities_changed: (r) => `Changed the extras for ${or(r.target, 'an account')}`,
  account_minecraft_link: (r) => `Linked a Minecraft player to ${or(r.target, 'an account')}`,
  account_minecraft_unlink: (r) => `Unlinked the Minecraft player from ${or(r.target, 'an account')}`,
  mod_disabled: (r) => `Disabled the jar ${r.target}`.trim(),
  mod_enabled: (r) => `Enabled the jar ${r.target}`.trim(),
  mod_swap: (r) => `Applied a mod jar update${r.target ? ` (${r.target})` : ''}`,
  mod_batch: (r) => `Applied a batch of mod updates${r.target ? ` (${r.target})` : ''}`,
  mod_install: (r) => `Installed a mod jar${r.target ? ` (${r.target})` : ''}`,
  mod_quarantine: (r) => `Quarantined the jar ${r.target}`.trim(),
  mod_swap_undo: (r) => `Undid a mod jar change${r.target ? ` (${r.target})` : ''}`,
  mod_disable_failed: (r) => `Could not disable the jar ${r.target}${tail(r.detail)}`.trim(),
  mod_enable_failed: (r) => `Could not enable the jar ${r.target}${tail(r.detail)}`.trim(),
  mod_change_done: (r) => `A mod change finished${tail(r.detail)}`,
  mod_change_failed: (r) => `A mod change failed${tail(r.detail)}`,
  backup_verify_queued: (r) => `Queued a backup check${r.target ? ` (${r.target})` : ''}`,
  backup_verified: (r) => `Checked backup ${r.target}${tail(r.detail)}`.replace('  ', ' ').trim(),
  backup_test_restore_ok: (r) => `Test restored ${r.target}`.trim(),
  backup_test_restore_cleanup: (r) => `Cleaned up test restore ${r.target}`.trim(),
  api_write: (r) => `Ran ${or(r.target, 'an action')}`,
  write_denied: (r) => `Was blocked from ${or(r.target, 'a change')}`,
};

/** "mod_swap_x" becomes "Mod swap x". Used only for an event this file does not know. */
const humanize = (event: string): string => {
  const words = event.replace(/[_.]+/g, ' ').trim();
  return words ? words.charAt(0).toUpperCase() + words.slice(1) : 'Something happened';
};

export const describeAuditEvent = (r: AuditRow): string => (SAY[r.event] ? SAY[r.event](r) : humanize(r.event));

/** The red "Blocked" tag: the server refused it (denied) or it failed. */
export const isBlocked = (r: AuditRow): boolean => r.result === 'denied' || r.result === 'failed';

export type AuditBand = 'all' | 'changes' | 'accounts' | 'signins' | 'blocked';
export const BANDS: Array<{ id: AuditBand; label: string }> = [
  { id: 'all', label: 'All' },
  { id: 'changes', label: 'Changes' },
  { id: 'accounts', label: 'Accounts' },
  { id: 'signins', label: 'Sign-ins' },
  { id: 'blocked', label: 'Blocked' },
];

const SIGNIN_RE = /^(login|logout|totp|password|recovery)/;

/** Accounts, Sign-ins and Changes do not overlap. Blocked cuts across them, as the board counts it. */
export function bandOf(r: AuditRow): 'changes' | 'accounts' | 'signins' {
  if (r.event.startsWith('account')) return 'accounts';
  if (SIGNIN_RE.test(r.event)) return 'signins';
  return 'changes';
}

const inBand = (r: AuditRow, band: AuditBand): boolean => band === 'all' || (band === 'blocked' ? isBlocked(r) : bandOf(r) === band);

/** Chip numbers count every loaded entry, whatever is typed in the search (DeskSettings counts the same way). */
export function bandCounts(rows: AuditRow[]): Record<AuditBand, number> {
  const out: Record<AuditBand, number> = { all: 0, changes: 0, accounts: 0, signins: 0, blocked: 0 };
  for (const b of BANDS) out[b.id] = rows.filter((r) => inBand(r, b.id)).length;
  return out;
}

/** One chip, then the search. The search looks at who, the event, what happened, the target and the detail. */
export function filterAudit(rows: AuditRow[], band: AuditBand, query: string): AuditRow[] {
  const q = query.trim().toLowerCase();
  return rows.filter((r) => {
    if (!inBand(r, band)) return false;
    if (!q) return true;
    return `${r.actor} ${r.event} ${describeAuditEvent(r)} ${r.target} ${r.detail}`.toLowerCase().includes(q);
  });
}

export const auditWhen = (r: AuditRow, now: Date, zone: string | undefined): string => stampLabel(r.at, now, zone, false) || 'Unknown time';

// ---------- CSV ----------

const CSV_HEAD = ['Time', 'Who', 'Role', 'Event', 'What happened', 'Target', 'Detail', 'Result'];

/** A cell. Quoted when it holds a comma, a quote or a line break. A leading = + - @, tab or CR gets a quote mark so a spreadsheet reads text. */
export function csvCell(value: string): string {
  const safe = /^[=+\-@\t\r]/.test(value) ? `'${value}` : value;
  return /[",\r\n]/.test(safe) ? `"${safe.replace(/"/g, '""')}"` : safe;
}

/** The whole file: one header line, one line per entry, CRLF between lines. */
export function auditCsv(rows: AuditRow[]): string {
  const lines = [CSV_HEAD.map(csvCell).join(',')];
  for (const r of rows) {
    lines.push([r.at, r.actor, r.role, r.event, describeAuditEvent(r), r.target, r.detail, r.result].map(csvCell).join(','));
  }
  return lines.join('\r\n') + '\r\n';
}

export const csvFileName = (day: string): string => `watchtower-audit-${day}.csv`;
/** DeskSettings export toast. */
export const exportToast = (count: number, file: string): string => `Exported ${count} ${count === 1 ? 'entry' : 'entries'} as ${file}.`;

// ---------- words ----------

export const AUDIT_FOOT = 'Entries cannot be edited or removed from the dashboard.';
export const NO_MATCH = 'No entries match that.';
export const NO_ENTRIES = 'Nothing has been written to the audit log yet.';
export const VIEWER_STATE = {
  title: 'The audit log is for admins and owners.',
  detail: 'Your account can look around but cannot read this log. Ask an owner if you need to know who did something.',
};

/** Shown only when the server cut the list short. The board has no such line; Java sends the three numbers. */
export function retentionLine(maxEntries: number, retentionDays: number, truncated: boolean): string {
  if (!truncated) return '';
  const keep = maxEntries > 0 && retentionDays > 0 ? ` WatchTower keeps up to ${maxEntries} entries for ${retentionDays} days.` : '';
  return `Showing the newest entries only.${keep}`;
}

/** Admins and owners may read the log; the server answers every other role with 403 read_only_account. */
export function auditGate(session: { can_write?: boolean } | undefined): 'wait' | 'read' | 'refused' {
  if (!session) return 'wait';
  return session.can_write === true ? 'read' : 'refused';
}
