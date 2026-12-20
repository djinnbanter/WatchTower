// Pregen time left, as Chunky and Distant Horizons write it (hh:mm:ss). Live and Overview both read it.

/** "About 7 days 8 hours left", "About 5 hours 12 minutes left". The server text is passed through when it is not hh:mm:ss. */
export function formatJobEta(raw: unknown, paused: boolean): string {
  if (typeof raw === 'string' && raw.trim()) {
    const s = raw.trim();
    const m = s.match(/^(\d+):(\d{2}):(\d{2})$/);
    if (!m) return `About ${s} left`;
    const totalHours = Number(m[1]);
    const mins = Number(m[2]);
    if (totalHours >= 24) {
      const days = Math.floor(totalHours / 24);
      const remHours = totalHours % 24;
      const dayPart = days === 1 ? '1 day' : `${days} days`;
      const hourPart = remHours > 0 ? ` ${remHours} ${remHours === 1 ? 'hour' : 'hours'}` : '';
      return `About ${dayPart}${hourPart} left`;
    }
    if (totalHours >= 1) {
      const hourPart = totalHours === 1 ? '1 hour' : `${totalHours} hours`;
      const minPart = mins > 0 ? ` ${mins} ${mins === 1 ? 'minute' : 'minutes'}` : '';
      return `About ${hourPart}${minPart} left`;
    }
    if (mins > 0) return `About ${mins} ${mins === 1 ? 'minute' : 'minutes'} left`;
    return 'Less than 1 minute left';
  }
  return paused ? 'Paused' : 'Estimating time left';
}

/** Seconds left for an hh:mm:ss time, or null for anything else. */
export function etaSeconds(raw: unknown): number | null {
  if (typeof raw !== 'string') return null;
  const m = raw.trim().match(/^(\d+):(\d{2}):(\d{2})$/);
  return m ? Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3]) : null;
}

/** "7d 8h", "5h 12m", "<1m": the short form for a stat tile. */
export function etaShort(seconds: number): string {
  const hours = Math.floor(seconds / 3600);
  const mins = Math.floor((seconds % 3600) / 60);
  if (hours >= 48) {
    const days = Math.floor(hours / 24);
    const rem = hours % 24;
    return rem > 0 ? `${days}d ${rem}h` : `${days}d`;
  }
  if (hours >= 1) return mins > 0 ? `${hours}h ${mins}m` : `${hours}h`;
  return mins > 0 ? `${mins}m` : '<1m';
}
