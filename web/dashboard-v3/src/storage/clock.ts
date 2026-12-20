function zoned(ms: number, timeZone: string | undefined, opts: Intl.DateTimeFormatOptions): string {
  try {
    return new Intl.DateTimeFormat('en-GB', { ...opts, timeZone }).format(ms);
  } catch {
    return new Intl.DateTimeFormat('en-GB', opts).format(ms);
  }
}

/** HH:MM, plus " on d MMM" when the day is not today in that zone (v2 A9). */
export function clock(iso: string, timeZone: string | undefined, now: Date): string | null {
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return null;
  const hm = zoned(ms, timeZone, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
  const day = (t: number) => zoned(t, timeZone, { year: 'numeric', month: '2-digit', day: '2-digit' });
  if (day(ms) === day(now.getTime())) return hm;
  return `${hm} on ${zoned(ms, timeZone, { day: 'numeric', month: 'short' })}`;
}
