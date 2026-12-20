export type LogLevel = 'FATAL' | 'ERROR' | 'WARN' | 'INFO' | 'DEBUG' | 'TRACE' | 'UNKNOWN';

export type LogEntry = {
  id: number;
  ts?: string;
  /** Calendar day (YYYY-MM-DD) when the header carries a date, else undefined. */
  day?: string;
  timeShort: string;
  level: LogLevel;
  thread?: string;
  logger?: string;
  message: string;
  isChat: boolean;
  stack: string;
  lines: string[];
};

const LEVELS = 'FATAL|ERROR|WARN|INFO|DEBUG|TRACE';

/** NeoForge: [ts] [Thread/LEVEL] [logger/]: message */
const NEOFORGE_LEVEL_RE = new RegExp(
  `^\\[([^\\]]+)\\]\\s+\\[([^/\\]]+)/(${LEVELS})\\]\\s+\\[([^\\]]+)/?\\]:\\s?(.*)$`,
);

/** Vanilla: [HH:mm:ss] [Thread/LEVEL]: message */
const VANILLA_RE = new RegExp(
  `^\\[([^\\]]+)\\]\\s+\\[([^/\\]]+)/(${LEVELS})\\]:\\s?(.*)$`,
);

/** Loose header: any bracketed line containing /LEVEL] that starts a new entry. */
const LOOSE_LEVEL_RE = new RegExp(`/(${LEVELS})\\]`);
const TIME_SHORT_RE = /(\d{1,2}:\d{2}(?::\d{2})?)/;
const CHAT_RE = /^<[^>]+>/;

function asLevel(raw: string): LogLevel {
  const upper = raw.toUpperCase();
  if (
    upper === 'FATAL' ||
    upper === 'ERROR' ||
    upper === 'WARN' ||
    upper === 'INFO' ||
    upper === 'DEBUG' ||
    upper === 'TRACE'
  ) {
    return upper;
  }
  return 'UNKNOWN';
}

function shortTime(ts: string | undefined): string {
  if (!ts || !ts.trim()) return '-';
  const m = TIME_SHORT_RE.exec(ts);
  return m ? m[1]! : ts.trim().slice(0, 8);
}

const MONTHS: Record<string, string> = {
  jan: '01', feb: '02', mar: '03', apr: '04', may: '05', jun: '06',
  jul: '07', aug: '08', sep: '09', oct: '10', nov: '11', dec: '12',
};
const DAY_DMY_RE = /^(\d{1,2})([A-Za-z]{3})(\d{4})/;
const DAY_ISO_RE = /^(\d{4})-(\d{2})-(\d{2})/;

/** `14Dec2026 08:59:23.143` or `2026-12-14 08:59:23` to `2026-12-14`. */
function dayOf(ts: string | undefined): string | undefined {
  if (!ts) return undefined;
  const s = ts.trim();
  const iso = DAY_ISO_RE.exec(s);
  if (iso) return `${iso[1]}-${iso[2]}-${iso[3]}`;
  const dmy = DAY_DMY_RE.exec(s);
  const mm = dmy ? MONTHS[dmy[2]!.toLowerCase()] : undefined;
  return dmy && mm ? `${dmy[3]}-${mm}-${dmy[1]!.padStart(2, '0')}` : undefined;
}

function isChatMessage(level: LogLevel, message: string): boolean {
  return level === 'INFO' && CHAT_RE.test(message.trimStart());
}

type HeaderMatch = {
  level: LogLevel;
  ts?: string;
  thread?: string;
  logger?: string;
  message: string;
};

function matchHeader(line: string): HeaderMatch | null {
  const neo = NEOFORGE_LEVEL_RE.exec(line);
  if (neo) {
    return {
      ts: neo[1],
      thread: neo[2],
      level: asLevel(neo[3]!),
      logger: neo[4]?.replace(/\/$/, '') || neo[4],
      message: neo[5] ?? '',
    };
  }
  const van = VANILLA_RE.exec(line);
  if (van) {
    return {
      ts: van[1],
      thread: van[2],
      level: asLevel(van[3]!),
      message: van[4] ?? '',
    };
  }
  const loose = LOOSE_LEVEL_RE.exec(line);
  if (loose && line.trimStart().startsWith('[')) {
    const level = asLevel(loose[1]!);
    const colon = line.indexOf(']:');
    let message: string;
    if (colon >= 0) {
      message = line.slice(colon + 2).trimStart();
    } else {
      const bracketEnd = line.indexOf(']', loose.index);
      message = bracketEnd >= 0 ? line.slice(bracketEnd + 1).trimStart() : line;
    }
    const tsMatch = /^\[([^\]]+)\]/.exec(line.trimStart());
    const tsCandidate = tsMatch && TIME_SHORT_RE.test(tsMatch[1]!) ? tsMatch[1] : undefined;
    return { level, ts: tsCandidate, message };
  }
  return null;
}

function emptyCounts(): Record<string, number> {
  return {
    all: 0,
    problems: 0,
    FATAL: 0,
    ERROR: 0,
    WARN: 0,
    INFO: 0,
    DEBUG: 0,
    TRACE: 0,
    UNKNOWN: 0,
    chat: 0,
  };
}

/**
 * Parse Minecraft / NeoForge log text into structured entries.
 * Continuation lines (stack traces, wrapped output) attach until the next header.
 */
export function parseMcLog(content: string): {
  entries: LogEntry[];
  lineCount: number;
  threads: string[];
  counts: Record<string, number>;
} {
  const counts = emptyCounts();
  const entries: LogEntry[] = [];
  const threads: string[] = [];
  const seenThreads = new Set<string>();

  if (!content) {
    return { entries, lineCount: 0, threads, counts };
  }

  const rawLines = content.split(/\r?\n/);
  if (rawLines.length > 0 && rawLines[rawLines.length - 1] === '') {
    rawLines.pop();
  }

  type Draft = Omit<LogEntry, 'id' | 'stack'>;
  let current: Draft | null = null;

  const flush = () => {
    if (!current) return;
    const entry: LogEntry = {
      ...current,
      id: entries.length,
      stack: current.lines.length > 1 ? current.lines.slice(1).join('\n') : '',
    };
    entries.push(entry);
    counts.all += 1;
    counts[entry.level] = (counts[entry.level] ?? 0) + 1;
    if (entry.level === 'FATAL' || entry.level === 'ERROR' || entry.level === 'WARN') {
      counts.problems += 1;
    }
    if (entry.isChat) {
      counts.chat += 1;
    }
    if (entry.thread && !seenThreads.has(entry.thread)) {
      seenThreads.add(entry.thread);
      threads.push(entry.thread);
    }
    current = null;
  };

  for (const line of rawLines) {
    const header = matchHeader(line);
    if (header) {
      flush();
      const message = header.message;
      current = {
        ts: header.ts,
        day: dayOf(header.ts),
        timeShort: shortTime(header.ts),
        level: header.level,
        thread: header.thread,
        logger: header.logger,
        message,
        isChat: isChatMessage(header.level, message),
        lines: [line],
      };
      continue;
    }
    if (current) {
      current.lines.push(line);
      continue;
    }
    current = {
      timeShort: '-',
      level: 'UNKNOWN',
      message: line,
      isChat: false,
      lines: [line],
    };
  }
  flush();

  return { entries, lineCount: rawLines.length, threads, counts };
}
