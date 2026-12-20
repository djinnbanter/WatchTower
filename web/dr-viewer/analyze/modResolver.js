import { loadBuiltinBundle } from './rulebook/bundleSource.js';

/**
 * Port of ModResolver.java. Maps a stack frame class or a captured word to exactly one installed mod id, or to none.
 * The hints are the rulebook list list.frames.namespaces; library ids come from list.mods.library and list.mods.server_library. A segment that is
 * an installed, non-library id is direct evidence: exactly one wins, two or more name none. Hints are read only when
 * no segment is a direct match. This file holds no wording.
 */
const NAMESPACE_LIST = 'list.frames.namespaces';
const LIBRARY_LIST = 'list.mods.library';
const SERVER_LIBRARY_LIST = 'list.mods.server_library';
const FRAME_LIBRARY_LIST = 'list.mods.frame_library';
const WRAPPER_LIST = 'list.mods.wrapper';
const HANDLER_SKIP_LIST = 'list.mods.handler_skip';
const STOP_LIST = 'list.frames.namespace_stops';
const WORD_RE = /^[a-z0-9_]+$/;

let hints = new Map();
let library = new Set();
let frameLibrary = new Set();
let wrapper = new Set();
let handlerSkip = new Set();
let stops = new Set();

function itemProblem(item) {
  const p = typeof item === 'string' ? item.trim().split(/ +/) : [];
  if (p.length < 2) return `${NAMESPACE_LIST}: '${item}' needs a package word and at least one mod id.`;
  const bad = p.find((w) => !WORD_RE.test(w));
  if (bad !== undefined) return `${NAMESPACE_LIST}: '${item}' has '${bad}', which is not lower-case letters, digits and _.`;
  return null;
}

function readLists(lists) {
  const items = lists && Array.isArray(lists[NAMESPACE_LIST]) ? lists[NAMESPACE_LIST] : [];
  const lib = lists && Array.isArray(lists[LIBRARY_LIST]) ? lists[LIBRARY_LIST] : [];
  const map = new Map();
  for (const item of items) {
    const problem = itemProblem(item);
    if (problem) { console.warn(`${problem} The item is skipped.`); continue; }
    const p = item.trim().split(/ +/);
    if (!map.has(p[0])) map.set(p[0], []);
    const ids = map.get(p[0]);
    for (const id of p.slice(1)) if (!ids.includes(id)) ids.push(id);
  }
  const st = lists && Array.isArray(lists[STOP_LIST]) ? lists[STOP_LIST] : [];
  stops = new Set(st.filter((x) => typeof x === 'string' && WORD_RE.test(x.trim())).map((x) => x.trim()));
  hints = map;
  const frameLib = lists && Array.isArray(lists[FRAME_LIBRARY_LIST]) ? lists[FRAME_LIBRARY_LIST] : [];
  const serverLib = lists && Array.isArray(lists[SERVER_LIBRARY_LIST]) ? lists[SERVER_LIBRARY_LIST] : [];
  library = new Set([...lib, ...serverLib].filter((x) => x != null).map((x) => String(x).toLowerCase()));
  frameLibrary = new Set(frameLib.filter((x) => x != null).map((x) => String(x).toLowerCase()));
  const wrap = lists && Array.isArray(lists[WRAPPER_LIST]) ? lists[WRAPPER_LIST] : [];
  wrapper = new Set(wrap.filter((x) => x != null).map((x) => String(x).toLowerCase()));
  const skip = lists && Array.isArray(lists[HANDLER_SKIP_LIST]) ? lists[HANDLER_SKIP_LIST] : [];
  handlerSkip = new Set(skip.filter((x) => x != null).map((x) => String(x).toLowerCase()));
}

/** Points the resolver at the lists of the rulebook this run uses. A list the bundle lacks means no hints (or no library ids); nothing is kept from the last bundle. */
export function useNamespaces(lists) {
  readLists(lists);
}

// The built-in rulebook is the default, so the resolver works before any run has chosen a book.
try {
  const builtin = await loadBuiltinBundle();
  readLists(builtin && builtin.lists ? builtin.lists : null);
} catch {
  // No bundle next to the page: nothing resolves by hint until useNamespaces is given lists.
}

function lowered(installed) {
  const out = new Set();
  for (const id of installed) if (id != null) out.add(String(id).toLowerCase());
  return out;
}

/** {id, ambiguous}. Any direct installed segment, library or not, blocks hints. */
function resolve(words, installed) {
  const direct = new Set();
  let anyDirect = false;
  for (const w of words) {
    if (installed.has(w)) {
      anyDirect = true;
      if (!library.has(w)) direct.add(w);
    }
  }
  if (anyDirect) {
    if (direct.size === 1) return { id: [...direct][0], ambiguous: false };
    return { id: null, ambiguous: direct.size > 1 };
  }
  const hinted = new Set();
  for (const w of words) {
    for (const id of hints.get(w) || []) if (installed.has(id) && !library.has(id)) hinted.add(id);
  }
  if (hinted.size === 1) return { id: [...hinted][0], ambiguous: false };
  return { id: null, ambiguous: hinted.size > 1 };
}

function empty(installed) {
  return installed == null || typeof installed[Symbol.iterator] !== 'function' || typeof installed === 'string';
}

const NONE = { id: null, ambiguous: false };

/**
 * Same as resolveFrame for the pkg.Class.method text a near= pattern captures (no parenthesis). The resolver cuts a
 * frame at its parenthesis and drops the method name, so one is added here.
 */
export function resolveFrameClass(qualifiedMethod, installed) {
  return qualifiedMethod == null ? null : resolveFrame(qualifiedMethod + '(', installed);
}

/** True when the id is in list.mods.library, list.mods.server_library or list.mods.frame_library. The frame list is kept apart so a mod that only lives in it still resolves from its own package. */
export function isLibrary(id) {
  const low = id == null ? null : String(id).toLowerCase();
  return low != null && (library.has(low) || frameLibrary.has(low));
}

/** True when the id is in list.mods.frame_library: its frames never name the mod that broke a crash. */
export function isFrameLibrary(id) {
  return id != null && frameLibrary.has(String(id).toLowerCase());
}

/** True when list.mods.handler_skip holds the id, or an item that ends in * and starts it. */
export function isHandlerSkipped(id) {
  if (id == null) return false;
  const low = String(id).toLowerCase();
  if (handlerSkip.has(low)) return true;
  for (const x of handlerSkip) if (x.endsWith('*') && low.startsWith(x.slice(0, -1))) return true;
  return false;
}

/** True when the id is in list.mods.wrapper: a layer between mods and the game, never the cause of a crash. */
export function isWrapper(id) {
  return id != null && wrapper.has(String(id).toLowerCase());
}

/** The one installed mod a frame class points at, or null. Package segments 1, 2 and 3 are read. */
export function resolveFrame(frameClass, installed) {
  return resolveFrameDetail(frameClass, installed).id;
}

/** Like resolveFrame, but says whether the frame was ambiguous (two or more ids matched). */
export function resolveFrameDetail(frameClass, installed) {
  if (frameClass == null || empty(installed)) return NONE;
  let cls = String(frameClass).trim();
  if (cls.startsWith('at ')) cls = cls.slice(3).trim();
  const paren = cls.indexOf('(');
  if (paren >= 0) {
    cls = cls.slice(0, paren);
    const dot = cls.lastIndexOf('.');
    if (dot >= 0) cls = cls.slice(0, dot);
  }
  const dollar = cls.indexOf('$');
  if (dollar >= 0) cls = cls.slice(0, dollar);
  const seg = cls.toLowerCase().split('.');
  const words = [];
  // The last segment is the class name, never a package.
  for (let i = 1; i <= 3 && i < seg.length - 1; i++) {
    if (stops.has(seg[i])) break;
    words.push(seg[i]);
  }
  return resolve(words, lowered(installed));
}

/** The word with every space, hyphen and underscore removed. */
function bare(s) {
  return s.replace(/[ _-]+/g, '');
}

/**
 * The one installed mod a captured logger word means, or null. A word that is an installed id names it, library or
 * not. Otherwise spaces and hyphens fold to _, and the word with every separator removed must match exactly one
 * installed id with its separators removed (two such ids name none). Namespace hints come last.
 */
export function resolveWord(word, installed) {
  if (word == null || empty(installed)) return null;
  const w = String(word).trim().toLowerCase();
  const inst = lowered(installed);
  if (inst.has(w)) return w;
  const folded = bare(w);
  if (folded) {
    const same = [...inst].filter((id) => bare(id) === folded);
    if (same.length === 1) return same[0];
    if (same.length > 1) return null;
  }
  return resolve([w], inst).id;
}

/**
 * The one installed mod a dotted logger names: the frame reader first, and when it finds no candidate at all (none,
 * not two), the first segment if it is an installed, non-library id.
 */
export function resolveLoggerFrame(rawLogger, installed) {
  if (rawLogger == null || empty(installed)) return null;
  const res = resolveFrameDetail(rawLogger, installed);
  if (res.id != null || res.ambiguous) return res.id;
  const raw = String(rawLogger).trim().toLowerCase();
  const dot = raw.indexOf('.');
  if (dot <= 0) return null;
  const first = raw.slice(0, dot);
  return !library.has(first) && lowered(installed).has(first) ? first : null;
}
