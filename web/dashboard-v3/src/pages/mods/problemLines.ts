import type { WireModsLogLines } from '../../api/wire.gen';
import { OWN_ITEMS, asModId, pointStatus, type PointRow } from './problemDetail';
import type { ProblemCard } from './problemsView';

/**
 * The popup behind one row of the "Recipes point at" table: every recipe of the problem mod that points at one mod.
 * Lines come from GET /api/mods/log-lines?mod=<problem mod>&points_at=<namespace>.
 */

/** The log-lines answer; `points_at`, `file` and `missing` are absent from older servers. */
export type PointLinesAnswer = WireModsLogLines;

export type PointLine = {
  key: string;
  file: string;
  missing: string;
  /** The raw log line, shown when the server did not parse file and missing. */
  text: string;
};

export type PointLinesView = {
  /** True when every line has a file or a missing item: the table shows Recipe file | Missing item. */
  parsed: boolean;
  lines: PointLine[];
  /** One plain line under the filter: how many, or why there are none. */
  note: string;
  /** Set when the server ignored points_at, so the lines are every line of the problem mod. */
  unsorted: string;
};

export function pointLinesQuery(card: Pick<ProblemCard, 'modId'>, row: Pick<PointRow, 'modId'>): Record<string, string> {
  return { mod: card.modId, points_at: row.modId };
}

/**
 * True when the row can open its popup: the user may read log lines (owner or admin; the route is admin only)
 * and both ids pass the server's mod id check. Rows built from a display name alone stay plain text.
 */
export function canOpenPointRow(
  card: Pick<ProblemCard, 'modId'>,
  row: Pick<PointRow, 'modId'>,
  canReadLines: boolean,
): boolean {
  return canReadLines && asModId(card.modId) !== '' && row.modId !== '';
}

/** "Create: Steam 'n' Rails → Oh The Biomes You'll Go". The mod's own items keep the mod's name. */
export function pointLinesTitle(card: Pick<ProblemCard, 'displayName'>, row: Pick<PointRow, 'name' | 'self'>): string {
  return `${card.displayName} → ${row.self || row.name === OWN_ITEMS ? card.displayName : row.name}`;
}

/**
 * "1,008 recipes in the current log · Not installed, safe". The count is the server's total for the current log,
 * which can be smaller than the table's count; just the status until the answer is in.
 */
export function pointLinesSub(row: Pick<PointRow, 'installed'>, total?: number): string {
  const status = pointStatus(row.installed).text;
  if (total === undefined) return status;
  const n = total === 1 ? '1 recipe' : `${total.toLocaleString('en-US')} recipes`;
  return `${n} in the current log · ${status}`;
}

/** Why the table's count is bigger than the popup's: it also counts older logs. Empty when they agree. */
export function olderLogsNote(row: Pick<PointRow, 'lines'>, total: number): string {
  const more = row.lines - total;
  if (more <= 0) return '';
  const n = more === 1 ? '1 line' : `${more.toLocaleString('en-US')} lines`;
  return `The table also counts ${n} from older logs, which are no longer kept in full.`;
}

export function readPointLines(data: PointLinesAnswer, modName: string): PointLinesView {
  const lines: PointLine[] = data.lines.map((l, i) => ({
    key: `${i}`,
    file: l.file?.trim() ?? '',
    missing: l.missing?.trim() ?? '',
    text: l.text,
  }));
  const parsed = lines.length > 0 && lines.every((l) => l.file || l.missing);
  let note: string;
  if (data.log_missing) note = "This start's log has been rotated, so the lines are gone.";
  else if (data.total === 0) note = 'No lines found in this start.';
  else if (data.truncated) {
    note = `Showing the first ${data.lines.length.toLocaleString('en-US')} of ${data.total.toLocaleString('en-US')}.`;
  } else note = data.total === 1 ? '1 line.' : `${data.total.toLocaleString('en-US')} lines.`;
  const unsorted = data.points_at
    ? ''
    : `This server does not sort the lines by mod, so these are all the lines ${modName} wrote.`;
  return { parsed, lines, note, unsorted };
}

/** Lines whose file, missing item or text holds the filter, ignoring case. */
export function filterPointLines(lines: PointLine[], query: string): PointLine[] {
  const q = query.trim().toLowerCase();
  if (!q) return lines;
  return lines.filter((l) => `${l.file}\n${l.missing}\n${l.text}`.toLowerCase().includes(q));
}

/** Tab-separated `file<TAB>missing`, one per line; the raw text where the server did not parse the line. */
export function pointLinesCopy(lines: PointLine[]): string {
  return lines.map((l) => (l.file || l.missing ? `${l.file}\t${l.missing}` : l.text)).join('\n');
}
