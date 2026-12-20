import type { WireLogsList } from '../../api/wire.gen';
import type { LogEntry, LogLevel } from './parseLog';

export const RAW_LOG_VIEWER_TEXT = 'Viewers cannot see the raw log.';

export type LogLevelFilter = 'all' | 'problems' | 'ERROR' | 'WARN' | 'INFO' | 'chat' | 'DEBUG';
export type LogOrder = 'oldest' | 'newest';
export type LogsColumn = 'time' | 'level' | 'thread';

export type LevelChip = {
  id: LogLevelFilter;
  label: string;
  count: number;
  pressed: boolean;
};

export type LogRowView = {
  id: number;
  ts?: string;
  day?: string;
  timeShort: string;
  level: LogLevel;
  thread: string;
  logger?: string;
  /** "[spark/]: " when the line named a logger, as DeskLogs shows it in front of the message. */
  prefix: string;
  message: string;
  isChat: boolean;
  pre: string;
  hit: string;
  post: string;
  isMatch: boolean;
  isActiveMatch: boolean;
  hasStack: boolean;
  stack: string;
  lines: string[];
  isProblem: boolean;
  isError: boolean;
  /** Every second entry gets a faint stripe. Counted by entry, so a long stack trace stays one stripe. */
  alt: boolean;
};

export type LogsView = {
  headline: string;
  subline: string;
  hasProblems: boolean;
  firstProblemId: number | null;
  levelChips: LevelChip[];
  threadOpts: Array<{ value: string; label: string }>;
  rows: LogRowView[];
  totalCount: number;
  shownCount: number;
  badPattern: boolean;
  matchIds: number[];
  activeMatchIndex: number;
  activeMatchId: number | null;
  matchText: string;
  truncationText: string | null;
  hasFilters: boolean;
};

export type BuildLogsViewInput = {
  entries: LogEntry[];
  level: LogLevelFilter;
  thread: string;
  query: string;
  regex: boolean;
  order: LogOrder;
  file: string | null;
  truncated?: boolean;
  notice?: string;
  matchIndex: number;
};

const LEVEL_DEFS: ReadonlyArray<{
  id: LogLevelFilter;
  label: string;
  test: (e: LogEntry) => boolean;
}> = [
  { id: 'all', label: 'All', test: () => true },
  { id: 'problems', label: 'Problems', test: isProblemEntry },
  { id: 'ERROR', label: 'Errors', test: isErrorEntry },
  { id: 'WARN', label: 'Warnings', test: (e) => e.level === 'WARN' },
  { id: 'INFO', label: 'Info', test: (e) => e.level === 'INFO' && !e.isChat },
  { id: 'chat', label: 'Chat', test: (e) => e.isChat },
  { id: 'DEBUG', label: 'Debug', test: (e) => e.level === 'DEBUG' },
];

const CANT_KEEP_UP_RE = /^can['\u2019]t keep up/i;
const HH_MM_RE = /(\d{1,2}:\d{2})/;

function isErrorEntry(e: LogEntry): boolean {
  return e.level === 'ERROR' || e.level === 'FATAL';
}

function isProblemEntry(e: LogEntry): boolean {
  return isErrorEntry(e) || e.level === 'WARN';
}

/** True only when the signed-in role may read raw log contents and a file is chosen. */
export function shouldFetchRawLog(role: string | undefined, file: string | null): boolean {
  return (role === 'owner' || role === 'admin') && Boolean(file);
}

/** Pick preferred file if listed, else latest.log, else the newest file by mtime. */
export function pickDefaultLogFile(files: WireLogsList['files'], preferred?: string | null): string | null {
  if (!files.length) return null;
  if (preferred && files.some((f) => f.name === preferred)) return preferred;
  if (files.some((f) => f.name === 'latest.log')) return 'latest.log';
  let best = files[0]!;
  for (const f of files) {
    if (f.mtime > best.mtime) best = f;
  }
  return best.name;
}

function sinceLabel(entries: LogEntry[]): string | null {
  for (const e of entries) {
    if (e.timeShort && e.timeShort !== '-') {
      const m = HH_MM_RE.exec(e.timeShort);
      return m ? m[1]! : e.timeShort;
    }
  }
  return null;
}

/** "298 errors and 222 warnings in latest.log, from 22:58 on." The time is the first line of the file, not the server start. */
function buildHeadline(entries: LogEntry[], errors: number, warnings: number, file: string | null): string {
  if (errors === 0 && warnings === 0) return 'No errors or warnings';
  const parts: string[] = [];
  if (errors > 0) parts.push(`${errors} ${errors === 1 ? 'error' : 'errors'}`);
  if (warnings > 0) parts.push(`${warnings} ${warnings === 1 ? 'warning' : 'warnings'}`);
  const since = sinceLabel(entries);
  const where = file ? ` in ${file}` : '';
  return since ? `${parts.join(' and ')}${where}, from ${since} on.` : `${parts.join(' and ')}${where}.`;
}

function buildSubline(
  entries: LogEntry[],
  errors: number,
  warnings: number,
  lagCount: number,
  file: string | null,
): string {
  if (lagCount > 0) {
    // Board DeskLogs subline: curly quotes, then the pointer to Issues (Issues tracks lag from live data).
    return `${lagCount} of the warnings ${lagCount === 1 ? 'is' : 'are'} “Can’t keep up”, the server falling behind. The Issues page tracks that lag.`;
  }
  if (errors > 0 || warnings > 0) {
    return `Showing ${entries.length} parsed ${entries.length === 1 ? 'entry' : 'entries'} from ${file ?? 'the log'}.`;
  }
  if (entries.length > 0) {
    return `All ${entries.length} ${entries.length === 1 ? 'entry' : 'entries'} from ${file ?? 'the log'} look routine.`;
  }
  return 'Select a log file or wait for the next check.';
}

/** Board DeskLogs search placeholder, shown whether or not Pattern is on. */
export const SEARCH_PLACEHOLDER = 'Search, or a pattern like behind|overloaded';

/** Move the active match by delta and wrap at both ends. */
export function stepMatchIndex(current: number, delta: number, len: number): number {
  if (len <= 0) return 0;
  return (((current + delta) % len) + len) % len;
}

/** Local HH:MM of the moment the log was last read (browser clock, as shown in the board). */
export function readAtLabel(ms: number): string {
  const d = new Date(ms);
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}

export function emptyLogText(o: {
  hasFilters: boolean;
  noFiles: boolean;
  file: string | null;
  readAt: string | null;
}): string {
  if (o.hasFilters) return 'No lines match these filters.';
  if (o.noFiles) return 'No log files are available.';
  const name = o.file ?? 'latest.log';
  return o.readAt ? `${name} had no lines when it was read at ${o.readAt}.` : `${name} had no lines when it was read.`;
}

type HitSpan = { at: number; len: number };

function compileSearch(query: string, regex: boolean): {
  active: boolean;
  badPattern: boolean;
  findHit: (text: string) => HitSpan | null;
} {
  if (!query.trim()) {
    return { active: false, badPattern: false, findHit: () => null };
  }
  if (regex) {
    try {
      const re = new RegExp(query, 'i');
      return {
        active: true,
        badPattern: false,
        findHit: (text: string) => {
          const m = re.exec(text);
          return m && m[0].length > 0 ? { at: m.index, len: m[0].length } : null;
        },
      };
    } catch {
      return { active: false, badPattern: true, findHit: () => null };
    }
  }
  const needle = query.toLowerCase();
  return {
    active: true,
    badPattern: false,
    findHit: (text: string) => {
      const at = text.toLowerCase().indexOf(needle);
      return at >= 0 ? { at, len: query.length } : null;
    },
  };
}

/** Build the Logs page view model from parsed entries and UI filter state. */
export function buildLogsView(input: BuildLogsViewInput): LogsView {
  const { entries, level, thread, query, regex, order, file, truncated, notice, matchIndex } = input;

  const errors = entries.filter(isErrorEntry).length;
  const warnings = entries.filter((e) => e.level === 'WARN').length;
  const lagCount = entries.filter((e) => CANT_KEEP_UP_RE.test(e.message)).length;
  const firstProblem = entries.find(isProblemEntry);

  const uniqueThreads: string[] = [];
  const seenThreads = new Set<string>();
  for (const e of entries) {
    if (e.thread && !seenThreads.has(e.thread)) {
      seenThreads.add(e.thread);
      uniqueThreads.push(e.thread);
    }
  }
  const activeThread = thread === 'all' || seenThreads.has(thread) ? thread : 'all';
  const threadOpts = [
    { value: 'all', label: 'All threads' },
    ...uniqueThreads.map((t) => ({ value: t, label: t })),
  ];

  const activeLevelDef = LEVEL_DEFS.find((d) => d.id === level) ?? LEVEL_DEFS[0]!;
  // Chat and Debug only show when there is something in them (or one of them is the pressed filter).
  const levelChips: LevelChip[] = LEVEL_DEFS.map((d) => ({
    id: d.id,
    label: d.label,
    count: entries.filter(d.test).length,
    pressed: activeLevelDef.id === d.id,
  })).filter((c) => c.count > 0 || c.pressed || (c.id !== 'chat' && c.id !== 'DEBUG'));

  const filtered = entries.filter(
    (e) => activeLevelDef.test(e) && (activeThread === 'all' || e.thread === activeThread),
  );
  const ordered = order === 'newest' ? filtered.slice().reverse() : filtered;

  const { active: searchActive, badPattern, findHit } = compileSearch(query, regex);
  const matchIds: number[] = [];

  const rowsDraft = ordered.map((e, index) => {
    const msgHit = findHit(e.message);
    const stackHit = !msgHit && e.stack ? findHit(e.stack) !== null : false;
    const isMatch = msgHit !== null || stackHit;
    if (isMatch) matchIds.push(e.id);
    const pre = msgHit ? e.message.slice(0, msgHit.at) : e.message;
    const hit = msgHit ? e.message.slice(msgHit.at, msgHit.at + msgHit.len) : '';
    const post = msgHit ? e.message.slice(msgHit.at + msgHit.len) : '';
    return {
      id: e.id,
      ts: e.ts,
      day: e.day,
      timeShort: e.timeShort,
      level: e.level,
      thread: e.thread ?? '-',
      logger: e.logger,
      prefix: e.logger ? `[${e.logger}/]: ` : '',
      message: e.message,
      isChat: e.isChat,
      pre,
      hit,
      post,
      isMatch,
      hasStack: Boolean(e.stack),
      stack: e.stack,
      lines: e.lines,
      isProblem: isProblemEntry(e),
      isError: isErrorEntry(e),
      alt: index % 2 === 1,
    };
  });

  const activeMatchIndex = matchIds.length
    ? ((matchIndex % matchIds.length) + matchIds.length) % matchIds.length
    : 0;
  const activeMatchId = matchIds.length ? matchIds[activeMatchIndex]! : null;

  const rows: LogRowView[] = rowsDraft.map((r) => ({
    ...r,
    isActiveMatch: r.id === activeMatchId,
  }));

  let matchText = '';
  if (searchActive && !badPattern) {
    matchText = matchIds.length ? `${activeMatchIndex + 1} of ${matchIds.length}` : 'No matches';
  }

  const truncationText =
    truncated === true ? (notice?.trim() || 'This log was trimmed to fit the view.') : null;

  return {
    headline: buildHeadline(entries, errors, warnings, file),
    subline: buildSubline(entries, errors, warnings, lagCount, file),
    hasProblems: Boolean(firstProblem),
    firstProblemId: firstProblem ? firstProblem.id : null,
    levelChips,
    threadOpts,
    rows,
    totalCount: entries.length,
    shownCount: rows.length,
    badPattern,
    matchIds,
    activeMatchIndex,
    activeMatchId,
    matchText,
    truncationText,
    hasFilters: activeLevelDef.id !== 'all' || activeThread !== 'all' || Boolean(query.trim()),
  };
}

/** Join visible log rows back into newline-separated raw text for copy or download. */
export function formatLinesForExport(rows: ReadonlyArray<{ lines: string[] }>): string {
  return rows.map((r) => r.lines.join('\n')).join('\n');
}
