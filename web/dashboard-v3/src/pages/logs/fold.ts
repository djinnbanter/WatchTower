import type { LogLevel } from './parseLog';
import type { LogRowView, LogOrder } from './view';

/** "336 entries (500 lines)": entries the page parsed, then the line count the server sent. */
export function entriesLabel(entries: number, lines: number): string {
  const e = `${entries} ${entries === 1 ? 'entry' : 'entries'}`;
  const l = `${lines} ${lines === 1 ? 'line' : 'lines'}`;
  return `${e} (${l})`;
}

/** `com.railwayteam.railways.Railways` becomes `Railways`. A `/SCAN` marker stays. */
export function shortLoggerName(logger: string | undefined): string {
  if (!logger) return '';
  const trimmed = logger.replace(/[./]+$/, '');
  const at = trimmed.lastIndexOf('.');
  const slash = trimmed.indexOf('/');
  const dotted = slash >= 0 ? trimmed.slice(0, slash) : trimmed;
  const lastDot = dotted.lastIndexOf('.');
  if (slash >= 0 && lastDot >= 0) return trimmed.slice(lastDot + 1);
  return at >= 0 ? trimmed.slice(at + 1) : trimmed;
}

const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const MONTH_NAMES = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** `2026-12-13` becomes `Sun 13 Dec`. */
export function dayLabel(day: string): string {
  const [y, m, d] = day.split('-').map(Number);
  if (!y || !m || !d) return day;
  const wd = WEEKDAYS[new Date(Date.UTC(y, m - 1, d)).getUTCDay()]!;
  return `${wd} ${d} ${MONTH_NAMES[m - 1]!}`;
}

const START_RE = /^Starting minecraft server version\b/i;
const STOP_RE = /^Stopping (?:the )?server$/i;

export function serverMarker(message: string): 'start' | 'stop' | null {
  if (START_RE.test(message)) return 'start';
  if (STOP_RE.test(message.trim())) return 'stop';
  return null;
}

/** Warn and error get a tag in the gutter; plain INFO stays blank. */
export function levelTag(level: LogLevel): string {
  return level === 'INFO' || level === 'UNKNOWN' ? '' : level;
}

const CHATTY_LOGGER_RE =
  /ModDiscoverer|ModLoader|ModFileParser|LoadingModList|FeatureFlags|Bootstrap|ModelBakery|ResourceManager|RegistryManager|Sable|AdvancementList|ServerLifecycleHooks/i;
const STARTUP_THREAD_RE = /^(?:main|modloading-|Worker-Main|Datafixer|Render)/i;

/** INFO from startup and housekeeping loggers. Chat and anything above INFO is never chatty. */
export function isChattyInfo(r: {
  level: LogLevel;
  isChat: boolean;
  logger?: string;
  thread?: string;
}): boolean {
  if (r.level !== 'INFO' || r.isChat) return false;
  if (r.logger && CHATTY_LOGGER_RE.test(r.logger)) return true;
  return Boolean(r.thread && STARTUP_THREAD_RE.test(r.thread));
}

export type DisplayItem =
  | { kind: 'divider'; key: string; tone: 'day' | 'start' | 'stop'; label: string }
  | {
      kind: 'row';
      key: string;
      row: LogRowView;
      count: number;
      /** HH:MM:SS of every line folded into this row, oldest first. */
      times: string[];
      /** Every line folded into this row, oldest first (the first one is `row`). */
      members: LogRowView[];
    };

/**
 * Exact repeats only (maintainer, 15 Dec 2026): same level, logger and message. Time and thread never count,
 * so the same line from two threads folds. Similar-shaped lines do not: "Loading mod A" and "Loading mod B" stay apart.
 */
function foldKey(r: LogRowView): string {
  return `${r.level}\u0000${r.logger ?? ''}\u0000${r.message}\u0000${r.stack}`;
}

/** Label for a folded row: "×4". */
export function foldCountLabel(count: number): string {
  return `×${count}`;
}

/**
 * Turn view rows into what the page draws: dividers for a new day and for server start/stop, and
 * runs of exact repeats folded into one row with a count. Rows keep the order they came in;
 * dividers always sit on the older side of the line that caused them.
 */
export function buildDisplayItems(
  rows: readonly LogRowView[],
  opts: { fold: boolean; order: LogOrder },
): DisplayItem[] {
  const chrono = opts.order === 'newest' ? rows.slice().reverse() : rows;
  const out: DisplayItem[] = [];
  let lastDay: string | undefined;
  let prev: Extract<DisplayItem, { kind: 'row' }> | null = null;
  let prevKey = '';

  for (const row of chrono) {
    if (row.day && row.day !== lastDay) {
      out.push({ kind: 'divider', key: `day-${row.id}`, tone: 'day', label: dayLabel(row.day) });
      lastDay = row.day;
      prev = null;
    }
    const marker = serverMarker(row.message);
    if (marker) {
      out.push({
        kind: 'divider',
        key: `${marker}-${row.id}`,
        tone: marker,
        label: marker === 'start' ? 'Server starting' : 'Server stopping',
      });
      prev = null;
    }
    const key = foldKey(row);
    if (opts.fold && prev && key === prevKey) {
      prev.count += 1;
      prev.times.push(row.timeShort);
      prev.members.push(row);
      continue;
    }
    const item: Extract<DisplayItem, { kind: 'row' }> = {
      kind: 'row',
      key: `row-${row.id}`,
      row,
      count: 1,
      times: [row.timeShort],
      members: [row],
    };
    out.push(item);
    prev = item;
    prevKey = key;
  }
  return opts.order === 'newest' ? out.reverse() : out;
}

/** Keys of the rows that are errors, in the order they are drawn. */
export function errorItemKeys(items: readonly DisplayItem[]): string[] {
  const keys: string[] = [];
  for (const it of items) if (it.kind === 'row' && it.row.isError) keys.push(it.key);
  return keys;
}

/** Move from the current error (null before the first press) and wrap at both ends. */
export function stepErrorIndex(current: number | null, delta: number, len: number): number {
  if (len <= 0) return 0;
  if (current === null) return delta >= 0 ? 0 : len - 1;
  return (((current + delta) % len) + len) % len;
}

// Stack traces

export type StackLineKind = 'head' | 'mod' | 'frame' | 'other';

export type StackShown = { index: number; text: string; kind: StackLineKind };

export type StackFold = {
  total: number;
  /** The lines shown while folded: the exception line, then the first mod frame (or first frame). */
  shown: StackShown[];
  hidden: number;
  foldable: boolean;
  /** Mod name for the first mod frame, when one was found. */
  mod?: string;
  showAllLabel: string;
};

const FRAME_RE = /^\s*at\s+(?:([A-Za-z0-9_-]+)\/([^@/\s]+)@[^/\s]+\/)?([^\s(]+)\(/;
const JAR_RE = /~\[([^\]!%]+?)\.jar/;
const LOADER_MODULES = new Set(['minecraft', 'neoforge', 'forge', 'fml_loader', 'fml_earlydisplay', 'neoforge_mixin']);
const NOT_MOD_PREFIX =
  /^(?:java|javax|jdk|sun|net\.minecraft|net\.neoforged|net\.minecraftforge|cpw\.mods|com\.mojang|org\.spongepowered|io\.netty|it\.unimi|com\.google|org\.apache|org\.objectweb|org\.lwjgl|oshi|joptsimple|com\.sun)\./;

function jarModName(stem: string): string {
  const cut = stem.replace(/[-_+](?:mc|neoforge|forge|fabric)?\d.*$/i, '');
  return cut || stem;
}

/** The mod a frame belongs to, or null when it is vanilla, the loader or the JDK. */
export function frameMod(line: string): string | null {
  const m = FRAME_RE.exec(line);
  if (!m) return null;
  const module = m[2];
  const cls = m[3]!;
  if (module) {
    if (LOADER_MODULES.has(module) || module.startsWith('java.')) return null;
    if (m[1] === 'TRANSFORMER') return module;
  }
  if (NOT_MOD_PREFIX.test(cls)) return null;
  const jar = JAR_RE.exec(line);
  if (jar && !/^\?/.test(jar[1]!)) return jarModName(jar[1]!);
  const parts = cls.split('.');
  return parts.length >= 3 ? parts[2]! : (parts[0] ?? null);
}

/**
 * Fold a stack trace to its first line plus the first mod frame. `stackLines` is the entry's lines
 * without its header. `nameFor` maps a mod id to a display name when the caller has one.
 */
export function foldStack(stackLines: readonly string[], nameFor?: (modId: string) => string): StackFold {
  const total = stackLines.length;
  const shown: StackShown[] = [];
  let mod: string | undefined;
  if (total > 0) shown.push({ index: 0, text: stackLines[0]!, kind: 'head' });
  let firstFrame = -1;
  let modIdx = -1;
  for (let i = 1; i < total; i++) {
    const line = stackLines[i]!;
    if (!FRAME_RE.test(line)) continue;
    if (firstFrame < 0) firstFrame = i;
    const id = frameMod(line);
    if (id) {
      modIdx = i;
      mod = nameFor ? nameFor(id) : id;
      break;
    }
  }
  const pick = modIdx >= 0 ? modIdx : firstFrame;
  if (pick >= 1) {
    shown.push({ index: pick, text: stackLines[pick]!, kind: modIdx >= 0 ? 'mod' : 'frame' });
  }
  const hidden = Math.max(0, total - shown.length);
  return {
    total,
    shown,
    hidden,
    foldable: hidden > 1,
    mod,
    showAllLabel: `Show all ${total} lines`,
  };
}

/** Kind for each line when the full trace is open, so mod frames stay bright and the rest dim. */
export function stackLineKind(line: string, index: number): StackLineKind {
  if (index === 0) return 'head';
  if (!FRAME_RE.test(line)) return 'other';
  return frameMod(line) ? 'mod' : 'frame';
}
