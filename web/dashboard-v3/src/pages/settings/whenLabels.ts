/**
 * Short time labels for the Accounts list and the Audit log, in the account's time zone (session.ui_timezone) or the
 * browser's. Board: DeskSettings.dc.html (account "Last sign-in" `Thu 29 Oct 14:20`, "Added" `2 Sep`, audit time
 * `Thu 29 14:31`, both with `Today 21:02` for the same day). Pure, so `tsx --test` can run it.
 */

type Parts = { weekday: string; day: string; month: string; year: string; hour: string; minute: string };

function partsAt(ms: number, zone: string | undefined): Parts {
  const opts: Intl.DateTimeFormatOptions = { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' };
  let list: Intl.DateTimeFormatPart[];
  try {
    list = new Intl.DateTimeFormat('en-US', { ...opts, timeZone: zone || undefined }).formatToParts(ms);
  } catch {
    list = new Intl.DateTimeFormat('en-US', opts).formatToParts(ms);
  }
  const get = (t: Intl.DateTimeFormatPartTypes): string => list.find((p) => p.type === t)?.value ?? '';
  return { weekday: get('weekday'), day: get('day'), month: get('month'), year: get('year'), hour: get('hour'), minute: get('minute') };
}

const sameDay = (a: Parts, b: Parts): boolean => a.day === b.day && a.month === b.month && a.year === b.year;

/** `Today 21:02`, else `Thu 29 14:31`, or `Thu 29 Oct 14:20` with the month. Empty when the time cannot be read. */
export function stampLabel(iso: string, now: Date, zone: string | undefined, withMonth: boolean): string {
  const ms = Date.parse(iso);
  if (!Number.isFinite(ms)) return '';
  const p = partsAt(ms, zone);
  const clock = `${p.hour}:${p.minute}`;
  if (sameDay(p, partsAt(now.getTime(), zone))) return `Today ${clock}`;
  return `${p.weekday} ${p.day}${withMonth ? ' ' + p.month : ''} ${clock}`;
}

/** `2 Sep`. Empty when the time cannot be read. */
export function dayMonthLabel(iso: string, zone: string | undefined): string {
  const ms = Date.parse(iso);
  if (!Number.isFinite(ms)) return '';
  const p = partsAt(ms, zone);
  return `${p.day} ${p.month}`;
}

/** `2026-10-31`, for the CSV file name. */
export function isoDay(at: Date, zone: string | undefined): string {
  let text = '';
  try {
    text = new Intl.DateTimeFormat('en-CA', { year: 'numeric', month: '2-digit', day: '2-digit', timeZone: zone || undefined }).format(at);
  } catch {
    text = '';
  }
  return /^\d{4}-\d{2}-\d{2}$/.test(text) ? text : at.toISOString().slice(0, 10);
}

/** A full date and time for a tooltip, so `Sat 17` is never ambiguous. */
export function fullLabel(iso: string, zone: string | undefined): string {
  const ms = Date.parse(iso);
  if (!Number.isFinite(ms)) return '';
  const p = partsAt(ms, zone);
  return `${p.weekday} ${p.day} ${p.month} ${p.year} ${p.hour}:${p.minute}`;
}
