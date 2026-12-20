import type { WireModsLogLines } from '../../api/wire.gen';

/** GET /api/mods/log-lines (beta.5 task 1.2). */
export type ModLogLines = WireModsLogLines;
export type ModLogLine = WireModsLogLines['lines'][number];

const NUM = (n: number): string => n.toLocaleString('en-US');

/**
 * Drops the leading "[Worker-Main-3/ERROR] [net.minecraft.Foo/]:" from a log line, because the Time and Level
 * columns already say it. An optional "[12:00:00]" in front goes too. A line without that shape, or one that
 * would end up empty, comes back as it was.
 */
export function stripLinePrefix(text: string): string {
  const m = /^(?:\[\d{1,2}:\d{2}:\d{2}\]\s*)?\[[^\]/]+\/[A-Z]+\](?:\s*\[[^\]\s]+\/\w*\])?:?\s*/.exec(text);
  if (!m) return text;
  const rest = text.slice(m[0].length);
  return rest.trim() === '' ? text : rest;
}

/** The subtitle: how many lines, and the cut when the server sent fewer than it found. Empty when the log is gone. */
export function modLinesSub(data: Pick<ModLogLines, 'total' | 'truncated' | 'log_missing' | 'lines'>): string {
  if (data.log_missing) return '';
  const count = `${NUM(data.total)} ${data.total === 1 ? 'line' : 'lines'} from this start`;
  if (!data.truncated) return count;
  return `${count} · Showing the first ${NUM(data.lines.length)} of ${NUM(data.total)}`;
}

/** The plain line shown instead of a table when there is nothing to list. */
export function modLinesEmpty(data: Pick<ModLogLines, 'total' | 'log_missing'>): string {
  if (data.log_missing) return "This start's log has been rotated, so the lines are gone.";
  return data.total === 0 ? 'No lines found in this start.' : '';
}

/** Lines whose time, level or text holds the filter, ignoring case. */
export function filterModLines(lines: ModLogLine[], query: string): ModLogLine[] {
  const q = query.trim().toLowerCase();
  if (!q) return lines;
  return lines.filter((l) => `${l.time}\n${l.level}\n${l.text}`.toLowerCase().includes(q));
}

/** The raw full lines, prefix and all, one per line. */
export function modLinesCopy(lines: ModLogLine[]): string {
  return lines.map((l) => l.text).join('\n');
}
