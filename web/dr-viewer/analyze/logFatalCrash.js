/**
 * Port of LogFatalCrash.java. Builds a crash row from latest.log when the server stopped during boot and wrote
 * no crash report. The fatal lines are the rulebook list list.log.fatal_lines; this file holds no pattern.
 * Each item is 'regex <pattern>': case-insensitive, found anywhere in the line, 200 characters at most. An item
 * 'mod=<pattern>' is not a fatal line: it finds the mod a fatal line names (case-insensitive, the mod id in the first
 * group that matched). A bad item is skipped with one warning. Without a usable list the check is off.
 */

import { redactSession, redactLine } from './redactLine.js';
import { installedFromLog } from './logModList.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';
import { isWrapper } from './modResolver.js';
import { newKnownScan } from './logKnownIssues.js';
import { MAX_LINES, blocks, errorKey, hostHead, owners, plainHead, reportLines, stackEnds, suppressedOwner, threadOfLine, thrownByMixin, thrownOwner } from './crashStack.js';
import { bulletMods, setBullets } from './loadBullets.js';
import { extractWatchdogMs, isServerFatalThread, normalizeLogLine, unwrapWrapperPrefixes } from './crashScanner.js';

export const FATAL_LIST = 'list.log.fatal_lines';
const MAX_PATTERN = 200;
const MAX_EXCERPT_LINES = 200;
const MAX_LINE = 2000;
const MAX_FIELD = 200;

const LOG_PREFIX_RE = /^\[[^\]]*\]\s*\[[^\]]*\]\s*(?:\[[^\]]*\]\s*)?:\s*/;
const LOG_TIME_RE = /^\[(\d{1,2}\w{3}\d{4} \d{2}:\d{2}:\d{2}(?:\.\d+)?)\]/;
const DONE_RE = /Done \(([\d.]+)s\)!/i;

let matchers = [];
let stopMatchers = [];
let savedMatchers = [];
let aliveMatchers = [];
let exceptionLevels = new Set(['ERROR', 'FATAL']);
let exceptionScan = Infinity;
// The level word of a log line: the text after the slash in the thread bracket, as in [main/ERROR].
const LEVEL_RE = /^\[[^\]]*\]\s*\[[^\]/]*\/([A-Za-z]+)\]/;
// Same, and a level bracket that opens the line, as in [mixin/WARN].
const LINE_LEVEL_RE = /^(?:\[[^\]]*\]\s*)??\[[^\]/]*\/(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)\]/i;
const CLIENT_THREAD_RE = /\[(?:Render thread|Client thread)\//;
const WATCHDOG_TICK_LOG_RE = /\[(?:[^\]]*\/)?ServerWatchdog(?:\/[^\]]*)?\]:[^\n]*\bA single server tick took \d+(?:\.\d+)? seconds/i;
const STOPPING_SERVER_RE = /Stopping server/i;
const PREPARE_CRASH_UUID = 'Preparing crash report with UUID';
const SAVED_CRASH_REPORT = 'This crash report has been saved to:';
const SYNTHETIC_ANNOUNCE = { announce: true, needsException: true, unowned: false, announced: false };
let modNameMatchers = [];
const warned = new Set();

function warnItem(item, why) {
  const key = String(item);
  if (warned.has(key)) return;
  warned.add(key);
  console.warn(`${FATAL_LIST}: '${key.length > 60 ? key.slice(0, 60) + '...' : key}' ${why}, so it is skipped.`);
}

// An exception class name: a dotted token ending in Exception or Error, then a colon or the end of the line.
const THROWN_CLASS_RE = /^(?:[A-Za-z_$][\w$]{0,99}\.){1,20}[A-Za-z_$][\w$]{0,99}(?=:|\s*$)/;
const STACK_LINE_RE = /^\s+at \S/;
const EXCEPTION_LINE_RE = /(?:^|[\s(])(?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*(?:Exception|Error)(?=:|\s*$)/;

// A 'mod=<pattern>' item: case-insensitive, 200 characters at most, with a group for the mod id.
function parseModItem(item) {
  const text = String(item).slice('mod='.length);
  if (!text) { warnItem(item, "needs 'mod=<pattern>'"); return null; }
  if (text.length > MAX_PATTERN) { warnItem(item, `has a pattern over ${MAX_PATTERN} characters`); return null; }
  let re;
  try {
    re = new RegExp(text, 'i');
  } catch {
    warnItem(item, 'is not a valid pattern');
    return null;
  }
  if (new RegExp(`${re.source}|`, 'i').exec('').length < 2) { warnItem(item, 'has no group for the mod id'); return null; }
  return re;
}

// A 'bullet=<pattern>' (with a group for the mod id) or 'weak=<pattern>' (no group) item.
function parseKeyedItem(item, key, needsGroup) {
  const text = String(item).slice(key.length);
  if (!text || text.length > MAX_PATTERN) { warnItem(item, `needs '${key}<pattern>' of 1 to ${MAX_PATTERN} characters`); return null; }
  let re;
  try {
    re = new RegExp(text, 'i');
  } catch {
    warnItem(item, 'is not a valid pattern');
    return null;
  }
  if (needsGroup && new RegExp(`${re.source}|`, 'i').exec('').length < 2) { warnItem(item, 'has no group for the mod id'); return null; }
  return re;
}

function keyedFrom(items, key, needsGroup) {
  return items.filter((x) => String(x).startsWith(key)).map((x) => parseKeyedItem(x, key, needsGroup)).filter(Boolean);
}

// exception-level=<LEVEL> and exception-scan=<N> settings. A list without them keeps the built-in ones.
function readSettings(items) {
  const levels = new Set();
  let scan = 0;
  for (const item of items) {
    const s = String(item);
    if (s.startsWith('exception-level=')) {
      const w = s.slice('exception-level='.length);
      if (/^[A-Za-z]+$/.test(w)) levels.add(w.toUpperCase()); else warnItem(item, 'needs one level word');
    } else if (s.startsWith('exception-scan=')) {
      const n = s.slice('exception-scan='.length);
      if (/^[0-9]{1,6}$/.test(n) && Number(n) > 0) scan = Number(n); else warnItem(item, 'needs a whole number above 0');
    }
  }
  return { levels, scan };
}

function parseItems(items) {
  const out = [];
  for (const item of items) {
    if (/^(mod=|bullet=|weak=|exception-)/.test(String(item))) continue;
    let s = String(item);
    // stopped: the line of a server that stops on an exception after it was running.
    const stopped = s.startsWith('stopped ');
    if (stopped) s = s.slice('stopped '.length);
    const saved = s.startsWith('saved ');
    if (saved) s = s.slice('saved '.length);
    const alive = s.startsWith('alive ');
    if (alive) s = s.slice('alive '.length);
    // unowned: the line stops the boot and proves no mod.
    const unowned = s.startsWith('unowned ');
    if (unowned) s = s.slice('unowned '.length);
    // announced: the line is fatal only when a crash report announcement is below it.
    const announced = s.startsWith('announced ');
    if (announced) s = s.slice('announced '.length);
    // The id announce marks the crash-report announcement line.
    const announce = s.startsWith('announce ');
    if (announce) s = s.slice('announce '.length);
    // needs-exception: the line is fatal only when an exception class line is above it in this boot.
    const needsException = announce && s.startsWith('needs-exception ');
    if (needsException) s = s.slice('needs-exception '.length);
    const cut = s.indexOf(' ');
    const kind = cut < 0 ? s : s.slice(0, cut);
    const text = cut < 0 ? '' : s.slice(cut + 1);
    if (!text) { warnItem(item, "needs 'regex <pattern>'"); continue; }
    if (kind !== 'regex') { warnItem(item, "does not start with 'regex'"); continue; }
    if (text.length > MAX_PATTERN) { warnItem(item, `has a pattern over ${MAX_PATTERN} characters`); continue; }
    try {
      const re = new RegExp(text, 'i');
      re.stopped = stopped;
      re.saved = saved;
      re.alive = alive;
      re.unowned = unowned;
      re.announced = announced;
      re.announce = announce;
      re.needsException = needsException;
      out.push(re);
    } catch {
      warnItem(item, 'is not a valid pattern');
    }
  }
  return out;
}

// The built-in mod= items. A list with none of its own keeps these, as the Java twin does, so a named mod is still found.
let builtinModNameMatchers = [];
let builtinBullets = [];
let builtinWeak = [];
let builtinSettings = { levels: new Set(['ERROR', 'FATAL']), scan: 0 };
try {
  const builtin = await loadBuiltinBundle();
  const items = builtin && builtin.lists && Array.isArray(builtin.lists[FATAL_LIST]) ? builtin.lists[FATAL_LIST] : [];
  builtinSettings = readSettings(items);
  builtinModNameMatchers = items.filter((x) => String(x).startsWith('mod=')).map(parseModItem).filter(Boolean);
  builtinBullets = keyedFrom(items, 'bullet=', true);
  builtinWeak = keyedFrom(items, 'weak=', false);
} catch {
  // No bundle next to the page: a list without mod= items names no mod.
}

/** Point the check at a bundle's lists block. Nothing usable turns the check off. */
export function useFatalLines(lists) {
  const items = lists && Array.isArray(lists[FATAL_LIST]) ? lists[FATAL_LIST] : null;
  const all = items ? parseItems(items) : [];
  matchers = all.filter((re) => !re.stopped && !re.saved && !re.alive);
  savedMatchers = all.filter((re) => re.saved);
  aliveMatchers = all.filter((re) => re.alive);
  stopMatchers = all.filter((re) => re.stopped);
  modNameMatchers = items
    ? items.filter((x) => String(x).startsWith('mod=')).map(parseModItem).filter(Boolean)
    : [];
  if (!modNameMatchers.length) modNameMatchers = builtinModNameMatchers;
  const bullet = items ? keyedFrom(items, 'bullet=', true) : [];
  const weak = items ? keyedFrom(items, 'weak=', false) : [];
  if (bullet.length || weak.length) setBullets(bullet, weak);
  else setBullets(builtinBullets, builtinWeak);
  const set = items ? readSettings(items) : { levels: new Set(), scan: 0 };
  exceptionLevels = set.levels.size ? set.levels : builtinSettings.levels;
  exceptionScan = set.scan || builtinSettings.scan || Infinity;
}

const TRANSFORMER_FRAME_RE = /TRANSFORMER\/([a-z][\w-]*)@[^/\s]+\/([^\s(]*)/gi;

/** The ids that have a TRANSFORMER/id@version frame anywhere in the boot window. */
function loadedIds(lines) {
  const out = new Set();
  for (const line of lines) {
    const text = String(line ?? '').slice(0, MAX_LINE);
    for (const m of text.matchAll(TRANSFORMER_FRAME_RE)) out.add(m[1].toLowerCase());
  }
  return out;
}

// belowFatal of a line of an open entry. The lines under the opening line all have one answer, kept once.
function below(lines, index, open) {
  if (!open.lines.length) return belowFatal(lines, index);
  open.below ??= belowFatal(lines, index);
  return open.below;
}

/**
 * The parts of the fatal block that may name a mod by their frames: the entry of the first fatal line, then each later
 * entry that holds a fatal line of its own or a whole crash report. An entry of another kind (a WARN about a skin, an
 * INFO line) says nothing about the failure. Lines of other threads in a thread dump are left out. Null when such an entry
 * goes on after the last line that is read: the cause may be below, so no frame names a mod. Twin of the Java one.
 */
function fatalEntries(lines, from, to) {
  const { open, used } = readEntries(lines, from, to);
  if (open && open.use && to < lines.length && !LINE_LEVEL_RE.test(String(lines[to] ?? '').slice(0, MAX_LINE))) return null;
  return used;
}

function readEntries(lines, from, to) {
  const out = [];
  let open = null;
  let other = false;
  for (let i = from; i < to; i++) {
    const line = String(lines[i] ?? '').slice(0, MAX_LINE);
    const opens = LINE_LEVEL_RE.test(line);
    const bare = line.replace(LOG_PREFIX_RE, '');
    const thread = threadOfLine(bare);
    if (thread != null) other = thread !== 'Server thread';
    else if (opens) other = false;
    if (opens || !open) {
      open = { lines: [], use: !open, below: null };
      out.push(open);
    }
    if (!open.use && (line.includes('---- Minecraft Crash Report ----') || (ownedItem(lines, i) && !below(lines, i, open)))) open.use = true;
    if (!other) open.lines.push(opens ? bare : line);
  }
  return { open, used: out.filter((e) => e.use).map((e) => e.lines) };
}

/**
 * The lines of a log row's excerpt that are the failure itself: its first entry and each later entry that is fatal. A
 * chat line, a warning or a caught error in between is left out.
 */
export function fatalText(excerpt) {
  return excerpt == null ? null : fatalEntryTexts(excerpt).join('\n');
}

/** The same lines, one text for each entry. */
export function fatalEntryTexts(excerpt) {
  if (excerpt == null) return [];
  const lines = String(excerpt).split('\n');
  return readEntries(lines, 0, lines.length).used.map((e) => e.join('\n'));
}

/** The stack of an entry, from the report's own thrown stack when the entry holds a crash report. */
function entryBlocks(entry) {
  return blocks(entry.some((l) => l.startsWith('Description:')) ? reportLines(entry.join('\n')) : entry);
}

function headlessSeveral(list) {
  for (let i = list.length - 1; i >= 0; i--) {
    const b = list[i];
    const ids = owners(b);
    if (ids.length > 0) return !b.head && ids.length > 1;
  }
  return false;
}

/** The mod the fatal entries prove, or null: the first entry that says anything (crashStack.thrownOwner). */
function modFromStacks(entries, installed) {
  if (!entries) return null;
  for (const entry of entries) {
    const list = entryBlocks(entry);
    const o = thrownOwner(list, installed, entry.some((l) => threadOfLine(l) != null));
    if (o.id || o.unclear) return headlessSeveral(list) ? null : o.id;
    const hung = suppressedOwner(list, installed);
    if (hung.id || hung.unclear) return hung.id;
  }
  return null;
}

/** A line that only the log of a player's game has: its render thread, or the loader that starts a client. */
const CLIENT_LOG_RE = /^\[[^\]]{1,60}\] \[(?:Render thread\/|main\/INFO\][^\n]{0,100}: ModLauncher running: args \[[^\]\n]{0,1500}?--launchTarget, [a-z_-]*client)/;

/** The stack of the first entry that holds one. */
function firstStack(entries) {
  for (const entry of entries || []) {
    const list = entryBlocks(entry);
    if (list.length && list[0].head) return list;
  }
  return [];
}

function isErrorOrFatal(s) {
  const lvl = LINE_LEVEL_RE.exec(s)?.[1]?.toUpperCase();
  return lvl === 'ERROR' || lvl === 'FATAL';
}

function isCrashReportAnnouncement(s) {
  return s.includes(PREPARE_CRASH_UUID) || matchers.some((re) => re.announce && re.test(s));
}

function isSavedCrashLine(s) {
  return s.includes(SAVED_CRASH_REPORT) || savedMatchers.some((re) => re.test(s));
}

// The first item that matches the line at index. A needs-exception item matches only with an exception above it.
function fatalItem(lines, index) {
  const line = lines[index];
  if (line == null) return null;
  const s = line.length > MAX_LINE ? line.slice(0, MAX_LINE) : line;
  if (CLIENT_THREAD_RE.test(s)) return null;
  const hit = matchers.find((re) => re.test(s) && !(re.needsException && exceptionAbove(lines, index) == null)
    && !(re.announced && lastLines(lines).announced <= index) && !(re.unowned && lastLines(lines).alive > index));
  if (hit) return hit;
  if (matchers.some((re) => re.announce) && isServerFatalThread(s) && isErrorOrFatal(s)
    && s.includes(PREPARE_CRASH_UUID) && exceptionAbove(lines, index) != null) {
    return SYNTHETIC_ANNOUNCE;
  }
  return null;
}

// Where the last announcement and the last line of a living server are, worked out once for each list of lines.
const lastLinesOf = new WeakMap();
function lastLines(lines) {
  let found = lastLinesOf.get(lines);
  if (found && found.of === matchers && found.n === lines.length) return found;
  found = { of: matchers, n: lines.length, announced: -1, alive: -1 };
  for (let i = lines.length - 1; i >= 0 && (found.announced < 0 || found.alive < 0); i--) {
    const s = String(lines[i] ?? '').slice(0, MAX_LINE);
    if (found.announced < 0 && !CLIENT_THREAD_RE.test(s)
      && ((s.includes('FATAL]') && matchers.some((re) => re.announce && re.test(s)))
      || (isServerFatalThread(s) && isErrorOrFatal(s) && s.includes(PREPARE_CRASH_UUID)))) {
      found.announced = i;
    }
    if (found.alive < 0 && aliveMatchers.some((re) => re.test(s))) found.alive = i;
  }
  lastLinesOf.set(lines, found);
  return found;
}

const JAVA_VERSION_RE = /^(?:Caused by: )?(java\.lang\.UnsupportedClassVersionError: .*)$/;

/** The class version error in a record above that names the failed mod, or null. The row of that error is gone, so the crash row says it. */
function javaVersionAbove(lines, first, mod) {
  let own = false;
  for (let i = 0; i < first; i++) {
    const s = String(lines[i] ?? '').slice(0, MAX_LINE);
    if (LINE_LEVEL_RE.test(s)) own = false;
    own ||= failedMods(s).includes(mod);
    const m = own ? JAVA_VERSION_RE.exec(s) : null;
    if (m) return m[1];
  }
  return null;
}

/** The mods a line of the loader says have failed. */
export function failedMods(line) {
  return bulletMods([line], 0, 1);
}

/** True when the line is fatal by its text alone. */
export function fatalByText(line) {
  const s = String(line ?? '').slice(0, MAX_LINE);
  return matchers.some((re) => !re.announce && !re.unowned && !re.announced && re.test(s));
}

/** True when the line is fatal only with an announcement below it. */
export function firstTaskLine(line) {
  const s = String(line ?? '').slice(0, MAX_LINE);
  return matchers.some((re) => re.announced && re.test(s));
}

/**
 * The mod a caught error above proved, when the crash row shows the same error and names none. The entry is the one at from:
 * its own line may hold the exception too.
 */
function provenAbove(lines, first, from, installed) {
  const entry = [String(lines[from] ?? '').replace(LOG_PREFIX_RE, '').replace(/^Exception in thread "[^"]*" /, '')];
  for (let i = from + 1; i < lines.length && entry.length < MAX_LINES && !LINE_LEVEL_RE.test(String(lines[i] ?? '').slice(0, MAX_LINE)); i++) entry.push(String(lines[i] ?? '').slice(0, MAX_LINE));
  const list = blocks(entry);
  if (!list.length) return null;
  const scan = newKnownScan(installed);
  for (let i = 0; i < first; i++) scan.line(lines[i]);
  scan.finish();
  const mods = scan.caught().get(errorKey(list));
  return mods && mods.size === 1 ? [...mods][0] : null;
}

/** The same, when its line may prove a mod. */
function ownedItem(lines, index) {
  const item = fatalItem(lines, index);
  return item && !item.unowned ? item : null;
}

// The nearest line above first, in this boot, that names an exception class, or null.
// The line must belong to an entry of a listed level; a line with no level prefix belongs to the nearest leveled
// line above it. Only exceptionScan lines above are searched.
function levelOf(lines, from) {
  for (let i = from; i >= 0; i--) {
    const line = lines[i];
    if (line == null) continue;
    if (String(line).includes('ModLauncher starting')) return null;
    const m = LEVEL_RE.exec(String(line).slice(0, MAX_LINE));
    if (m) return m[1].toUpperCase();
  }
  return null;
}

// True when the line at index is below a failure: its own level is TRACE, DEBUG, INFO or WARN, or it has no level and
// stands under a TRACE, DEBUG or WARN entry. A bare line under an INFO entry may be a program's own error output, so it
// still counts. A level the list names (exception-level=) is never below a failure.
// bareInfo: a line with no level under an INFO entry is below fatal too.
function belowFatal(lines, index, bareInfo = false) {
  for (let i = index; i >= 0; i--) {
    const line = lines[i];
    if (line == null) continue;
    const m = LINE_LEVEL_RE.exec(String(line).slice(0, MAX_LINE));
    if (m) {
      const level = m[1].toUpperCase();
      if (exceptionLevels.has(level)) return false;
      if (level === 'INFO') return bareInfo || i === index;
      return level === 'TRACE' || level === 'DEBUG' || level === 'WARN' || level === 'WARNING';
    }
    if (String(line).includes('ModLauncher starting')) return false;
  }
  return false;
}

const QUIET = new Set(['TRACE', 'DEBUG', 'WARN', 'WARNING']);

/**
 * The lines of a log row's excerpt without its TRACE, DEBUG and WARN entries: what a later warning says is not why the boot
 * failed. An excerpt that opens with such an entry is kept whole.
 */
export function loudText(excerpt) {
  if (excerpt == null) return null;
  const out = [];
  let quiet = false;
  let i = 0;
  for (const line of String(excerpt).split('\n')) {
    const m = LINE_LEVEL_RE.exec(line.slice(0, MAX_LINE));
    if (m) {
      quiet = QUIET.has(m[1].toUpperCase());
      if (i === 0 && quiet) return excerpt;
    }
    if (!quiet) out.push(line);
    i += 1;
  }
  return out.join('\n');
}

function exceptionAbove(lines, first) {
  const stop = Math.max(0, first - exceptionScan);
  for (let i = first - 1; i >= stop; i--) {
    const line = lines[i];
    if (line == null) continue;
    if (String(line).includes('ModLauncher starting')) return null;
    const text = String(line).slice(0, MAX_LINE).replace(LOG_PREFIX_RE, '').trim();
    if (EXCEPTION_LINE_RE.test(text) && exceptionLevels.has(levelOf(lines, i))) return text;
  }
  return null;
}

function logTime(line) {
  const m = LOG_TIME_RE.exec(String(line || '').replace(/^\s+/, ''));
  if (!m) return null;
  const d = new Date(m[1].replace(/(\d{1,2})(\w{3})(\d{4})/, '$2 $1 $3'));
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

/**
 * The lines of a boot that never reached Done: from the last "ModLauncher starting" line (or the top) to the end.
 * Empty when any line of the log says Done.
 */
export function unfinishedBootWindow(lines) {
  if (!lines || !lines.length) return [];
  let start = 0;
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (line && line.includes('/INFO]') && DONE_RE.test(line)) return [];
    if (line && line.includes('ModLauncher starting')) start = i;
  }
  return lines.slice(start);
}

/** The lines of the last boot when it reached Done, else empty. */
export function finishedBootWindow(lines) {
  let start = 0;
  let done = false;
  for (let i = 0; i < (lines?.length ?? 0); i++) {
    const line = lines[i];
    if (line && line.includes('ModLauncher starting')) {
      start = i;
      done = false;
    }
    if (line && line.includes('/INFO]') && DONE_RE.test(line)) done = true;
  }
  return done ? lines.slice(start) : [];
}

function postDoneWatchdogIndex(lines) {
  for (let i = 0; i < lines.length; i++) {
    const s = String(lines[i] ?? '').slice(0, MAX_LINE);
    if (isServerFatalThread(s) && isErrorOrFatal(s) && WATCHDOG_TICK_LOG_RE.test(s)) return i;
  }
  return -1;
}

function hasStoppingServerBefore(lines, beforeIndex) {
  for (let i = 0; i < beforeIndex; i++) {
    const s = lines[i];
    if (s != null && STOPPING_SERVER_RE.test(String(s).slice(0, MAX_LINE))) return true;
  }
  return false;
}

/**
 * Where the server stopped on an exception: the first line and the line after the last one of its entry, or null. The
 * exception stands on the next line, and the stop is proven: a crash report announcement or a saved line comes later in the
 * same boot, or the log ends with the entry and its whole stack.
 */
// noDone: the boot never reached Done, so a later "Stopping server" line of the server also proves the stop (LL5 Patch 12).
function stopEntry(lines, noDone = false) {
  for (let i = 0; i + 1 < lines.length; i++) {
    const line = String(lines[i] ?? '').slice(0, MAX_LINE);
    if (CLIENT_THREAD_RE.test(line) || !stopMatchers.some((re) => re.test(line))) continue;
    const thrown = String(lines[i + 1] ?? '').slice(0, MAX_LINE);
    // A class of any name is an exception when its stack follows.
    if (EXCEPTION_LINE_RE.exec(thrown)?.index !== 0
      && !(THROWN_CLASS_RE.test(thrown) && STACK_LINE_RE.test(String(lines[i + 2] ?? '').slice(0, MAX_LINE)))) continue;
    let end = i + 1;
    while (end < lines.length && !LINE_LEVEL_RE.test(String(lines[end] ?? '').slice(0, MAX_LINE))) end += 1;
    // Nothing comes after the whole stack: it is the last thing the server said.
    if (end >= lines.length && stackEnds(lines.slice(i + 1, end))) return { from: i, to: end };
    for (let k = end; k < lines.length; k++) {
      const s = String(lines[k] ?? '').slice(0, MAX_LINE);
      if (!isServerFatalThread(s)) continue;
      if (isErrorOrFatal(s) && (isSavedCrashLine(s) || isCrashReportAnnouncement(s))) return { from: i, to: end };
      if (noDone && STOPPING_SERVER_RE.test(s)) return { from: i, to: end };
    }
    return null;
  }
  return null;
}

// One review key per boot: the time of the first fatal line (or the first timed line of the window), so a
// rescan of the same boot keeps the key and a later boot gets a new one.
function bootKey(bootLines, first, fatalTime) {
  let at = fatalTime;
  for (let i = 0; !at && i < bootLines.length; i++) at = logTime(bootLines[i]);
  if (at) {
    // Local time, like the Java side, so a rescan on the same host keeps the key.
    const d = new Date(at);
    const two = (n) => String(n).padStart(2, '0');
    return `latest-${d.getFullYear()}${two(d.getMonth() + 1)}${two(d.getDate())}-${two(d.getHours())}${two(d.getMinutes())}${two(d.getSeconds())}.log`;
  }
  let h = 0;
  for (const ch of String(bootLines[first] || '')) h = (Math.imul(h, 31) + ch.charCodeAt(0)) | 0;
  return `latest-${(h >>> 0).toString(16)}.log`;
}

/**
 * The crash row for a boot that stopped, or null. Null when the check is off, when a crash report exists, when
 * the log reached Done, or when no line of the boot window is fatal (an owner stop is not a crash).
 * @param {string[]} logLines the lines of latest.log
 * @param {boolean} crashReportPresent
 * @param {{ now?: string, reportMtimes?: number[], installed?: Set<string> }} [opts] installed: mod ids from the log's
 *   mod list; read from the boot window when not given. now: time used when the fatal line has none.
 *   lastLogTime: time of the last log line; the row's time then (the Java twin uses the file's mtime). Used when the fatal line has no time of its own, before now.
 *   reportMtimes: file times (epoch seconds) of every crash report in the bundle. When given and the boot
 *   window has a timestamp, only a report written since that boot began counts as present (I7). Without them
 *   the yes/no answer stands.
 */
export function fatalCrashRow(logLines, crashReportPresent, opts = {}) {
  if ((!matchers.length && !stopMatchers.length) || !Array.isArray(logLines) || !logLines.length) return null;
  const normalizedLines = unwrapWrapperPrefixes(logLines).map((l) => normalizeLogLine(l, true));
  let bootLines = unfinishedBootWindow(normalizedLines);
  // A boot that reached Done gives a row only for the one entry the server stopped on,
  // or a post-Done ServerWatchdog tick hang.
  let stop = null;
  let watchdogAt = -1;
  let shutdownHang = false;
  if (!bootLines.length) {
    bootLines = finishedBootWindow(normalizedLines);
    stop = stopEntry(bootLines);
    if (!stop) {
      watchdogAt = postDoneWatchdogIndex(bootLines);
      if (watchdogAt < 0) return null;
      shutdownHang = hasStoppingServerBefore(bootLines, watchdogAt);
    }
  }
  let present = crashReportPresent;
  if (Array.isArray(opts.reportMtimes)) {
    let startMs = null;
    for (let i = 0; startMs == null && i < bootLines.length; i++) {
      const t = logTime(bootLines[i]);
      if (t) startMs = new Date(t).getTime();
    }
    if (startMs != null) present = opts.reportMtimes.some((m) => m >= startMs / 1000);
  }
  if (present) return null;
  // The row starts at the first line that is fatal by its text and its level. With none, it starts at the first line
  // whose text matches, and that line never names a mod.
  let first = watchdogAt >= 0 ? watchdogAt : (stop ? stop.from : bootLines.findIndex((l, i) => ownedItem(bootLines, i) && !belowFatal(bootLines, i)));
  let owns = first >= 0;
  if (watchdogAt < 0 && !stop) {
    const candidateStop = stopEntry(bootLines, true);
    if (!owns || (candidateStop && candidateStop.from < first)) {
      if (candidateStop) {
        stop = candidateStop;
        first = stop.from;
        owns = true;
      }
    }
  }
  if (first < 0) first = bootLines.findIndex((l, i) => fatalItem(bootLines, i));
  if (first < 0) return null;
  const firstItem = (stop || watchdogAt >= 0) ? null : fatalItem(bootLines, first);
  // The excerpt of a stop ends with its entry: what comes later is not the failure.
  if (stop) bootLines = bootLines.slice(0, stop.to);
  // The row goes into facts.json, which the owner can download and share, so every line is redacted first
  // (the Java twin does the same with SupportRedactor.redactLine).
  const session = redactSession();
  const excerpt = bootLines.slice(first, first + MAX_EXCERPT_LINES)
    .map((l) => session.line(String(l ?? '').slice(0, MAX_LINE).replace(/\s+$/, '')))
    .join('\n');
  const firstLine = redactLine(String(bootLines[first]).trim());
  let text = firstLine.replace(LOG_PREFIX_RE, '');
  if (text.length > MAX_FIELD) text = text.slice(0, MAX_FIELD);
  if (stop) text = redactLine(String(bootLines[first + 1]).trim()).slice(0, MAX_FIELD);
  else if (firstItem?.announce) {
    const above = exceptionAbove(bootLines, first);
    if (above != null) text = redactLine(above).slice(0, MAX_FIELD);
  }
  const when = logTime(bootLines[first]);
  const row = {
    source: 'latest_log',
    file: bootKey(bootLines, first, when),
    time: when || opts.lastLogTime || opts.now || new Date().toISOString(),
    quote: firstLine.length > MAX_FIELD ? firstLine.slice(0, MAX_FIELD) : firstLine,
    summary: text,
    description: text,
    exception: text,
  };
  if (watchdogAt >= 0) {
    const wdMs = extractWatchdogMs(text);
    if (wdMs != null) row.watchdog_tick_ms = wdMs;
  }
  if (shutdownHang) row.shutdown_hang = true;
  const installed = opts.installed instanceof Set ? opts.installed : installedFromLog(bootLines);
  // A mod with a TRANSFORMER/<id>@ frame in this boot is loaded, whatever the mod list says.
  const loaded = loadedIds(bootLines);
  const isMod = (id) => !installed.size || installed.has(id) || loaded.has(id);
  let mod = null;
  for (const namedRe of owns ? modNameMatchers : []) {
    const named = namedRe.exec(firstLine);
    if (!named) continue;
    const found = named.slice(1).find((g) => g != null);
    if (found != null) {
      const id = found.toLowerCase();
      // With no mod list in the log nothing can be checked, so the named mod stays. A wrapper's mixin is not the owner.
      if (isMod(id) && !isWrapper(id)) mod = id;
      break;
    }
  }
  // The excerpt is cut for the page. Who threw is read to the end of the entry, which may be far longer.
  const ownerEnd = Math.min(bootLines.length, first + MAX_LINES);
  // A bullet list that names two different mods blames neither: the log does not say which one broke the boot.
  let severalNamed = false;
  const failed = [];
  if (mod) {
    // A line with no level under an INFO entry clears the owner only when the owner is such a line itself.
    const leveledOwner = !belowFatal(bootLines, first, true);
    for (let i = first + 1; i < ownerEnd; i += 1) {
      // Only another fatal line owns a failure. A line of a lower level (a mixin WARN) never does, whatever it says.
      if (!ownedItem(bootLines, i) || belowFatal(bootLines, i, leveledOwner)) continue;
      for (const namedRe of modNameMatchers) {
        namedRe.lastIndex = 0;
        const named = namedRe.exec(bootLines[i] == null ? '' : bootLines[i]);
        if (!named) continue;
        const found = named.slice(1).find((g) => g != null);
        if (found != null) {
          const id = found.toLowerCase();
          if (id !== mod && isMod(id) && !isWrapper(id)) {
            severalNamed = true;
            if (!failed.length) failed.push(mod);
            failed.push(id);
          }
          break;
        }
      }
    }
    if (severalNamed) mod = null;
  }
  if (owns && !mod && !severalNamed) {
    const named = bulletMods(bootLines, first, ownerEnd, isMod, (i) => belowFatal(bootLines, i));
    if (named.length > 1) {
      severalNamed = true;
      failed.push(...named);
    } else if (named.length) mod = named[0];
  }
  if ((owns || stop) && !mod && !severalNamed) {
    const entries = fatalEntries(bootLines, first, ownerEnd);
    mod = modFromStacks(entries, installed.size ? new Set([...installed, ...loaded]) : null);
    const stack = firstStack(entries);
    if (stack.length && thrownByMixin(stack)) row.thrown_by_mixin = true;
    // The fatal line may be a message of the game: an error of the machine under it is said by the rules of such errors.
    const host = hostHead(stack);
    if (host) row.root_exception = redactLine(plainHead(host));
  }
  if (!mod && !severalNamed && !failed.length) {
    let from = first;
    if (firstItem?.announce) {
      while (from > 0 && !exceptionLevels.has(LINE_LEVEL_RE.exec(String(bootLines[from - 1] ?? '').slice(0, MAX_LINE))?.[1].toUpperCase())) from -= 1;
      from = Math.max(0, from - 1);
    }
    const id = provenAbove(bootLines, first, from, installed.size ? new Set([...installed, ...loaded]) : null);
    if (id && isMod(id)) mod = id;
  }
  if (mod && row.root_exception == null) {
    const needs = javaVersionAbove(bootLines, first, mod);
    if (needs != null) row.root_exception = redactLine(needs);
  }
  if (bootLines.some((l) => CLIENT_LOG_RE.test(String(l ?? '').slice(0, 2000)))) row.client_report = true;
  if (mod) row.primary_mod_id = mod;
  if (failed.length) row.failed_mods = [...new Set(failed)];
  row.log_excerpt = excerpt;
  return row;
}
