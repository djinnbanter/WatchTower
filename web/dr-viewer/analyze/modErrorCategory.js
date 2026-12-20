import { takesLine, takesItemLine, nearOfItem, isRecordStart } from './logKnownIssues.js';
import { resolveLoggerFrame, resolveWord } from './modResolver.js';
import { redactLine } from './redactLine.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';
import { readCause, addCause, statesAFact } from './modLogCause.js';

/**
 * Port of ModErrorCategory.java — NeoForge mod log error categories.
 */
export const ModErrorCategory = {
  RECIPE_MISSING_ITEM: { id: 'recipe_missing_item', severityRank: 3 },
  RECIPE_COMPAT: { id: 'recipe_compat', severityRank: 2 },
  RECIPE_FORMAT: { id: 'recipe_format', severityRank: 2 },
  REGISTRY_MISSING: { id: 'registry_missing', severityRank: 2 },
  LOOT_PARSE: { id: 'loot_parse', severityRank: 2 },
  MOD_CORRUPT: { id: 'mod_corrupt', severityRank: 4 },
  MOD_VERSION_MISMATCH: { id: 'mod_version_mismatch', severityRank: 4 },
  MOD_LOAD_FAILED: { id: 'mod_load_failed', severityRank: 5 },
  CLIENT_ON_SERVER: { id: 'client_on_server', severityRank: 0 },
  ENGINE_PACKAGING: { id: 'engine_packaging', severityRank: 5 },
  SERVER_CONFIG_CORRUPT: { id: 'server_config_corrupt', severityRank: 4 },
  KUBEJS_SCRIPT: { id: 'kubejs_script', severityRank: 3 },
  CREATE_CONTRAPTION: { id: 'create_contraption', severityRank: 3 },
  AE2_GRID: { id: 'ae2_grid', severityRank: 3 },
  MOD_MISSING_MIGRATION: { id: 'mod_missing_migration', severityRank: 3 },
  LOGGER_ERROR: { id: 'logger_error', severityRank: 1 },
};

const ERRORS_LIST = 'list.log.mod_errors';
const VANILLA_LIST = 'list.log.vanilla_loggers';
const MAX_PATTERN = 200;

// The items of list.log.mod_errors, by category, in list order. This file knows what each place means.
let slots = new Map();
// The built-in book's places, kept so a pack book that lacks a place the viewer reads can fall back to it.
let builtinSlots = null;
let vanillaPrefixes = [];
let vanillaTails = new Set();
let vanillaNames = new Set();

function parseError(item) {
  const p = typeof item === 'string' ? item.split(' ') : [];
  if (p.length < 3) return null;
  const category = p[0];
  const pattern = p.slice(2).join(' ');
  if (!pattern || category !== category.toLowerCase()) return null;
  if (!Object.values(ModErrorCategory).some((c) => c.id === category)) return null;
  if (p[1] === 'contains') return { category, mode: 'contains', text: pattern, re: null };
  if (p[1] !== 'regex' && p[1] !== 'regex-exact' && p[1] !== 'regex-error') return null;
  if (pattern.length > MAX_PATTERN) return null;
  try {
    return { category, mode: p[1], text: null, re: new RegExp(pattern, p[1] === 'regex-exact' ? '' : 'i') };
  } catch {
    return null;
  }
}

function readLists(lists, isBuiltin = false) {
  const errors = lists && Array.isArray(lists[ERRORS_LIST]) && lists[ERRORS_LIST].length ? lists[ERRORS_LIST] : null;
  const vanilla = lists && Array.isArray(lists[VANILLA_LIST]) && lists[VANILLA_LIST].length ? lists[VANILLA_LIST] : null;
  if (errors) {
    const map = new Map();
    for (const item of errors) {
      const e = parseError(item);
      if (!e) { console.warn(`${ERRORS_LIST}: "${item}" is not a usable item. The item is skipped.`); continue; }
      if (!map.has(e.category)) map.set(e.category, []);
      map.get(e.category).push(e);
    }
    if (isBuiltin) {
      builtinSlots = map;
    } else if (builtinSlots) {
      // Places are by position. A pack list that stops early (or leaves a category out) keeps the built-in places
      // after its last one, so the categories only the viewer reads do not switch off.
      for (const [category, items] of builtinSlots) {
        const own = map.get(category) || [];
        if (own.length < items.length) map.set(category, own.concat(items.slice(own.length)));
      }
    }
    slots = map;
  }
  if (vanilla) {
    const prefixes = [];
    const tails = new Set();
    const names = new Set();
    for (const item of vanilla) {
      const sp = typeof item === 'string' ? item.indexOf(' ') : -1;
      const kind = sp > 0 ? item.slice(0, sp) : '';
      const text = sp > 0 ? item.slice(sp + 1).toLowerCase() : '';
      if (!text || !['prefix', 'tail', 'name'].includes(kind)) { console.warn(`${VANILLA_LIST}: "${item}" is not a usable item. The item is skipped.`); continue; }
      if (kind === 'prefix') prefixes.push(text); else if (kind === 'name') names.add(text); else tails.add(text);
    }
    vanillaPrefixes = prefixes;
    vanillaTails = tails;
    vanillaNames = names;
  }
}

/**
 * Points the classifier at the lists of the rulebook this run uses. A missing or empty list keeps what is
 * loaded, so a pack book without these lists does not switch detection off (same as the Java side). A pack list
 * that has fewer places than the built-in one for a category keeps the built-in places after its own.
 */
export function useModErrors(lists) {
  readLists(lists);
}

// The built-in rulebook is the default, so the classifier works before any run has chosen a book.
try {
  const builtin = await loadBuiltinBundle();
  readLists(builtin && builtin.lists ? builtin.lists : null, true);
} catch {
  // No bundle next to the page: the classifier finds nothing until useModErrors is given lists.
}

function slot(category, n) {
  const list = slots.get(category.id);
  return list && n < list.length ? list[n] : null;
}

const MOD_PLACE = '\\{mod\\}';

// Place 6 of mod_load_failed with {mod} replaced by modRegex, run on one line. Null when the item is missing.
// One compiled expression per rulebook item and mod, as Java keeps in Item.withMod. The expressions carry no g or y
// flag, so sharing one across calls is safe.
const withModCache = new Map();

function matchWithMod(modRegex, line) {
  const e = slot(ModErrorCategory.MOD_LOAD_FAILED, 5);
  if (!e || !e.re) return null;
  const key = e.re.flags + '/' + e.re.source + '/' + modRegex;
  let re = withModCache.get(key);
  if (!re) {
    re = new RegExp(e.re.source.split(MOD_PLACE).join(modRegex), e.re.flags);
    withModCache.set(key, re);
  }
  return re.exec(line);
}

/**
 * True for the second line of a dependency message ("Currently, X is ..."): place 6 of mod_load_failed with any mod id
 * in the place of {mod}. Such a line belongs to the line above it, not to a logger.
 */
export function isDependencyContinuation(line) {
  return matchWithMod('[\\w.-]+', line) != null;
}

/**
 * What a dependency message says is installed for the mod: group 1 of place 6 on the first line of the text that has
 * it, else null. The caller reads place 7 (stateMeansNotInstalled) to tell "not installed".
 */
export function dependencyInstalledState(text, mod) {
  const quoted = String(mod).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  for (const ln of String(text || '').split(/\r?\n/)) {
    const m = matchWithMod(quoted, ln);
    if (m && m[1] != null) return m[1];
  }
  return null;
}

/** Place 7 of mod_load_failed: words that mean the needed mod is not installed. */
export function stateMeansNotInstalled(state) {
  return found(ModErrorCategory.MOD_LOAD_FAILED, 6, state);
}

// The same lines Java's isErrorLine counts: a regex-error item only counts on one of these.
function isErrorLine(line) {
  return line.includes('[ERROR]') || line.includes('[FATAL]') || line.includes('/ERROR]')
    || line.includes('/FATAL]') || line.includes('/ERROR/') || line.includes('Exception');
}

function found(category, n, line) {
  const e = slot(category, n);
  if (!e) return false;
  if (!e.re) return line.includes(e.text);
  if (e.mode === 'regex-error' && !isErrorLine(line)) return false;
  return e.re.test(line);
}

function exec(category, n, line) {
  const e = slot(category, n);
  if (!e || !e.re) return null;
  if (e.mode === 'regex-error' && !isErrorLine(line)) return null;
  return e.re.exec(line);
}

function namespaceFrom(line) {
  const e = slot(ModErrorCategory.REGISTRY_MISSING, 1);
  if (!e || !e.re) return null;
  const re = new RegExp(e.re.source, 'g' + e.re.flags);
  let m;
  while ((m = re.exec(line)) !== null) {
    if (!isVanillaNamespace(m[1])) return m[1];
  }
  return null;
}

// The table's namespace, else the missing key's. Vanilla is not a mod.
function lootTableOwner(line) {
  for (let n = 1; n <= 2; n++) {
    const m = exec(ModErrorCategory.LOOT_PARSE, n, line);
    if (m && !isVanillaNamespace(m[1])) return m[1];
  }
  return namespaceFrom(line);
}

/** True for a namespace that belongs to Minecraft or the loader, never to one mod (twin of ModErrorCategory.isVanillaNamespace). */
export function isVanillaNamespace(ns) {
  return ['minecraft', 'c', 'forge', 'neoforge', 'neoforged', 'common'].includes(String(ns == null ? '' : ns).trim().toLowerCase());
}

// The namespace of a resource id: the part before the colon, else "unknown" (twin of ModErrorCategory.namespaceOf).
function namespaceOf(id) {
  if (!id) return 'unknown';
  const colon = id.indexOf(':');
  if (colon <= 0) return 'unknown';
  const ns = id.slice(0, colon).trim();
  return isVanillaNamespace(ns) ? 'unknown' : ns;
}

function integrationMod(recipeId, installed = null) {
  if (!recipeId) return null;
  const lower = recipeId.toLowerCase();
  const path = lower.slice(lower.indexOf(':') + 1);
  const parts = path.split('/');
  const isFolderWord = (p) => p === 'integration' || p === 'compat';
  // The mod is the folder under the root (recipes/<mod>/...). A folder word there is not a mod: skip it and take the next.
  // The last part is the file name, never a mod.
  if (!parts.some((p, n) => n > 0 && n < parts.length - 1 && isFolderWord(p))) return null;
  let i = 1;
  while (i < parts.length && isFolderWord(parts[i])) i++;
  if (i >= parts.length - 1) return null;
  const name = parts[i];
  // LL4 #3: a known install list must contain the name.
  if (installedKnown(installed)) {
    const set = new Set([...installed].map((x) => String(x).toLowerCase()));
    if (set.size > 0 && !set.has(name)) return null;
  }
  return name;
}

function isVanillaLogger(modId) {
  return vanillaPrefixes.some((p) => modId.startsWith(p));
}

function installedKnown(installed) {
  return installed != null && typeof installed[Symbol.iterator] === 'function' && typeof installed !== 'string'
    && (installed.size === undefined ? [...installed].length > 0 : installed.size > 0);
}

/**
 * @returns {string|null} mod id or null when vanilla / ignore. With an installed set a logger name goes through the
 * resolver (a dotted one as a frame, a plain word as a word); a name that is no installed mod gives null. Without a
 * set the last segment is the mod id, as before.
 */
export function resolveLoggerModId(rawLogger, installed = null) {
  const tail = loggerTail(rawLogger);
  // A class of this name proves no mod by itself; with an installed set its package decides below.
  if (tail != null && !installedKnown(installed)) return vanillaNames.has(tail) ? null : tail;
  if (tail == null) return null;
  const raw = String(rawLogger).trim();
  // A dotted logger goes through the frame reader; its class name is never a candidate, but its first segment
  // names the mod when it is an installed non-library id and nothing else fits.
  return raw.includes('.') ? resolveLoggerFrame(raw, installed) : resolveWord(tail, installed);
}

function loggerTail(rawLogger) {
  if (!rawLogger || !String(rawLogger).trim()) return null;
  const full = String(rawLogger).trim().toLowerCase();
  if (isVanillaLogger(full) || vanillaNames.has(full)) return null;
  let tail = full;
  if (tail.includes('.')) tail = tail.slice(tail.lastIndexOf('.') + 1);
  if (vanillaTails.has(tail)) return null;
  if (isVanillaLogger(tail)) return null;
  return tail;
}

/**
 * @returns {{ category: object, primaryMod: string, relatedMod: string|null, recipeId: string|null }|null}
 */
export function classifyModErrorLine(line, installed = null) {
  const hit = classifyLine(line, installed);
  // The game and the loader are no mod, whatever place of the line the id was read from.
  return hit && isVanillaNamespace(hit.primaryMod) ? { ...hit, primaryMod: 'unknown' } : hit;
}

function classifyLine(line, installed) {
  if (!line || !line.trim()) return null;
  // A line a known-issue item takes is raised there (kind known.<id>), so it is not classified twice.
  if (takesLine(line)) return null;

  if (
    line.includes('dev.mcstatus.watchtower.core.report.engine.ReportEngine')
    || line.includes('dev.mcstatus.watchtower.core.report.ReportEngine')
  ) {
    return { category: ModErrorCategory.ENGINE_PACKAGING, primaryMod: 'watchtower', relatedMod: null, recipeId: null };
  }

  // CA-04: SERVER config load failure (log line form)
  if (found(ModErrorCategory.SERVER_CONFIG_CORRUPT, 0, line) && found(ModErrorCategory.SERVER_CONFIG_CORRUPT, 1, line)) {
    const serverToml = exec(ModErrorCategory.SERVER_CONFIG_CORRUPT, 2, line);
    let modId = serverToml ? serverToml[1].replace(/[,.]+$/, '').trim() : namespaceFrom(line);
    return {
      category: ModErrorCategory.SERVER_CONFIG_CORRUPT,
      primaryMod: modId || 'unknown',
      relatedMod: null,
      recipeId: null,
    };
  }

  const provided = exec(ModErrorCategory.MOD_CORRUPT, 0, line);
  if (provided && found(ModErrorCategory.MOD_CORRUPT, 1, line)) {
    // A missing access transformer means a build made for another version of a parent mod, not a damaged jar.
    const category = found(ModErrorCategory.MOD_VERSION_MISMATCH, 0, line)
      ? ModErrorCategory.MOD_VERSION_MISMATCH
      : ModErrorCategory.MOD_CORRUPT;
    return { category, primaryMod: provided[1].trim(), relatedMod: null, recipeId: null };
  }

  if (found(ModErrorCategory.MOD_LOAD_FAILED, 0, line)) {
    const mod = exec(ModErrorCategory.MOD_LOAD_FAILED, 1, line);
    const modId = mod ? mod[1].trim() : namespaceFrom(line);
    return { category: ModErrorCategory.MOD_LOAD_FAILED, primaryMod: modId || 'unknown', relatedMod: null, recipeId: null };
  }

  const recipe = exec(ModErrorCategory.RECIPE_FORMAT, 0, line);
  if (recipe) {
    const recipeId = recipe[1].trim();
    const owner = namespaceOf(recipeId);
    const related = integrationMod(recipeId, installed);
    let cat = related ? ModErrorCategory.RECIPE_COMPAT : ModErrorCategory.RECIPE_FORMAT;
    if (found(ModErrorCategory.RECIPE_MISSING_ITEM, 1, line) || found(ModErrorCategory.RECIPE_MISSING_ITEM, 2, line)) {
      cat = ModErrorCategory.RECIPE_MISSING_ITEM;
    }
    return { category: cat, primaryMod: owner, relatedMod: related, recipeId };
  }

  const unknown = exec(ModErrorCategory.RECIPE_MISSING_ITEM, 0, line);
  if (unknown) {
    const itemId = unknown[1].trim();
    return { category: ModErrorCategory.RECIPE_MISSING_ITEM, primaryMod: namespaceOf(itemId), relatedMod: null, recipeId: itemId };
  }

  if (found(ModErrorCategory.REGISTRY_MISSING, 0, line)) {
    const ns = namespaceFrom(line);
    return { category: ModErrorCategory.REGISTRY_MISSING, primaryMod: ns || 'unknown', relatedMod: null, recipeId: null };
  }

  if (found(ModErrorCategory.LOOT_PARSE, 0, line)) {
    const ns = lootTableOwner(line);
    return { category: ModErrorCategory.LOOT_PARSE, primaryMod: ns || 'unknown', relatedMod: null, recipeId: null };
  }

  if (found(ModErrorCategory.RECIPE_FORMAT, 1, line)) {
    const ser = exec(ModErrorCategory.RECIPE_FORMAT, 2, line);
    const missing = ser && !isVanillaNamespace(ser[1]) ? ser[1] : (ser ? null : namespaceFrom(line));
    return { category: ModErrorCategory.RECIPE_FORMAT, primaryMod: missing || 'unknown', relatedMod: null, recipeId: null };
  }

  // G-09 / G-15 tech categories. The viewer tests them as "an error line, then the mod words, then the problem
  // words" (Java tests one pattern with regex-error), so it reads places 2 and 3 of these categories and place 3 of
  // logger_error for the error line. The control flow differs from Java; every string and pattern is in the list.
  const hasErrorGate = found(ModErrorCategory.LOGGER_ERROR, 2, line);

  // A debug line or a warning about a KubeJS class is no script error, so the game's own line decides.
  if (hasErrorGate && found(ModErrorCategory.KUBEJS_SCRIPT, 0, line) && found(ModErrorCategory.KUBEJS_SCRIPT, 1, line)) {
    return { category: ModErrorCategory.KUBEJS_SCRIPT, primaryMod: 'kubejs', relatedMod: null, recipeId: null };
  }

  if (hasErrorGate
    && found(ModErrorCategory.CREATE_CONTRAPTION, 1, line)
    && found(ModErrorCategory.CREATE_CONTRAPTION, 2, line)) {
    return { category: ModErrorCategory.CREATE_CONTRAPTION, primaryMod: 'create', relatedMod: null, recipeId: null };
  }

  if (hasErrorGate
    && found(ModErrorCategory.AE2_GRID, 1, line)
    && found(ModErrorCategory.AE2_GRID, 2, line)) {
    return { category: ModErrorCategory.AE2_GRID, primaryMod: 'ae2', relatedMod: null, recipeId: null };
  }

  if (found(ModErrorCategory.MOD_MISSING_MIGRATION, 0, line)) {
    // The mod on the line is the one that is not installed any more, so only a namespace is named (as in Java).
    return { category: ModErrorCategory.MOD_MISSING_MIGRATION, primaryMod: namespaceFrom(line) || 'unknown', relatedMod: null, recipeId: null };
  }

  // A mod that needs another mod. It reads before the logger place: the same line also carries the logger tag, and the
  // dependency answer is the better one. Java has no such place; the viewer reads places 3 to 7 of mod_load_failed.
  // Only the loader's own line says it: chat, command output and a quote have the same words.
  if (found(ModErrorCategory.MOD_LOAD_FAILED, 2, line) && found(ModErrorCategory.MOD_LOAD_FAILED, 3, line)
      && isLoaderLine(line)) {
    const req = exec(ModErrorCategory.MOD_LOAD_FAILED, 4, line);
    // "1.0 or above, and below 2.0": the part that is read says nothing about the upper end, so no version is advised.
    if (req && /^\s*,/.test(line.slice(req.index + req[0].length))) {
      return { category: ModErrorCategory.MOD_LOAD_FAILED, primaryMod: req[1], relatedMod: null, recipeId: null };
    }
    if (req) {
      // The required mod is missing or too old, not failing to load itself,
      // so it is carried as a dependency instead of a second failing mod.
      const dependency = { mod_id: req[2].toLowerCase() };
      if (req[3]) dependency.min_version = req[3];
      const nowItem = slot(ModErrorCategory.MOD_LOAD_FAILED, 5);
      const now = nowItem && nowItem.re
        ? new RegExp(nowItem.re.source.replace('\\{mod\\}', req[2].replace(/[.*+?^${}()|[\]\\]/g, '\\$&')), nowItem.re.flags).exec(line)
        : null;
      if (now) dependency.installed = found(ModErrorCategory.MOD_LOAD_FAILED, 6, now[1]) ? null : now[1].replace(/[.,;]+$/, '');
      return { category: ModErrorCategory.MOD_LOAD_FAILED, primaryMod: req[1], relatedMod: null, recipeId: null, dependency };
    }
  }

  // The second line of a dependency message ("Currently, X is ...") is part of the line above it, not an error. A line
  // that carries the whole message was read above.
  if (isDependencyContinuation(line)
      && !(found(ModErrorCategory.MOD_LOAD_FAILED, 2, line) && found(ModErrorCategory.MOD_LOAD_FAILED, 3, line))) return null;

  if (line.includes('[ERROR]') || line.includes('[FATAL]') || line.includes('/ERROR]') || line.includes('/FATAL]')) {
    // A mixin that failed to apply blames the mod that owns it. The mixin logger itself is not a mod.
    const mixin = exec(ModErrorCategory.LOGGER_ERROR, 3, line);
    if (mixin) {
      // With an installed list, an owner that is not on it is not shown as a named mod.
      const owner = installedKnown(installed) ? resolveWord(String(mixin[1]).toLowerCase(), installed) : mixin[1];
      return { category: ModErrorCategory.LOGGER_ERROR, primaryMod: owner || 'unknown', relatedMod: null, recipeId: null };
    }
    if (found(ModErrorCategory.LOGGER_ERROR, 4, line)) {
      return { category: ModErrorCategory.LOGGER_ERROR, primaryMod: 'unknown', relatedMod: null, recipeId: null };
    }
    const logMod = exec(ModErrorCategory.LOGGER_ERROR, 0, line);
    if (logMod) {
      const modId = resolveLoggerModId(logMod[2], installed);
      if (modId) {
        return { category: ModErrorCategory.LOGGER_ERROR, primaryMod: modId, relatedMod: null, recipeId: null };
      }
    }
    // NeoForge style: [Server thread/ERROR] [modid/]:
    const neo = exec(ModErrorCategory.LOGGER_ERROR, 1, line);
    if (neo) {
      const modId = resolveLoggerModId(neo[1].trim(), installed);
      if (modId && !isVanillaNamespace(modId)) {
        return { category: ModErrorCategory.LOGGER_ERROR, primaryMod: modId, relatedMod: null, recipeId: null };
      }
    }
  }

  return null;
}

/**
 * True for a mod-log row that holds client-class lines only: the unnamed client_noise row, or a named row whose every
 * category is client_on_server. The sites that treat client noise as harmless share this test.
 */
export function isClientOnlyRow(row) {
  if (row == null || typeof row !== 'object') return false;
  if (row.mod_id === 'client_noise') return true;
  const cats = row.by_category;
  if (cats == null || typeof cats !== 'object') return false;
  const keys = Object.keys(cats);
  return keys.length > 0 && keys.every((k) => k === ModErrorCategory.CLIENT_ON_SERVER.id);
}

// The reasons of a data error, cut with place 9 of recipe_format.
function splitReasons(text) {
  const e = slot(ModErrorCategory.RECIPE_FORMAT, 8);
  return e && e.re ? text.split(e.re) : [text];
}

// True for a dependency line of the loader: its own record, or a line under one.
function isLoaderLine(line) {
  return !isRecordStart(line) || found(ModErrorCategory.LOGGER_ERROR, 9, line.slice(0, 4096));
}

/** What an error record of the game, the loader or Mixin says, or null when the line is no such record. */
export function gameMessage(line) {
  const head = exec(ModErrorCategory.LOGGER_ERROR, 5, line) ?? exec(ModErrorCategory.LOGGER_ERROR, 6, line);
  return head ? line.slice(head.index + head[0].length) : null;
}

// True for an error record of the game, the loader or Mixin, and for a line that starts no record (an exception line).
function isProven(line) {
  if (!isRecordStart(line)) return true;
  // The record must start with the words itself: the game also logs what a player or a mod said.
  const message = gameMessage(line);
  if (message == null) return false;
  return found(ModErrorCategory.LOGGER_ERROR, 7, message) || found(ModErrorCategory.LOGGER_ERROR, 8, message);
}

/** Lines a client-class line may wait for its stack frame (LogKnownIssues.NEAR_LINES). */
const FRAME_WAIT = 40;
/** Most client-class lines waiting at once; the oldest is counted as unnamed when more come. */
// A guard only: each wait lasts at most NEAR_LINES (40) lines and a record start closes it, so in practice fewer than
// about 40 lines wait at once.
const MAX_WAITING = 50;

/**
 * Port of ModLogAnalyzer.java. Each line the client-on-server known-issue item takes counts once: on the mod its next
 * mod stack frame names when that mod is installed, else on the client_noise entry. With no installed set the line
 * counts on client_noise at once, as the old string check did. installed: Set of lower-case ids, optional.
 */
export function aggregateModLogErrors(lines, installed = null) {
  const byMod = new Map();
  const known = installedKnown(installed);
  const idSet = known ? new Set([...installed].map((x) => String(x).toLowerCase())) : null;
  const waiting = [];

  function record(modId, hit, line) {
    if (!byMod.has(modId)) byMod.set(modId, { mod_id: modId, total: 0, by_category: {}, samples: [], top_recipes: [], recipeSeen: new Set(), proven: new Set() });
    const stats = byMod.get(modId);
    stats.total++;
    const cat = hit.category.id;
    stats.by_category[cat] = (stats.by_category[cat] || 0) + 1;
    if (hit.recipeId && stats.recipeSeen.size < 5 && !stats.recipeSeen.has(hit.recipeId)) {
      stats.recipeSeen.add(hit.recipeId);
      stats.top_recipes.push(hit.recipeId);
    }
    if (stats.samples.length < 3) {
      let sample = redactLine(line.trim());
      if (sample.length > 200) sample = sample.slice(0, 200);
      if (!stats.samples.includes(sample)) stats.samples.push(sample);
    }
    if (hit.dependency) {
      if (!stats.dependencies) stats.dependencies = new Map();
      const prev = stats.dependencies.get(hit.dependency.mod_id) || {};
      stats.dependencies.set(hit.dependency.mod_id, { ...prev, ...hit.dependency });
    }
  }

  // "Currently, X is not installed" can come on its own line after "Mod Y requires X 1.3 or above".
  // The words come from mod_load_failed places 5 and 6 of list.log.mod_errors, the same ones the single-line path reads.
  // Place 5 names the needed mod as {mod}; here any mod id is taken, so {mod} becomes a group and the state is group 2.
  function noteInstalled(line) {
    const nowItem = slot(ModErrorCategory.MOD_LOAD_FAILED, 5);
    if (!nowItem || !nowItem.re) return;
    const now = new RegExp(nowItem.re.source.replace('\\{mod\\}', '(\\w+)'), nowItem.re.flags).exec(line);
    if (!now || !isLoaderLine(line)) return;
    const dep = now[1].toLowerCase();
    for (const stats of byMod.values()) {
      const d = stats.dependencies?.get(dep);
      if (d && !('installed' in d)) d.installed = found(ModErrorCategory.MOD_LOAD_FAILED, 6, now[2]) ? null : now[2].replace(/[.,;]+$/, '');
    }
  }

  const CLIENT_HIT = { category: ModErrorCategory.CLIENT_ON_SERVER };

  // A new record ends every wait: only a captured id can still name the mod then, a frame cannot.
  function settleWaiting(line) {
    // The same answer for every waiting line, so the match runs once.
    const near = nearOfItem('client-on-server', line, installed);
    const recordStart = isRecordStart(line);
    const takes = near.matched && !recordStart;
    for (let i = 0; i < waiting.length;) {
      const w = waiting[i];
      w.left--;
      if (takes) {
        record(near.mod == null ? 'client_noise' : near.mod, CLIENT_HIT, w.line);
        waiting.splice(i, 1);
      } else if (recordStart || w.left <= 0) {
        record('client_noise', CLIENT_HIT, w.line);
        waiting.splice(i, 1);
      } else i++;
    }
  }

  for (const line of lines) {
    noteInstalled(line);
    if (known && waiting.length) settleWaiting(line);
    if (takesItemLine('client-on-server', line)) {
      if (!known) record('client_noise', CLIENT_HIT, line);
      else {
        if (waiting.length >= MAX_WAITING) record('client_noise', CLIENT_HIT, waiting.shift().line);
        waiting.push({ line, left: FRAME_WAIT });
      }
    }
    const hit = classifyModErrorLine(line, known ? installed : null);
    if (!hit) continue;
    let modId = hit.primaryMod;
    if (!modId || modId === 'unknown') {
      continue;
    }
    record(modId, hit, line);
    if (hit.relatedMod) record(hit.relatedMod, hit, line);
    const cause = readCause(hit.category.id, line, (id, n, text) => exec({ id }, n, text), splitReasons, idSet);
    const config = hit.category === ModErrorCategory.SERVER_CONFIG_CORRUPT ? exec(hit.category, 3, line.slice(0, 4096)) : null;
    const proven = statesAFact(hit.category.id) && (hit.dependency != null || isProven(line.slice(0, 4096)));
    for (const id of [modId, hit.relatedMod]) {
      const stats = id ? byMod.get(id) : null;
      if (!stats) continue;
      addCause(stats, cause);
      if (proven) stats.proven.add(hit.category.id);
      if (config && proven) stats.config_file = config[1];
    }
  }

  for (const w of waiting) record('client_noise', CLIENT_HIT, w.line);
  waiting.length = 0;

  const sorted = [...byMod.values()]
    .sort((a, b) => b.total - a.total)
    .slice(0, 25);

  return sorted.map((s) => {
    const row = { mod_id: s.mod_id, total: s.total, by_category: s.by_category };
    if (s.samples[0]) row.sample_line = s.samples[0];
    if (s.top_recipes.length) row.top_recipes = s.top_recipes;
    if (idSet?.has(String(s.mod_id).toLowerCase())) row.mod_loaded = true;
    if (s.data_files) row.data_files = s.data_files;
    if (s.data_files_over) row.data_files_over = true;
    if (s.data_files_over_count) row.data_files_over_count = s.data_files_over_count;
    if (s.config_file) row.config_file = s.config_file;
    const unproven = Object.keys(s.by_category).filter((id) => statesAFact(id) && !s.proven.has(id));
    if (unproven.length) row.unproven = unproven;
    if (s.dependencies?.size) row.missing_dependencies = [...s.dependencies.values()];
    return row;
  });
}
