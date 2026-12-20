/**
 * Port of LogModList.java. Reads the installed mod ids from the lines of latest.log that list the mods. The line
 * wording is the rulebook list list.log.mod_list_lines; this file holds no pattern. Each item is one
 * case-insensitive regex, 200 characters at most, whose group 1 is the mod id. A bad item is skipped with one
 * warning. Without a usable list nothing is read, so a crash keeps the mod its first fatal line names.
 *
 * Four prefixes mark a list: "reset:" starts it, "end:" ends it, "partial:" matches a cut-off line inside it and
 * "loaded:" reads the id of a mod that ran code in a stack frame. A list with a cut-off line is incomplete and
 * gives no ids from installedFromLog, so no caller treats a mod the cut left out as not installed. Loaded ids stay
 * apart from the table ids.
 */

export const MOD_LIST_LIST = 'list.log.mod_list_lines';
const MAX_PATTERN = 200;
const MAX_LINE = 2000;

const PREFIXES = ['reset:', 'end:', 'partial:', 'loaded:'];
let matchers = [];
let resets = [];
let ends = [];
let partials = [];
let loadeds = [];
const warned = new Set();

function warnItem(item, why) {
  const key = String(item);
  if (warned.has(key)) return;
  warned.add(key);
  console.warn(`${MOD_LIST_LIST}: '${key.length > 60 ? key.slice(0, 60) + '...' : key}' ${why}, so it is skipped.`);
}

function parseItems(items) {
  const out = [];
  resets = [];
  ends = [];
  partials = [];
  loadeds = [];
  const byPrefix = { 'reset:': resets, 'end:': ends, 'partial:': partials, 'loaded:': loadeds };
  for (const item of items) {
    let s = String(item);
    const prefix = PREFIXES.find((p) => s.startsWith(p)) || null;
    if (prefix) s = s.slice(prefix.length).trim();
    if (!s) { warnItem(item, 'is empty'); continue; }
    if (s.length > MAX_PATTERN) { warnItem(item, `has a pattern over ${MAX_PATTERN} characters`); continue; }
    try {
      const re = new RegExp(s, 'i');
      const needsGroup = !prefix || prefix === 'loaded:';
      if (needsGroup && new RegExp(`${re.source}|`, 'i').exec('').length < 2) { warnItem(item, 'has no group 1 for the mod id'); continue; }
      (prefix ? byPrefix[prefix] : out).push(re);
    } catch {
      warnItem(item, 'is not a valid pattern');
    }
  }
  return out;
}

/** Point the reader at a bundle's lists block. Nothing usable turns it off. */
export function useModListLines(lists) {
  const items = lists && Array.isArray(lists[MOD_LIST_LIST]) ? lists[MOD_LIST_LIST] : null;
  resets = [];
  ends = [];
  partials = [];
  loadeds = [];
  matchers = items ? parseItems(items) : [];
}

function firstGroup(list, text) {
  for (const re of list) {
    const m = re.exec(text);
    if (m && m[1]) return m[1].toLowerCase();
  }
  return null;
}

/** Width of the leading white space of a line. A tab counts as four. */
function indent(s) {
  let n = 0;
  for (const c of s) {
    if (c === '\t') n += 4;
    else if (c === ' ') n += 1;
    else break;
  }
  return n;
}

/**
 * One pass over the lines: the table ids of the last list, the loaded ids, and whether the list is whole.
 * A list ends on an end line or on the first non-blank line less deep than its rows. `truncated` says the lines are
 * only the head of a longer file: a list still open at the last line is then incomplete.
 */
export function readModList(lines, truncated = false) {
  const ids = new Set();
  const loaded = new Set();
  if (!Array.isArray(lines) || !matchers.length) return { ids, loaded, complete: true };
  let inList = false;
  let cut = false;
  let base = 0;
  for (const line of lines) {
    if (line == null) continue;
    const s = String(line);
    const text = s.length > MAX_LINE ? s.slice(0, MAX_LINE) : s;
    if (resets.some((r) => r.test(text))) { ids.clear(); inList = true; cut = false; base = indent(text); continue; }
    if (inList && text.trim() !== '') {
      if (ends.some((r) => r.test(text))) { inList = false; continue; }
      if (indent(text) < base) inList = false;
    }
    const frame = firstGroup(loadeds, text);
    if (frame) loaded.add(frame);
    const id = firstGroup(matchers, text);
    if (id) {
      ids.add(id);
      if (inList && indent(text) > base && ids.size === 1) base = indent(text);
    } else if (inList && partials.some((r) => r.test(text))) cut = true;
  }
  if (truncated && inList) cut = true;
  return { ids, loaded, complete: !cut };
}

/** The lower-case mod ids of the last list. Empty when no line matches or the list is incomplete (no list). */
export function installedFromLog(lines, truncated = false) {
  const r = readModList(lines, truncated);
  return r.complete ? r.ids : new Set();
}

/** The ids of the mods that ran code in a stack frame. They are not table ids. */
export function loadedFromLog(lines) {
  return readModList(lines).loaded;
}
