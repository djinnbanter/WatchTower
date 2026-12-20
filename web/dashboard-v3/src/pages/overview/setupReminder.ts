/** The Overview line for setup steps the owner put off (maintainer decision M7). */
import type { WireSettings } from '../../api/wire.gen';
import type { AuthSession } from '../../auth/types';

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});

export type ReminderItem = { label: string; href: string };

export function setupReminder(
  record: unknown,
  settings: Partial<WireSettings> | undefined,
  session: Pick<AuthSession, 'role' | 'totp_enabled'> | undefined,
): { show: boolean; items: ReminderItem[] } {
  const none = { show: false, items: [] };
  if (session?.role !== 'owner' || !record || !settings) return none;
  const r = rec(record);
  if (r.reminderDismissed === true) return none;
  const items: ReminderItem[] = [];
  if (r.backupsDeferred === true && settings.backup_tracking_enabled !== true) items.push({ label: 'Set up backup checks', href: '?tab=backups' });
  if (r.totpDeferred === true && session.totp_enabled !== true) items.push({ label: 'Turn on two-step sign-in', href: '?tab=settings&panel=security' });
  return { show: items.length > 0, items };
}

/** The record to save for a dismissal, from a fresh read of the wizard route. Null when nothing may be written: a missing, damaged or unsaved record is never overwritten. Keeps every other key, completedAt included. */
export function dismissRecord(reply: unknown): Rec | null {
  const r = rec(reply);
  if (r.saved !== true || r.damaged === true) return null;
  if (!r.state || typeof r.state !== 'object' || Array.isArray(r.state)) return null;
  return { ...rec(r.state), reminderDismissed: true };
}
