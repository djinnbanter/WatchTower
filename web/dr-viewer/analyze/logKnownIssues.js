/**
 * Port of LogKnownIssues.java: the rulebook list of known log-line problems, list.log.known_issues.
 * The rulebook says what to look for; this module only reads the list and matches lines.
 *
 * Item: `<id> <severity> [group] [record|record-if-known] [first|next|stack|stop] line=<regex> [near=<regex>]`. `next`: near= must be
 * found in the first line of the next record. Every other near= is read in the record that holds the line. `record-if-known` is
 * `record`, and a line also counts while no record start has been seen. `first`: a near id of a wrapper mod or a
 * frame library names no mod. `record` is opt-in: the line must sit in a WARN, ERROR
 * or FATAL log record (a continuation line of one counts) and never in a chat line (`<name> text`).
 *  line= must be found in the log line; near= in one of
 * the next NEAR_LINES lines. The mod is capture group 1 of near= when it has one, else group 1 of line=. Items are
 * tried in list order and the first one that completes wins. A hit is deduped on `id|mod`.
 * A near= pattern may also have group 2, a stack frame: the first frame line that is not a framework frame ends the
 * wait, and the mod is the one installed mod the frame's package points at (modResolver). With an installed set, a
 * plain item's captured id must be an installed mod too, or the row names no mod. With no set a captured id is kept
 * and a frame names nothing, as before.
 * `stack`: line= is the first line of a record, the record holds a caught error, and the mod is the one CrashStack decides
 * from it. The hit has a count. Such an item may be listed more than once with its id, for more lines. `stop`: the record of a server that stops on an error. When near= is found in a later line
 * the crash row tells that error, so a stack hit of the same error is dropped (a hit with drop). With no near= the record
 * itself ends the server. `bare`: the line of a stop has no header. A stop that is the last record of the log counts too, when its stack is whole.
 * A record with a line that is fatal by its text waits for the Done line: a boot that never gets there has a crash row.
 * The same goes for every other row of such a record, and a row of the record of a stop is dropped with it: one error, one row.
 * Shared cases: samples/rulebook-conformance/log-known-issues.json.
 */
import { MAX_LINES, blocks, caughtOwner, errorKey, frameOfLine, isReflectionLookupFrame, stackEnds } from './crashStack.js';
import { failedMods, fatalByText, firstTaskLine } from './logFatalCrash.js';
import { classPart, isFramework } from './framePackages.js';
import { isFrameLibrary, isWrapper, resolveFrameClass, resolveWord } from './modResolver.js';
import { parseLogTimestamp, RECORD_START_TIME_ONLY_RE } from './startupProfileScanner.js';

export const KNOWN_ISSUES_LIST = 'list.log.known_issues';
export const NATIVE_BENIGN_FALLBACKS_LIST = 'list.native.benign_fallbacks';
const MISSING_SYSTEM_LIBRARY_ID = 'missing-system-library';
export const MAX_PATTERN = 200;
export const NEAR_LINES = 40;
/** The longest line the patterns read (LogLineCap.MAX). */
const LINE_CAP = 4096;
const ID_RE = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const SEVERITIES = new Set(['info', 'warning', 'critical']);
const NEAR = ' near=';

let entries = [];
let benignFallbacks = [];

function cap(line) {
  return line.length <= LINE_CAP ? line : line.slice(0, LINE_CAP);
}

function shorten(item) {
  const s = String(item);
  return s.length > 80 ? `${s.slice(0, 80)}...` : s;
}

function compile(id, part, regex, problems) {
  if (!regex) {
    problems.push(`${KNOWN_ISSUES_LIST}: '${id}' has an empty ${part}= pattern.`);
    return null;
  }
  if (regex.length > MAX_PATTERN) {
    problems.push(`${KNOWN_ISSUES_LIST}: '${id}' has a ${part}= pattern over ${MAX_PATTERN} characters.`);
    return null;
  }
  try {
    return new RegExp(regex, 'i');
  } catch (e) {
    problems.push(`${KNOWN_ISSUES_LIST}: '${id}' has a ${part}= pattern that does not compile: ${e && e.message ? e.message : e}`);
    return null;
  }
}

/** Java's split(" ", 3): the third part keeps every space after the second. */
function splitThree(item) {
  const first = item.indexOf(' ');
  if (first < 0) return [item];
  const second = item.indexOf(' ', first + 1);
  if (second < 0) return [item.slice(0, first), item.slice(first + 1)];
  return [item.slice(0, first), item.slice(first + 1, second), item.slice(second + 1)];
}

function parse(item, ids, problems) {
  const p = item == null ? [] : splitThree(String(item));
  const group = p.length >= 3 && p[2].startsWith('group ');
  if (group) p[2] = p[2].slice('group '.length);
  const ifKnown = p.length >= 3 && p[2].startsWith('record-if-known ');
  if (ifKnown) p[2] = p[2].slice('record-if-known '.length);
  const record = ifKnown || (p.length >= 3 && p[2].startsWith('record '));
  if (record && !ifKnown) p[2] = p[2].slice('record '.length);
  const first = p.length >= 3 && p[2].startsWith('first ');
  if (first) p[2] = p[2].slice('first '.length);
  const next = p.length >= 3 && p[2].startsWith('next ');
  if (next) p[2] = p[2].slice('next '.length);
  const stack = p.length >= 3 && p[2].startsWith('stack ');
  if (stack) p[2] = p[2].slice('stack '.length);
  const stop = p.length >= 3 && p[2].startsWith('stop ');
  if (stop) p[2] = p[2].slice('stop '.length);
  const bare = stop && p[2].startsWith('bare ');
  if (bare) p[2] = p[2].slice('bare '.length);
  if (p.length < 3 || !p[2].startsWith('line=')) {
    problems.push(`${KNOWN_ISSUES_LIST}: '${shorten(item)}' needs '<id> <severity> [group] [record|record-if-known] [first|next|stack|stop] line=<regex> [near=<regex>]'.`);
    return null;
  }
  if (!ID_RE.test(p[0])) {
    problems.push(`${KNOWN_ISSUES_LIST}: '${p[0]}' is not a lower-kebab id.`);
    return null;
  }
  // A stack item may have more lines, each an item with the same id and severity.
  const again = stack ? `${p[0]} ${p[1]} stack` : null;
  if (ids.has(p[0]) && !ids.has(again)) {
    problems.push(`${KNOWN_ISSUES_LIST}: id '${p[0]}' is listed twice.`);
    return null;
  }
  ids.add(p[0]);
  if (again) ids.add(again);
  if (!SEVERITIES.has(p[1])) {
    problems.push(`${KNOWN_ISSUES_LIST}: '${p[0]}' has severity '${p[1]}', not info, warning or critical.`);
    return null;
  }
  let rest = p[2].slice('line='.length);
  let nearText = null;
  const at = rest.indexOf(NEAR);
  if (at >= 0) {
    nearText = rest.slice(at + NEAR.length);
    rest = rest.slice(0, at);
  }
  const line = compile(p[0], 'line', rest, problems);
  const near = nearText == null ? null : compile(p[0], 'near', nearText, problems);
  if (!line || (nearText != null && !near)) return null;
  if (stack && near) {
    problems.push(`${KNOWN_ISSUES_LIST}: '${p[0]}' is a stack item and takes no near=.`);
    return null;
  }
  const stopsOnReflection = Boolean(near && near.test('\tat java.base/java.lang.Class.forName(Class.java:1)'));
  return { id: p[0], severity: p[1], group, record, ifKnown, first, next, stack, stop, bare, line, near, stopsOnReflection };
}

/** Every problem in a list, for tests and the rulebook check. An empty or missing list is fine. */
export function knownIssueProblems(items) {
  const out = [];
  const ids = new Set();
  for (const item of Array.isArray(items) ? items : []) parse(item, ids, out);
  return out;
}

/**
 * Points the reader at the list of the rulebook this run uses. A bad item is logged and skipped; a missing list
 * means no known issues, never an error.
 */
export function useKnownIssues(lists) {
  entries = readEntries(lists == null ? null : lists[KNOWN_ISSUES_LIST]);
  benignFallbacks = readFallbacks(lists == null ? null : lists[NATIVE_BENIGN_FALLBACKS_LIST]);
}

function readFallbacks(list) {
  const out = [];
  for (const item of Array.isArray(list) ? list : []) {
    if (typeof item === 'string' && item.trim() !== '') {
      out.push(item.trim().toLowerCase());
    }
  }
  return out;
}

function isBenignNativeFallback(id, text, fallbacks = benignFallbacks) {
  if (id !== MISSING_SYSTEM_LIBRARY_ID || fallbacks.length === 0 || text == null) return false;
  const lower = String(text).toLowerCase();
  return fallbacks.some((token) => lower.includes(token));
}

function readEntries(list) {
  const out = [];
  const ids = new Set();
  for (const item of Array.isArray(list) ? list : []) {
    const problems = [];
    const e = parse(item, ids, problems);
    if (e) out.push(e);
    else problems.forEach((p) => console.warn(`${p} The item is skipped.`));
  }
  return out;
}

/** True when the line matches the line= pattern of the item with this id (near= is not looked at). */
export function takesItemLine(id, text) {
  if (text == null) return false;
  const capped = cap(String(text));
  return entries.some((x) => x.id === id && x.line.test(capped) && !isBenignNativeFallback(x.id, capped));
}

/** True when the line starts any item. Other log classifiers skip such a line, so it is not raised twice. */
export function takesLine(text) {
  if (text == null || entries.length === 0) return false;
  const capped = cap(String(text));
  return entries.some((e) => !e.stop && e.line.test(capped) && !isBenignNativeFallback(e.id, capped));
}

// The id a line= pattern captured: its first group that matched (LL5 Patch 14). Twin of LogKnownIssues.lineWord.
function lineWord(m) {
  for (let g = 1; g < m.length; g++) {
    if (m[g] != null && String(m[g]).trim()) return String(m[g]).trim().toLowerCase();
  }
  return null;
}

function group1(m) {
  if (m.length < 2 || m[1] == null || !String(m[1]).trim()) return null;
  return String(m[1]).trim().toLowerCase();
}

function hasSet(installed) {
  return installed != null && typeof installed[Symbol.iterator] === 'function' && typeof installed !== 'string'
    && (installed.size === undefined ? [...installed].length > 0 : installed.size > 0);
}

// A line of the game's own error stream: the log writes each printed line as an INFO record of the print stream logger.
// Forge and NeoForge use the logger STDERR and may print the calling class, method and line before the text.
const STDERR_RE = /^\[[^\]]{1,60}\] \[[^\]]{1,80}\] \[(?:[^\]]{0,80}LoggedPrintStream\/?\]: \[STDERR\][^ ]{0,200}?: |STDERR\/?\]: (?:\[[^\] ]{1,300}:-?\d{1,9}\]: )?)/;
// The date is written in the server's own language ("09März2025"), so only the time and the level are read.
const ANY_DATE_START_RE = /^\[[^\]]{0,40}\d{1,2}:\d{2}:\d{2}[^\]]{0,10}\] (?:\[[^\]]{1,80}\/(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\])/;
const STACK_TEXT_RE = /^(?:\s+at |Caused by: |\s*\.\.\. \d+ (?:more|common))/;

/** What the line says when it is a line of the error stream and no chat, else null. */
export function streamText(text) {
  const err = stderrText(cap(String(text)));
  return err != null && !CHAT_RE.test(err) ? err : null;
}

/** What the line says when it is a line of the error stream, else null. */
function stderrText(text) {
  const m = STDERR_RE.exec(text);
  return m ? text.slice(m[0].length) : null;
}

/**
 * True when the line starts a new log record (a dated timestamp, or a time-only [HH:MM:SS] [ prefix); stack frames and
 * wraps do not, and neither does a stack line of the error stream.
 */
export function isRecordStart(text) {
  if (text != null) {
    const err = stderrText(cap(String(text)));
    if (err != null && STACK_TEXT_RE.test(err)) return false;
  }
  return text != null && (parseLogTimestamp(text) != null || RECORD_START_TIME_ONLY_RE.test(String(text))
    || ANY_DATE_START_RE.test(cap(String(text))));
}

const RECORD_LEVEL_RE = /[/[](?:WARN|ERROR|FATAL)\]/;
const CHAT_RE = /^(?:\[[^\]]{1,40}\] ){0,2}<[^>]{1,40}> /;

/** True when a record start line is at WARN, ERROR or FATAL and is not a chat line. */
export function isWarnRecord(text) {
  const s = cap(String(text));
  const at = s.indexOf(']: ');
  const prefix = at < 0 ? s : s.slice(0, at + 1);
  if (!RECORD_LEVEL_RE.test(prefix)) return false;
  return at < 0 || !CHAT_RE.test(s.slice(at + 3));
}

/** True when a record start line is a line of the error stream and is not a chat line. */
function isErrorStream(text) {
  const err = stderrText(cap(text));
  return err != null && !CHAT_RE.test(err);
}

/** The text the patterns read: an error-stream line without its log prefix. */
function readText(raw) {
  const capped = cap(raw);
  return stderrText(capped) ?? capped;
}

/** The installed mod a near= frame points at, or null: no frame, no set, a framework class, or no single owner. */
function frameMod(frame, installed) {
  if (frame == null || !hasSet(installed) || isFramework(frame)) return null;
  return resolveFrameClass(frame, installed);
}

/** True when the pattern matched through its group 2 (a stack frame). A pattern with no groups matches as before. */
function frameMatch(m) {
  return m.length >= 3 && m[2] != null;
}

/** Group 2 of a near= match as a class, or null: the frame's class part, so a module prefix is dropped. */
function frameOf(m) {
  if (m.length < 3 || m[2] == null || !String(m[2]).trim()) return null;
  const cls = classPart(String(m[2]).trim());
  return cls ? cls : null;
}

/**
 * The mod a hit names. A near id beats a frame, which beats a line capture. A grouped item captures ids that are not
 * mods (recipe ids), so it is left as captured. With an installed set an id must resolve to one installed mod and a
 * frame must point at exactly one; with none, an id is kept and a frame names nothing.
 */
function nameMod(entry, nearWord, nearFrame, lineWord, installed) {
  const known = hasSet(installed);
  if (entry.first && nearWord != null && (isWrapper(nearWord) || isFrameLibrary(nearWord))) return null;
  const word = nearWord != null ? nearWord : (nearFrame == null ? lineWord : null);
  if (entry.group) return word;
  if (word != null) return known ? resolveWord(word, installed) : word;
  if (nearFrame != null && known) return resolveFrameClass(nearFrame, installed);
  return null;
}

/**
 * Reads one line as the near= line of the item with this id, with the installed set: matched is true when the line
 * ends the wait, mod is the installed mod it names or null. A framework frame never ends the wait. With no installed
 * set a frame does not end it either.
 */
export function nearOfItem(id, text, installed) {
  if (text == null) return { matched: false, mod: null };
  const e = entries.find((x) => x.id === id && x.near);
  if (!e) return { matched: false, mod: null };
  const m = e.near.exec(readText(String(text)));
  if (!m) return { matched: false, mod: null };
  const word = group1(m);
  const frame = word == null ? frameOf(m) : null;
  if (word == null && frameMatch(m)) {
    // A frame ends the wait only when it names one installed mod. A frame that names nothing keeps the wait open for a
    // later id in the same record.
    const mod = frameMod(frame, installed);
    return mod == null ? { matched: false, mod: null, viaFrame: false } : { matched: true, mod, viaFrame: true };
  }
  return { matched: true, mod: nameMod(e, word, null, null, installed), viaFrame: false };
}

// A record header with no time, as in a pasted part of a log.
const LEVEL_START_RE = /^\[[^\]/]{1,60}\/(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\]/;
const MAX_STACK_LINE = 600;
// How much of the text of a header tells one header of an error from another: the game logs one error under two of them.
const WORD = 14;
const DONE_RE = /\/INFO\].*Done \([\d.]{1,12}s\)!/i;

// The time of a record, down to the millisecond.
const STAMP_RE = /^\[?[^\]]{0,40}?(\d{2}:\d{2}:\d{2}[.,]\d{3})/;
const newRecord = () => ({ lines: [], fatal: false, stop: false, hits: new Map() });
const dropOf = (hit) => ({ id: hit.id, severity: 'info', mod: hit.mod, sampleLine: '', group: false, drop: true });
/** True for a line on which the loader names a failed mod. */

/**
 * A fresh matcher for one pass over a log. line(text) returns the hits that line completes; finish() ends the log.
 * Hit = {id, severity, mod, sampleLine, group}. installed (a Set of lower-case ids, optional): a mod is named only
 * when it is in the set; null or empty means not known and nothing is filtered.
 */
export function newKnownScan(installed = null) {
  const list = entries;
  const fallbacks = benignFallbacks;
  const pending = [];
  const seen = new Set();
  // Whether the record the last line belongs to is a WARN, ERROR or FATAL record that is not chat.
  let warnRecord = false;
  let recordSeen = false;
  // The record the last line belongs to is of the error stream: only an item marked record-if-known reads it.
  let streamRecord = false;
  // The record of a stack or stop item that is being read, its error heads, and the count of each header.
  let open = null;
  const counts = new Map();
  const heads = new Map();
  // The errors the server stopped on, and the mod each stack proves or null.
  const stopHeads = new Map();
  const announce = list.find((e) => e.stop && e.near)?.near ?? null;
  const bare = list.filter((e) => e.bare);
  // The errors of the stack records, each with the mods they prove.
  const caught = new Map();
  // Hits that wait for the Done line.
  let held = [];
  // The first task error of the boot, which an announcement below turns into the crash row.
  let task = null;
  // The error of the stack record that was closed last, while no other record followed it. An announcement right below it
  // stops the boot when the log has no Done line.
  let lastHead = null;
  let lastMod = null;
  // The row, the error and the time of the stack record that was closed last, while no other record followed it.
  let lastEntry = null;
  let done = false;
  // The record the last line belongs to, as the plain items see it: its lines, whether a crash row tells it, its hits by key.
  let rec = newRecord();
  // Hits a crash row tells unless the boot reaches Done, and the keys of the records of a stop.
  const heldPlain = new Map();
  // Hits of the records that name a failed mod: the crash row tells them once a fatal line follows in this boot.
  const bulletPlain = new Map();
  const stopPlain = new Map();
  // The failed mods the record of such a hit names, by key, and the mods the fatal records of this boot list.
  const failedOf = new Map();
  const listed = new Set();

  function closeRecord(cut, hits) {
    const o = open;
    open = null;
    if (!o) return;
    if (o.entry.stop) {
      // A line that ends a boot makes no crash row in a log that reached Done.
      if (!o.entry.near && done) return;
      const list = blocks(o.lines);
      if (list.length) stopHeads.set(errorKey(list), caughtOwner(o.lines, cut, installed)?.id ?? null);
      if (!o.entry.near || (cut && stackEnds(o.lines))) dropStopped(hits);
      return;
    }
    // Another item has told this error already.
    if (o.told) return;
    const owner = caughtOwner(o.lines, cut, installed);
    if (!owner) return;
    const key = `${o.entry.id}|${owner.id ?? ''}`;
    // Two appenders write the same record twice, one right after the other: that is one error.
    if (o.after && o.after === `${key}|${owner.key}|${o.stamp}`) {
      lastHead = owner.key;
      lastMod = owner.id ?? null;
      lastEntry = o.after;
      return;
    }
    lastEntry = o.stamp ? `${key}|${owner.key}|${o.stamp}` : null;
    const n = counts.get(key) || new Map();
    n.set(o.word, (n.get(o.word) || 0) + 1);
    counts.set(key, n);
    if (!heads.has(key)) heads.set(key, new Set());
    heads.get(key).add(owner.key);
    if (!caught.has(owner.key)) caught.set(owner.key, new Set());
    if (owner.id) caught.get(owner.key).add(owner.id);
    if (!done && !task && firstTaskLine(o.sample)) task = { key: owner.key, mod: owner.id ?? null };
    lastHead = owner.key;
    lastMod = owner.id ?? null;
    const hit = { id: o.entry.id, severity: o.entry.severity, mod: owner.id, sampleLine: o.sample, group: false, count: Math.max(...n.values()) };
    if (!done && o.lines.some((l) => fatalByText(l))) held.push(hit);
    else hits.push(hit);
  }

  /** The hit waits for a fatal line: its record names failed mods. */
  function holdFailed(r, key, hit) {
    const ids = r.lines.flatMap((l) => failedMods(l));
    if (!ids.length) return;
    bulletPlain.set(key, hit);
    failedOf.set(key, new Set([...(failedOf.get(key) ?? []), ...ids]));
  }

  /** The mods a line of a fatal record lists. One that is not on the server is in no crash row. */
  function listLine(line) {
    for (const id of failedMods(line)) if (!installed?.size || installed.has(id)) listed.add(id);
  }

  /** The fatal records list failed mods, and none of them is a mod of the hit, so the crash row does not tell it. */
  function leftOut(key) {
    const ids = failedOf.get(key);
    return ids != null && listed.size > 0 && ![...ids].some((id) => listed.has(id));
  }

  /** The list grew: what it leaves out is a row again, and what it lists is told by the crash row. */
  function sortByList(hits) {
    for (const [key, hit] of heldPlain) {
      if (!leftOut(key)) continue;
      heldPlain.delete(key);
      bulletPlain.set(key, hit);
      if (!seen.has(key)) hits.push(hit);
      seen.add(key);
    }
    for (const [key, hit] of bulletPlain) {
      if (leftOut(key)) continue;
      bulletPlain.delete(key);
      holdPlain(key, hit, hits);
    }
  }

  function clearBoot() {
    heldPlain.clear();
    bulletPlain.clear();
    failedOf.clear();
    listed.clear();
  }

  /** The crash row of this boot tells the hit, as long as no Done line follows. */
  function holdPlain(key, hit, hits) {
    heldPlain.set(key, hit);
    seen.delete(key);
    hits.push(dropOf(hit));
  }

  /** A hit of a plain item: a row, unless a crash row tells its record. A grouped row is about many lines. */
  function plainHit(r, key, hit, hits) {
    if (!hit.group) {
      if (r.stop) stopPlain.set(key, hit);
      if (!done && !r.fatal) r.fatal = r.lines.some(fatalByText);
      if (!done && r.fatal) {
        holdPlain(key, hit, hits);
        return;
      }
      r.hits.set(key, hit);
      if (!done) holdFailed(r, key, hit);
    }
    // A grouped hit that names no mod counts every line: the row's count is how often the line came (LL5 Patch 13).
    if (!seen.has(key) || (hit.group && hit.mod == null)) {
      seen.add(key);
      hits.push(hit);
    }
  }

  /** The server stopped on the errors of stopHeads: a row that holds no other error, and no other mod, is dropped. */
  function dropStopped(hits) {
    for (const [key, hit] of stopPlain) {
      heldPlain.delete(key);
      seen.delete(key);
      hits.push(dropOf(hit));
    }
    stopPlain.clear();
    for (const [key, set] of heads) {
      const bar = key.indexOf('|');
      const mod = key.slice(bar + 1);
      if (![...set].every((h) => stopHeads.has(h) && (!mod || [null, mod].includes(stopHeads.get(h))))) continue;
      heads.delete(key);
      counts.delete(key);
      hits.push({ id: key.slice(0, bar), severity: 'info', mod: mod || null, sampleLine: '', group: false, drop: true });
    }
  }

  function resolve(p, windowClosed, hits) {
    for (const c of p.candidates) {
      if (c.matched) {
        if (p.open && c.entry.severity !== 'info') p.open.told = true;
        const mod = nameMod(c.entry, c.nearMod, c.nearFrame, c.lineMod, installed);
        const key = `${c.entry.id}|${mod == null ? '' : mod}`;
        plainHit(p.rec, key, { id: c.entry.id, severity: c.entry.severity, mod: mod ?? null, sampleLine: p.sample, group: c.entry.group }, hits);
        return true;
      }
      if (!windowClosed) return false;
    }
    return true;
  }

  return {
    line(text) {
      const hits = [];
      if (text == null || list.length === 0) return hits;
      const raw = String(text);
      const capped = readText(raw);
      const isStart = isRecordStart(raw);
      if (isStart) {
        warnRecord = isWarnRecord(raw);
        streamRecord = isErrorStream(raw);
        recordSeen = true;
      }
      const recordStart = pending.length > 0 && isStart;
      for (let i = 0; i < pending.length;) {
        const p = pending[i];
        for (const c of p.candidates) {
          if (!c.matched && c.entry.near && !p.recordClosed) {
            if (!c.entry.next && !recordStart && c.entry.stopsOnReflection
                && isReflectionLookupFrame(frameOfLine(capped))) {
              c.matched = true;
              c.nearMod = null;
              c.nearFrame = null;
              continue;
            }
            const m = c.entry.near.exec(capped);
            if (m) {
              const word = group1(m);
              const frame = word == null ? frameOf(m) : null;
              // An id or a frame counts only inside the record that holds the line, and a frame only when it points at
              // one installed mod. An item marked next is the other way round: the first line of the next record.
              const usable = c.entry.next ? recordStart && (!c.entry.record || warnRecord)
                : recordStart ? word == null && !frameMatch(m)
                  : word != null || !frameMatch(m) || frameMod(frame, installed) != null;
              if (usable) {
                c.matched = true;
                c.nearMod = word;
                c.nearFrame = frame;
              }
            }
          }
        }
        p.left--;
        // A stack below the line, or a next record that does not name the mod, is no skip.
        p.candidates = p.candidates.filter((c) => c.matched || !c.entry.next);
        if (recordStart) {
          p.recordClosed = true;
          p.candidates = p.candidates.filter((c) => c.matched);
        }
        if (resolve(p, p.left <= 0, hits)) pending.splice(i, 1);
        else i++;
      }
      const header = isStart || LEVEL_START_RE.test(capped);
      if (header) {
        lastHead = null;
        lastEntry = null;
        if (DONE_RE.test(capped)) {
          done = true;
          hits.push(...held);
          held = [];
          for (const [key, hit] of heldPlain) {
            if (!seen.has(key)) hits.push(hit);
            seen.add(key);
          }
          clearBoot();
        }
        if (raw.includes('ModLauncher starting')) {
          held = [];
          clearBoot();
          stopPlain.clear();
          task = null;
        }
        closeRecord(false, hits);
        if (announce && warnRecord && announce.test(capped)) {
          if (lastHead && !done) stopHeads.set(lastHead, lastMod);
          if (task && !done) stopHeads.set(task.key, task.mod);
          dropStopped(hits);
        }
        rec = newRecord();
      } else {
        const b = bare.find((e) => e.line.test(capped));
        if (b) {
          closeRecord(false, hits);
          open = { entry: b, sample: raw.slice(0, 300), word: '', lines: [raw.replace(b.line, '').slice(0, MAX_STACK_LINE)], told: false };
          rec.stop = true;
        } else if (open && open.lines.length < MAX_LINES) open.lines.push(raw.slice(0, MAX_STACK_LINE));
      }
      if (rec.lines.length < MAX_LINES) rec.lines.push(raw);
      if (!done && rec.fatal) {
        if (heldPlain.size || bulletPlain.size) {
          const before = listed.size;
          listLine(raw);
          if (listed.size > before) sortByList(hits);
        }
      } else if (!done && (rec.hits.size || bulletPlain.size) && fatalByText(raw)) {
        rec.fatal = true;
        for (const l of rec.lines) listLine(l);
        for (const [key, hit] of rec.hits) holdPlain(key, hit, hits);
        for (const [key, hit] of bulletPlain) {
          if (rec.hits.has(key) || leftOut(key)) continue;
          bulletPlain.delete(key);
          holdPlain(key, hit, hits);
        }
      } else if (!done && rec.hits.size && failedMods(raw).length) {
        for (const [key, hit] of rec.hits) holdFailed(rec, key, hit);
      }
      const started = [];
      for (const e of list) {
        if (e.bare || ((e.stack || e.stop) && (open || !header || streamRecord))) continue;
        if (e.record && !warnRecord && !(e.ifKnown && (!recordSeen || streamRecord))) continue;
        if (isBenignNativeFallback(e.id, capped, fallbacks)) continue;
        const m = e.line.exec(capped);
        if (m && (e.stack || e.stop)) {
          const at = m.index + m[0].lastIndexOf(']') + 1;
          open = { entry: e, sample: raw.slice(0, 300), word: capped.slice(at, at + WORD).toLowerCase(), lines: [], told: false,
            stamp: STAMP_RE.exec(capped)?.[1] ?? null, after: lastEntry };
          if (e.stop) rec.stop = true;
        } else if (m) started.push({ entry: e, lineMod: lineWord(m), matched: e.near == null, nearMod: null, nearFrame: null });
      }
      if (started.length) {
        const p = { candidates: started, sample: raw.length > 300 ? raw.slice(0, 300) : raw, left: NEAR_LINES, open, rec };
        if (!resolve(p, false, hits)) pending.push(p);
      }
      return hits;
    },
    /** Ends the log: items still waiting for a near= line fall through to the next item. */
    finish() {
      const hits = [];
      for (const p of pending) resolve(p, true, hits);
      pending.length = 0;
      closeRecord(true, hits);
      held = [];
      heldPlain.clear();
      return hits;
    },
    /** The errors of the records read so far, each with the mods they prove. */
    caught: () => caught,
  };
}
