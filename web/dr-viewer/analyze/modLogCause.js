/**
 * Twin of ModLogCause.java (LL4 task 14): what a mod-log row says. A recipe or loot table error names the file and often
 * the id that the server does not have. Only ids are kept, never the text of the line. The patterns are places of
 * list.log.mod_errors, read by modErrorCategory.js.
 */
import { format } from './rulebook/formatter.js';

const DATA = new Set(['recipe_format', 'recipe_compat', 'recipe_missing_item', 'loot_parse']);
const VANILLA = new Set(['minecraft', 'c', 'forge', 'neoforge', 'neoforged', 'common']);
const SCRIPTS = new Set(['kubejs', 'crafttweaker']);
const PREFIX = 'text.dradvice.';
const COMMON_PREFIX = 'text.common.';
const LINE_CAP = 4096;
/** Most files kept per row. */
const MAX_FILES = 40;
/** Most file names in a sentence. */
const MAX_NAMES = 3;

/** Categories whose sentence states a fact, so the line must be a record of the game or the loader. */
const STATED = new Set(['mod_load_failed', 'mod_corrupt', 'mod_version_mismatch', 'server_config_corrupt']);

export const statesAFact = (categoryId) => STATED.has(categoryId);
/** True when the advice row and the issue row say the words of this file. A client-class row has its own words. */
export const tells = (categoryId) => categoryId !== 'client_on_server';

function namespace(id) {
  const at = String(id ?? '').indexOf(':');
  return at < 0 ? '' : id.slice(0, at).toLowerCase();
}

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** The day of a record as 2026-12-01, or '' when the record has none. */
function dayOf(line) {
  const m = /^\[(\d{2})([A-Z][a-z]{2})(\d{4}) /.exec(line);
  const month = m ? MONTHS.indexOf(m[2]) + 1 : 0;
  return month ? `${m[3]}-${String(month).padStart(2, '0')}-${m[1]}` : '';
}

const newest = (a, b) => ((a ?? '') >= (b ?? '') ? a ?? '' : b);

const words = (path) => path.replace(/[_/]/g, ' ');

/** The text without what stands in double quotes or braces: that is content of the file. open: it ended inside one. */
export function outside(text) {
  let out = '';
  let depth = 0;
  let quoted = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quoted) {
      if (ch === '\\') i++;
      else if (ch === '"') quoted = false;
    } else if (ch === '"') quoted = true;
    else if (ch === '{') depth++;
    else if (ch === '}') { if (depth > 0) depth--; } else if (depth === 0) out += ch;
  }
  return { text: out, open: quoted || depth > 0 };
}

/**
 * The file of a data error record and what the record proves about it, else null.
 * @param {(category: string, n: number, text: string) => RegExpExecArray|null} match place n (from 0) of a category, run on a text
 * @param {(text: string) => string[]} split the reasons of a text
 * @param {Set<string>|null} installed lower-case ids of the installed mods, null when not known
 */
export function readCause(categoryId, rawLine, match, split, installed) {
  if (!DATA.has(categoryId)) return null;
  const line = rawLine.slice(0, LINE_CAP);
  const cut = rawLine.length > LINE_CAP;
  const out = {};
  let rest;
  const recipe = match('recipe_format', 3, line);
  const other = recipe ? null : match('loot_parse', 3, line);
  if (recipe) {
    rest = line.slice(recipe.index + recipe[0].length);
    const id = match('recipe_format', 4, rest);
    if (!id) return null;
    out.kind = 'recipe';
    out.file = id[1];
    rest = rest.slice(id[0].length);
  } else if (other) {
    rest = line.slice(other.index + other[0].length);
    const id = match('loot_parse', 4, rest);
    if (!id) return null;
    out.kind = words(id[1]);
    out.file = id[2];
    rest = rest.slice(id[0].length);
  } else return null;
  const day = dayOf(line);
  if (day) out.day = day;
  const has = (ns) => (installed ? installed.has(ns) : undefined);
  const own = has(namespace(out.file));
  if (own !== undefined) out.file_mod = own;

  const text = outside(rest.replace(/^(?:[\w$]+\.)*Json\w*(?:Exception|Error): ?/, ''));
  const reasons = split(text.text).map((s) => s.trim()).filter(Boolean);
  if (cut && !text.open) reasons.pop();
  for (const r of reasons) {
    let m = null;
    let kind = '';
    let id = '';
    if ((m = match('recipe_missing_item', 3, r)) || (m = match('recipe_missing_item', 4, r))) [, kind, id] = m;
    else if ((m = match('recipe_missing_item', 5, r))) [, kind, id] = m[1] === 'element' ? [0, 'entry', m[2]] : m;
    else if ((m = match('recipe_missing_item', 6, r))) [kind, id] = ['item', m[1]];
    else continue;
    out.missing_kind = words(kind);
    out.missing = id.replace(/[.]+$/, '');
    const ns = namespace(out.missing);
    const there = VANILLA.has(ns) ? undefined : has(ns);
    if (there !== undefined) out.missing_mod = there;
    return out;
  }
  const part = reasons.length === 1 ? match('recipe_format', 5, reasons[0]) : null;
  if (part) out.part = part[1];
  else if (reasons.some((r) => match('recipe_format', 7, r))) out.exception = true;
  else if (reasons.length && reasons.every((r) => match('recipe_format', 6, r))) out.form = true;
  return out;
}

// A missing id says more than the other reasons, and any reason more than none.
const saysWhy = (c) => ('missing' in c ? 3 : 'part' in c || 'form' in c ? 2 : 'exception' in c ? 1 : 0);

/** Adds the cause of one line to the files of a row. One file stands once, with the reason that says most. */
export function addCause(row, cause) {
  if (!cause) return;
  if (!row.data_files) row.data_files = [];
  const at = row.data_files.findIndex((f) => f.kind === cause.kind && f.file === cause.file);
  if (at >= 0) {
    const day = newest(row.data_files[at].day, cause.day);
    if (saysWhy(cause) > saysWhy(row.data_files[at])) row.data_files[at] = { ...cause };
    if (day) row.data_files[at].day = day;
  } else if (row.data_files.length < MAX_FILES) row.data_files.push({ ...cause });
  else {
    row.data_files_over = true;
    // Past the cap a file counts once, however often the log names it. The set stays on the working row only.
    const seen = (row.data_files_over_seen ??= new Set());
    const key = `${cause.kind}|${cause.file}`;
    if (!seen.has(key)) {
      seen.add(key);
      row.data_files_over_count = (row.data_files_over_count ?? 0) + 1;
    }
  }
}

function files(categoryId, row) {
  return DATA.has(categoryId) && Array.isArray(row?.data_files) ? row.data_files.filter((f) => f && typeof f.file === 'string') : [];
}

function reasonName(f) {
  return f.missing ? 'missing' : f.part ? 'part' : f.form ? 'form' : f.exception ? 'exception' : 'none';
}

function dataWords(say, list, over, total = list.length) {
  // With the day of the newest line, so the sentence does not say that the file still fails.
  const day = list.reduce((a, f) => newest(a, f.day), '');
  const dated = (why, name) => (day ? `${why} ${say(name, { day })}` : why);
  const value = (f) => ({
    kind: f.kind,
    file: f.file,
    missing_kind: f.missing_kind ?? '',
    missing: f.missing ?? '',
    missing_mod: namespace(f.missing),
    part: f.part ?? '',
    file_mod: namespace(f.file),
  });
  const first = list[0];
  const v = value(first);
  const ns = v.file_mod;
  const loaded = first.file_mod === true && !VANILLA.has(ns) && !SCRIPTS.has(ns);
  const reason = reasonName(first);
  const missingStep = () => {
    if (VANILLA.has(v.missing_mod)) return null;
    if (SCRIPTS.has(v.missing_mod)) return say('data_step_script', v);
    if (!('missing_mod' in first)) return say('data_step_check', v);
    return say(first.missing_mod ? 'data_step_match' : 'data_step_add', v);
  };
  if (list.length === 1 && !over) {
    let second;
    if (reason === 'missing') second = missingStep() ?? say('data_step_game', v);
    else second = say((reason === 'form' || reason === 'part') && loaded ? 'data_step_form' : 'data_step_line', v);
    return {
      why: dated(say(`data_why_${reason}`, v), 'data_day'),
      steps: [say('data_step_ok', v), second, say(VANILLA.has(ns) ? 'data_step_from_game' : SCRIPTS.has(ns) ? 'data_step_from_script'
        : loaded ? 'data_step_from' : 'data_step_from_any', v)],
    };
  }
  const shown = list.slice(0, MAX_NAMES).map((f) => f.file).join(', ');
  const more = list.length - MAX_NAMES;
  const names = more > 0 ? say('data_names_more', { names: shown, more }) : shown;
  const same = !over && list.every((f) => reasonName(f) === reason && f.missing === first.missing && f.missing_kind === first.missing_kind && f.part === first.part);
  const all = { ...v, count: over ? Math.max(total, list.length) : list.length, names: over ? shown : names };
  let second;
  if (same) second = (reason === 'missing' ? missingStep() : null) ?? say('data_step_lines', {});
  else second = say('data_step_mixed', {});
  const oneNamespace = loaded && list.every((f) => namespace(f.file) === ns);
  return {
    why: dated(say(over ? 'data_many_over' : same ? `data_many_${reason}` : 'data_many_mixed', all), 'data_day_many'),
    steps: [say('data_step_ok_many', {}), second, say(oneNamespace ? 'data_step_from_many' : 'data_step_from_many_any', v)],
  };
}

const GROUP = { mod_load_failed: 'load', mod_version_mismatch: 'version', mod_corrupt: 'corrupt', server_config_corrupt: 'config', engine_packaging: 'engine', kubejs_script: 'kubejs', logger_error: 'error' };

/** The sentence and the three steps of a row, or null when the book has no such sentences. */
export function rowWords(text, modId, categoryId, row, quiet = false) {
  if (!text || !Object.hasOwn(text, `${PREFIX}data_many_mixed`)) return null;
  const say = (name, values) => format(text[PREFIX + name] ?? PREFIX + name, values);
  const list = files(categoryId, row);
  if (list.length) return dataWords(say, list, row.data_files_over === true, list.length + (row.data_files_over_count ?? 0));
  const v = { mod: modId, file: row?.config_file ?? '' };
  const unproven = Array.isArray(row?.unproven) && row.unproven.includes(categoryId);
  const group = unproven ? 'line' : GROUP[categoryId] ?? 'line';
  if (quiet && group === 'version') {
    return { why: say('why_version_mismatch_alone', v), steps: [say('log_step_ok', v), say('log_step_keep', v), say('fix_version_mismatch_alone', v)] };
  }
  // The loader names the mod itself on these lines. Any other name can be the front of an id.
  const named = row?.mod_loaded === true || group === 'corrupt' || group === 'version';
  const author = say(named ? 'log_step_author' : 'log_step_ask', v);
  const match = say(named ? 'log_step_match' : 'log_step_match_any', v);
  let steps;
  if (group === 'load') steps = [say('log_step_load', v), match, author];
  else if (group === 'version') steps = [say('log_step_look_backup', v), match, author];
  else if (group === 'corrupt') steps = [say('log_step_corrupt', v), match, author];
  else if (group === 'config') {
    steps = v.file ? [say('log_step_config', v), say('log_step_config_move', v), say('log_step_config_again', v)]
      : [say('log_step_config_read', v), say('log_step_config_none', v), say('log_step_config_fix', v)];
  } else if (group === 'engine') steps = [say('log_step_backup', v), say('mod_fix_engine_packaging', v), say('log_step_start', v)];
  else if (group === 'kubejs') steps = [say('log_step_look', v), say('log_step_kubejs', v), say('log_step_ok', v)];
  else steps = [say('log_step_look', v), say('log_step_ok', v), author];
  // The engine row has one sentence for the issue and the advice.
  if (group === 'engine') return { why: format(text[`${COMMON_PREFIX}engine_packaging_why`], v), steps };
  return { why: say(group === 'config' && v.file ? 'log_why_config_file' : `log_why_${group}`, v), steps };
}

// ---------------------------------------------------------------- the rows of one mod

/** The counts of a row. Lines that an older version counted in the total only belong to the top category. */
function counts(row) {
  const out = { ...(row.by_category ?? {}) };
  const counted = Object.values(out).reduce((a, n) => a + Number(n), 0);
  const total = row.total ?? 1;
  if (row.top_category && total > counted) out[row.top_category] = total - counted + (out[row.top_category] ?? 0);
  return out;
}

const isUnproven = (row, id) => Array.isArray(row.unproven) && row.unproven.includes(id);

/** The counts of a row without the categories that no line proves. */
export function provenCounts(row) {
  return Object.fromEntries(Object.entries(counts(row)).filter(([id]) => !isUnproven(row, id)));
}

/**
 * The category a row is told with, in all places. What is proven goes first. A serious category leads, the most serious one
 * first. Else the one with the most lines leads. An access transformer line is serious only beside other errors, so it
 * leads by its lines. Twin of ModLogCause.leading. categories: the categories in the order of the engine.
 */
export function leading(row, categories) {
  const lead = (cats) => {
    let best = null;
    let bestSerious = -1;
    let bestCount = 0;
    for (const cat of categories) {
      const count = Number(cats[cat.id] ?? 0);
      if (!(count > 0)) continue;
      const serious = cat.severityRank >= 4 && cat.id !== 'mod_version_mismatch' ? cat.severityRank : 0;
      if (!best || serious > bestSerious || (serious === bestSerious
        && (count > bestCount || (count === bestCount && cat.severityRank > best.severityRank)))) {
        best = cat;
        bestSerious = serious;
        bestCount = count;
      }
    }
    return best;
  };
  return lead(provenCounts(row)) ?? lead(counts(row));
}

/** A mod has one row. Client-class rows stay as they are. Twin of ModLogCause.oneRowPerMod. */
export function oneRowPerMod(rows, categories, isClientOnly) {
  const byMod = new Map();
  for (const row of rows ?? []) {
    if (!row || typeof row !== 'object') continue;
    const key = !row.mod_id || isClientOnly(row) ? `#${byMod.size}` : `m${row.mod_id}`;
    if (!byMod.has(key)) byMod.set(key, []);
    byMod.get(key).push(row);
  }
  return [...byMod.values()].map((list) => (list.length === 1 ? list[0] : oneRow(list, categories)));
}

function oneRow(rows, categories) {
  const seen = (r) => r.last_seen_epoch ?? 0;
  const order = [...rows].sort((a, b) => seen(a) - seen(b));
  const out = { ...order[0] };
  for (const row of order.slice(1)) {
    const a = counts(out);
    const b = counts(row);
    const open = (r, c, id) => isUnproven(r, id) || !(id in c);
    const ids = [...new Set([...Object.keys(a), ...Object.keys(b)])];
    const unproven = ids.filter((id) => open(out, a, id) && open(row, b, id));
    const files = { data_files: (out.data_files ?? []).map((f) => ({ ...f })) };
    // The newer row says more about a file than the older one.
    for (const f of row.data_files ?? []) {
      const at = files.data_files.findIndex((g) => g.kind === f.kind && g.file === f.file);
      if (at >= 0) files.data_files[at] = { ...f, ...(newest(files.data_files[at].day, f.day) ? { day: newest(files.data_files[at].day, f.day) } : {}) };
      else addCause(files, f);
    }
    out.by_category = Object.fromEntries(ids.map((id) => [id, Number(a[id] ?? 0) + Number(b[id] ?? 0)]));
    out.total = (out.total ?? 1) + (row.total ?? 1);
    delete out.unproven;
    if (unproven.length) out.unproven = unproven;
    if (files.data_files.length) out.data_files = files.data_files;
    if (row.data_files_over || files.data_files_over) out.data_files_over = true;
    const over = (out.data_files_over_count ?? 0) + (row.data_files_over_count ?? 0) + (files.data_files_over_count ?? 0);
    if (over) out.data_files_over_count = over;
    for (const key of ['config_file', 'mod_loaded']) if (key in row) out[key] = row[key];
    if (seen(row) > seen(out)) out.last_seen_epoch = row.last_seen_epoch;
    if (!row.boot_only) delete out.boot_only;
    if (row.missing_dependencies) out.missing_dependencies = [...(out.missing_dependencies ?? []), ...row.missing_dependencies];
  }
  const lead = leading(out, categories);
  if (lead) {
    out.top_category = lead.id;
    for (const row of order) {
      if (leading(row, categories) !== lead) continue;
      for (const key of ['sample_line', 'sample_lines', 'top_recipes']) if (key in row) out[key] = row[key];
    }
  }
  return out;
}
