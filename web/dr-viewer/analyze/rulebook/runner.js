/**
 * Rulebook runner for the DR viewer. A line-for-line twin of the Java classes in
 * watchtower-core/.../core/rulebook: Rule.fromNode (reading a rule), Cond (the tests), RuleRunner (order,
 * budget, findings), SafeRegex (the time-limited regex) and RuleTestHook.factsFrom (typing facts).
 * The Java files are the authority; this file copies them and adds no behaviour of its own, except the
 * differences listed at the bottom of this comment.
 *
 * Only new-format rules are run. Old-format crash rules are converted to new format before they get into
 * a bundle, so the compileLegacy, compileGuarded and engineDifference paths of the Java do not exist here.
 *
 * run(bundle, facts, limits, nowNanos?, opts?) gives { findings, skipped, partial }.
 *   bundle   the rulebook bundle JSON: { id, version, limits, lists, text, facts: [{ name, type, ... }],
 *            rules: [{ file, rule }] }
 *   facts    plain object of fact name to value, already typed (see typeFacts)
 *   limits   plain limit names to numbers (for example { mspt_limit: 90 }); they win over bundle.limits
 *   nowNanos () => bigint, a monotonic clock in nanoseconds (default: performance.now())
 *   opts     { budget?: { perRegexMs, perScanMs, maxInputBytes }, scope?: { minecraft, loader, watchtower },
 *              source?: 'BUILTIN' | 'OFFICIAL' | 'LOCAL' (default 'OFFICIAL') }
 *
 * Differences from the Java, each on purpose:
 *  - The regex time limit is checked after each window search, not during it (see findRegex).
 *  - The JSON number 1.0 reads as 1 (JSON.parse), so text taken from such a number shows "1".
 */
import { RE2JS } from '../../vendor/re2js/re2js.esm.js';
import { compare } from './versionCompare.js';
import { format } from './formatter.js';
import { number } from './decimal.js';

/** Same numbers as the Java RunLimits the DR path uses. */
export const RUN_BUDGET = Object.freeze({ perRegexMs: 100, perScanMs: 2000, maxInputBytes: 262144 });

const MAX_TIMEOUTS = 3;

/**
 * The highest severity a rule that is not built-in may show, per shows_on. null means that kind has no
 * severity (a crash result), so nothing is capped. Twin of SeverityCeiling.forKind in watchtower-core.
 */
export const SEVERITY_CEILING = Object.freeze({
  crashes: null, issues: 'warning', insights: 'warning', advice: 'warning' });
const MAX_DEPTH = 30;
const MAX_VALUE_CHARS = 200;
const MAX_PATTERN_CHARS = 500;
const MAX_FIELD_CHARS = 256 * 1024;
const LONG_MAX_HALF = 9223372036854775807n / 2n;
const MODS_INSTALLED = 'mods.installed_ids';
const MODS_VERSIONS = 'mods.installed_versions';
const OPERATORS = new Set(['equals', 'not_equals', 'contains', 'starts_with', 'at_least', 'at_most', 'above',
  'below', 'between', 'in', 'regex', 'present']);
const INLINE_FLAGS = /\(\?(?:[imsU]+(?:-[imsU]*)?|-[imsU]+)[):]/y;
const UNKNOWN_FACT = 'unknown fact: ';

const hasOwn = (o, k) => o !== null && o !== undefined && Object.hasOwn(o, k);
const isMap = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);
const defaultClock = () => BigInt(Math.floor(performance.now() * 1e6));

// ---------------------------------------------------------------- small Java-shaped helpers

/** The text of a JSON scalar as the YAML node would hold it; undefined for a map or a list. */
function scalarText(v) {
  if (typeof v === 'string') return v;
  if (typeof v === 'number' || typeof v === 'boolean' || typeof v === 'bigint') return String(v);
  if (v === null) return 'null';
  return undefined;
}

/** Rule.scalar and Cond.text: the scalar's text, or "" for anything else. */
function text(v) {
  return scalarText(v) ?? '';
}

/** String.valueOf(Object) for the values a rule or a fact can hold. */
function javaString(v) {
  if (v === null || v === undefined) return 'null';
  if (Array.isArray(v)) return `[${v.map(javaString).join(', ')}]`;
  if (typeof v === 'object') {
    return `{${Object.entries(v).map(([k, x]) => `${k}=${javaString(x)}`).join(', ')}}`;
  }
  return String(v);
}

const fold = (s) => s.toLowerCase();

/** Double.compare: -0 sorts before 0 and NaN sorts after everything. */
function dcmp(a, b) {
  if (a < b) return -1;
  if (a > b) return 1;
  if (a === b) {
    if (a !== 0) return 0;
    const an = Object.is(a, -0);
    const bn = Object.is(b, -0);
    return an === bn ? 0 : an ? -1 : 1;
  }
  const an = Number.isNaN(a);
  const bn = Number.isNaN(b);
  return an && bn ? 0 : an ? 1 : -1;
}

/** Double.valueOf(String), enough for the numbers a rule writes. Throws like NumberFormatException. */
function parseDouble(s) {
  const t = s.replace(/^[\u0000- ]+|[\u0000- ]+$/g, '');
  if (/^[+-]?NaN$/.test(t)) return NaN;
  if (/^[+-]?Infinity$/.test(t)) return t.startsWith('-') ? -Infinity : Infinity;
  if (!/^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?[fFdD]?$/.test(t)) {
    throw new SyntaxError(`For input string: "${s}"`);
  }
  return Number(t.replace(/[fFdD]$/, ''));
}

/** Integer.parseInt(s.trim()) or 0, as Rule.parseInt does. */
function parseInt0(s) {
  const t = s.replace(/^[\u0000- ]+|[\u0000- ]+$/g, '');
  if (!/^[+-]?\d+$/.test(t)) return 0;
  const v = BigInt(t);
  return v >= -2147483648n && v <= 2147483647n ? Number(v) : 0;
}

function equalsValue(fv, o) {
  if (o === null || o === undefined) return false;
  if (typeof fv === 'number' && typeof o === 'number') return dcmp(fv, o) === 0;
  return deepEquals(fv, o);
}

/** Object.equals for strings, booleans, numbers, lists and maps. */
function deepEquals(a, b) {
  if (typeof a === 'number' && typeof b === 'number') return dcmp(a, b) === 0;
  if (Array.isArray(a)) {
    return Array.isArray(b) && a.length === b.length && a.every((x, i) => deepEquals(x, b[i]));
  }
  if (isMap(a)) {
    if (!isMap(b)) return false;
    const ka = Object.keys(a);
    return ka.length === Object.keys(b).length && ka.every((k) => hasOwn(b, k) && deepEquals(a[k], b[k]));
  }
  return a === b;
}

function containsValue(fv, o) {
  if (typeof o !== 'string') return false;
  if (typeof fv === 'string') return fold(fv).includes(fold(o));
  if (Array.isArray(fv)) {
    return fv.some((item) => item !== null && item !== undefined && fold(javaString(item)) === fold(o));
  }
  return false;
}

function inValue(fv, o) {
  if (typeof fv !== 'string' || !Array.isArray(o)) return false;
  return o.some((item) => item !== null && item !== undefined && fold(javaString(item)) === fold(fv));
}

function orderValue(fv, o, op) {
  let cmp;
  if (typeof fv === 'number' && typeof o === 'number') {
    cmp = dcmp(fv, o);
  } else if (typeof fv === 'string' && typeof o === 'string') {
    const r = compare(fv, o);
    if (r === 'less') cmp = -1;
    else if (r === 'equal') cmp = 0;
    else if (r === 'greater') cmp = 1;
    else return false;
  } else {
    return false;
  }
  switch (op) {
    case 'above': return cmp > 0;
    case 'below': return cmp < 0;
    case 'at_least': return cmp >= 0;
    case 'at_most': return cmp <= 0;
    default: return false;
  }
}

/** A fact value as plain text, the way matched facts show it. */
function asText(v) {
  if (typeof v === 'number') return number(v);
  if (Array.isArray(v)) return `[${v.map(asText).join(', ')}]`;
  return javaString(v);
}

/** Caps at 200 UTF-16 units without cutting a surrogate pair in half. */
function shorten(s) {
  if (s.length <= MAX_VALUE_CHARS) return s;
  let end = MAX_VALUE_CHARS;
  const c = s.charCodeAt(end - 1);
  if (c >= 0xd800 && c <= 0xdbff) end--;
  return s.slice(0, end);
}

// ---------------------------------------------------------------- SafeRegex

function checkInlineFlags(pattern) {
  let inClass = false;
  for (let i = 0; i < pattern.length; i++) {
    const c = pattern[i];
    if (c === '\\') {
      i++;
    } else if (inClass) {
      if (c === ']') inClass = false;
    } else if (c === '[') {
      inClass = true;
    } else if (c === '(' && i > 0) {
      INLINE_FLAGS.lastIndex = i;
      if (INLINE_FLAGS.test(pattern)) {
        throw new Error('Inline flags such as (?i) are only allowed at the very start of a regex (found at position '
          + `${i}).`);
      }
    }
  }
}

/** SafeRegex.compile: RE2 syntax only, 500 characters at most, inline flags only at the very start. */
function compileRegex(pattern) {
  if (pattern === null || pattern === undefined || pattern === '') throw new Error('Regex is empty.');
  if (pattern.length > MAX_PATTERN_CHARS) {
    throw new Error(`Regex is ${pattern.length} characters long. The limit is ${MAX_PATTERN_CHARS}.`);
  }
  checkInlineFlags(pattern);
  try {
    return RE2JS.compile(pattern);
  } catch (e) {
    throw new Error(`Regex not supported: ${e && e.message ? e.message : e} (in: ${pattern})`);
  }
}

/**
 * SafeRegex.find. Text over the cap is searched as its first and its last half of the cap, apart, so a
 * match never runs across the cut.
 *
 * The time limit is checked AFTER each window search, not during it. re2js cannot be interrupted and has
 * no hook on reads (Java ticks the clock on every 1,024th charAt). RE2 runs in linear time and the input
 * is capped at maxInputBytes, so the cost is bounded by the input size. A search that ran over the limit
 * is marked TIMEOUT, so the rule is counted and switched off like in Java. Each window reads the clock
 * exactly twice (before and after), so a stepped fake clock sees the same reads in every case.
 * re2js also rejects nested repeats whose product is over 1000, for example (a{500}){3}; re2j accepts
 * them. That shows up as a compile error "Regex not supported", never as a different match.
 */
function findRegex(rx, input, limitNanos, clock, maxChars) {
  let s = input;
  if (s.length > 0 && s.charCodeAt(0) === 0xfeff) s = s.slice(1);
  if (s.includes('\r')) s = s.replaceAll('\r\n', '\n');
  const cap = maxChars <= 0 || maxChars > MAX_FIELD_CHARS ? MAX_FIELD_CHARS : maxChars;
  const window = Math.floor(cap / 2);
  // One window: 'MATCH', 'NO_MATCH' or 'TIMEOUT'.
  const timed = (t) => {
    const before = clock();
    const hit = rx.matcher(t).find();
    return clock() - before >= limitNanos ? 'TIMEOUT' : hit ? 'MATCH' : 'NO_MATCH';
  };
  if (s.length <= cap) return timed(s);
  const head = timed(s.slice(0, window));
  if (head !== 'NO_MATCH') return head;
  return timed(s.slice(s.length - window));
}

function nanosOf(ms) {
  const n = BigInt(Math.trunc(ms)) * 1000000n;
  return n > LONG_MAX_HALF ? LONG_MAX_HALF : n;
}

// ---------------------------------------------------------------- Cond: parse

function operandOf(n) {
  if (isMap(n)) {
    let limit = null;
    let list = null;
    let times = null;
    for (const [k, val] of Object.entries(n)) {
      const v = text(val);
      if (k === 'limit') limit = v;
      else if (k === 'list') list = v;
      else if (k === 'times') times = parseDouble(v);
    }
    return { literal: null, limit, times, list };
  }
  if (Array.isArray(n)) return { literal: n.map(text), limit: null, times: null, list: null };
  let literal;
  if (typeof n === 'number' || typeof n === 'boolean') literal = n;
  else if (n === null) literal = 'null';
  else literal = text(n);
  return { literal, limit: null, times: null, list: null };
}

/** Cond.parse. Returns a plain node: { kind, items|inner|..., leaves, hasPresent }. */
function parseCond(n, depth) {
  if (depth > MAX_DEPTH || !isMap(n)) throw new Error('A test in this rule is not readable.');
  if (hasOwn(n, 'all') || hasOwn(n, 'any')) {
    const all = hasOwn(n, 'all');
    const src = n[all ? 'all' : 'any'];
    const items = Array.isArray(src) ? src.map((c) => parseCond(c, depth + 1)) : [];
    return {
      kind: all ? 'all' : 'any',
      items,
      leaves: items.reduce((a, i) => a + i.leaves, 0),
      hasPresent: items.some((i) => i.hasPresent),
    };
  }
  if (hasOwn(n, 'not')) {
    const inner = parseCond(n.not, depth + 1);
    return { kind: 'not', inner, leaves: inner.leaves, hasPresent: inner.hasPresent };
  }
  if (hasOwn(n, 'mod.installed')) {
    const v = n['mod.installed'];
    const ids = Array.isArray(v) ? v.map((x) => text(x).toLowerCase()) : [text(v).toLowerCase()];
    return { kind: 'modInstalled', ids, leaves: 1, hasPresent: false };
  }
  if (hasOwn(n, 'mod') && hasOwn(n, 'version_below')) {
    return { kind: 'modBelow', mod: text(n.mod).toLowerCase(), below: text(n.version_below), leaves: 1,
      hasPresent: false };
  }
  const fact = text(n.fact);
  for (const [key, value] of Object.entries(n)) {
    if (!OPERATORS.has(key)) continue;
    let regex = null;
    let args;
    if (key === 'regex') {
      regex = compileRegex(text(value));
      args = [];
    } else if (key === 'between' && Array.isArray(value)) {
      args = value.map(operandOf);
    } else {
      args = [operandOf(value)];
    }
    return { kind: 'leaf', fact, op: key, args, regex, leaves: 1, hasPresent: key === 'present' };
  }
  throw new Error(`A test on ${fact} has no operator.`);
}

// ---------------------------------------------------------------- Cond: evaluate

function record(c, fact, value) {
  c.matched.set(fact, shorten(asText(value)));
}

function factOf(c, name) {
  if (!hasOwn(c.facts, name)) return null;
  const v = c.facts[name];
  return v === undefined ? null : v;
}

function resolve(op, c) {
  if (op.limit !== null) {
    const v = c.limits.has(op.limit) ? c.limits.get(op.limit) : null;
    if (typeof v === 'number') return op.times === null ? v : v * op.times;
    return op.times === null ? v : null;
  }
  if (op.list !== null) return hasOwn(c.lists, op.list) ? c.lists[op.list] : null;
  return op.literal;
}

function evalLeaf(leaf, c) {
  const fv = factOf(c, leaf.fact);
  if (leaf.op === 'present') {
    const want = leaf.args[0].literal !== false;
    if ((fv !== null) !== want) return 'NO';
    if (fv !== null) record(c, leaf.fact, fv);
    return 'YES';
  }
  if (fv === null) return 'UNKNOWN';
  const arg = (i) => resolve(leaf.args[i], c);
  let r;
  switch (leaf.op) {
    case 'equals': r = equalsValue(fv, arg(0)); break;
    case 'not_equals': {
      const o = arg(0);
      r = o !== null && o !== undefined && !equalsValue(fv, o);
      break;
    }
    case 'contains': r = containsValue(fv, arg(0)); break;
    case 'starts_with': {
      const o = arg(0);
      r = typeof fv === 'string' && typeof o === 'string' && fold(fv).startsWith(fold(o));
      break;
    }
    case 'in': r = inValue(fv, arg(0)); break;
    case 'above': case 'below': case 'at_least': case 'at_most':
      r = orderValue(fv, arg(0), leaf.op);
      break;
    case 'between':
      r = leaf.args.length === 2 && orderValue(fv, arg(0), 'at_least') && orderValue(fv, arg(1), 'at_most');
      break;
    case 'regex': r = evalRegex(leaf, c, fv); break;
    default: r = false;
  }
  if (!r) return 'NO';
  record(c, leaf.fact, fv);
  return 'YES';
}

function evalRegex(leaf, c, fv) {
  if (c.timedOut) return false;
  const items = Array.isArray(fv) ? fv : [javaString(fv)];
  for (const item of items) {
    const out = findRegex(leaf.regex, javaString(item), c.perRegexNanos, c.clock, c.maxInputBytes);
    if (out === 'MATCH') return true;
    if (out === 'TIMEOUT') {
      c.timedOut = true;
      return false;
    }
  }
  return false;
}

function evalCond(node, c) {
  switch (node.kind) {
    case 'all': {
      const outer = c.matched;
      const mine = new Map();
      c.matched = mine;
      try {
        for (const i of node.items) {
          if (evalCond(i, c) !== 'YES') return 'NO';
        }
      } finally {
        c.matched = outer;
      }
      for (const [k, v] of mine) outer.set(k, v);
      return 'YES';
    }
    case 'any': {
      let result = 'NO';
      const outer = c.matched;
      const mine = new Map();
      try {
        for (const i of node.items) {
          const scratch = new Map();
          c.matched = scratch;
          if (evalCond(i, c) === 'YES') {
            result = 'YES';
            for (const [k, v] of scratch) mine.set(k, v);
          }
        }
      } finally {
        c.matched = outer;
      }
      for (const [k, v] of mine) outer.set(k, v);
      return result;
    }
    case 'not': {
      const outer = c.matched;
      c.matched = new Map();
      let r;
      try {
        r = evalCond(node.inner, c);
      } finally {
        c.matched = outer;
      }
      return r === 'YES' ? 'NO' : r === 'NO' ? 'YES' : 'NO';
    }
    case 'modInstalled': {
      const fv = factOf(c, MODS_INSTALLED);
      if (!Array.isArray(fv)) return 'UNKNOWN';
      for (const want of node.ids) {
        for (const o of fv) {
          if (o !== null && o !== undefined && javaString(o).toLowerCase() === want) {
            record(c, MODS_INSTALLED, fv);
            return 'YES';
          }
        }
      }
      return 'NO';
    }
    case 'modBelow': {
      const fv = factOf(c, MODS_VERSIONS);
      if (!Array.isArray(fv)) return 'UNKNOWN';
      const prefix = `${node.mod}=`;
      for (const o of fv) {
        const s = javaString(o);
        if (s.toLowerCase().startsWith(prefix)) {
          if (compare(s.slice(prefix.length), node.below) === 'less') {
            record(c, MODS_VERSIONS, fv);
            return 'YES';
          }
          return 'NO';
        }
      }
      return 'NO';
    }
    default:
      return evalLeaf(node, c);
  }
}

// ---------------------------------------------------------------- Rule.fromNode

function addScalar(v, out) {
  const t = scalarText(v);
  if (t !== undefined) out.add(t);
}

function collectFacts(n, key, out, depth) {
  if (depth > MAX_DEPTH) return;
  if (isMap(n)) {
    for (const [k, v] of Object.entries(n)) {
      if (k === key) addScalar(v, out);
      collectFacts(v, key, out, depth + 1);
    }
  } else if (Array.isArray(n)) {
    for (const c of n) collectFacts(c, key, out, depth + 1);
  }
}

function collectModFacts(n, out, depth) {
  if (depth > MAX_DEPTH) return;
  if (isMap(n)) {
    for (const [k, v] of Object.entries(n)) {
      if (k === 'mod.installed') out.add(MODS_INSTALLED);
      else if (k === 'version_below') out.add(MODS_VERSIONS);
      collectModFacts(v, out, depth + 1);
    }
  } else if (Array.isArray(n)) {
    for (const c of n) collectModFacts(c, out, depth + 1);
  }
}

/** Facts named by fixed result keys only; the free-form result.data is never searched. */
function collectResultFacts(n, out) {
  if (!isMap(n)) return;
  for (const [k, v] of Object.entries(n)) {
    if (k === 'mod') {
      if (isMap(v)) {
        for (const [xk, xv] of Object.entries(v)) {
          if (xk === 'from' || xk === 'fallback') addScalar(xv, out);
        }
      }
    } else if (k === 'severity') {
      if (isMap(v)) {
        for (const [xk, xv] of Object.entries(v)) {
          if (xk === 'from') addScalar(xv, out);
        }
        // severity.cases: each case's facts are facts the rule reads (twin of Rule.readSeverityCases).
        if (Array.isArray(v.cases)) {
          for (const c of v.cases) {
            if (isMap(c) && c.when !== undefined && c.when !== null) {
              collectFacts(c.when, 'fact', out, 0);
              collectModFacts(c.when, out, 0);
            }
          }
        }
      }
    } else if (k === 'key_suffix') {
      if (Array.isArray(v)) v.forEach((c) => addScalar(c, out));
      else addScalar(v, out);
    } else if (k === 'fingerprint') {
      // a list only; the schema refuses a bare name
      if (Array.isArray(v)) v.forEach((c) => addScalar(c, out));
    }
  }
}

/** A JSON value as plain data, depth capped like Rule.plain. */
function plain(n, depth) {
  if (depth > MAX_DEPTH) return null;
  if (isMap(n)) return Object.fromEntries(Object.entries(n).map(([k, v]) => [k, plain(v, depth + 1)]));
  if (Array.isArray(n)) return n.map((c) => plain(c, depth + 1));
  return n === undefined ? null : n;
}

function compileRule(root) {
  const rule = {
    id: '', showsOn: '', priority: 0, disabled: false, when: null, mc: [], loaders: [], watchtower: '', resultSpec: {},
    textSpec: {}, textId: null, dataCopy: null, timeouts: 0, window: 'live', severityCases: [], suppressIfRaised: [],
  };
  const facts = new Set();
  for (const [k, v] of Object.entries(root)) {
    switch (k) {
      case 'id': rule.id = text(v); break;
      case 'shows_on': rule.showsOn = text(v); break;
      case 'priority': rule.priority = parseInt0(text(v)); break;
      case 'suppress_if_raised': rule.suppressIfRaised = (Array.isArray(v) ? v : [v]).map(text); break;
      case 'disabled': rule.disabled = text(v).toLowerCase() === 'true'; break;
      case 'when':
        collectFacts(v, 'fact', facts, 0);
        collectModFacts(v, facts, 0);
        rule.when = parseCond(v, 0);
        break;
      case 'applies_to':
        if (isMap(v)) {
          for (const [xk, xs] of Object.entries(v)) {
            if (xk === 'watchtower' && (typeof xs === 'string' || typeof xs === 'number')) {
              rule.watchtower = String(xs).trim();
              continue;
            }
            if (!Array.isArray(xs)) continue;
            const target = xk === 'minecraft' ? rule.mc : xk === 'loader' ? rule.loaders : null;
            if (target) xs.forEach((i) => target.push(text(i)));
          }
        }
        break;
      case 'result': {
        collectResultFacts(v, facts);
        const p = plain(v, 0);
        if (isMap(p)) rule.resultSpec = p;
        if (isMap(v)) {
          // result.window, live when missing (twin of Rule.resultWindow; only issue rules are filtered).
          if (typeof v.window === 'string' && v.window.trim() !== '') rule.window = v.window.trim();
          rule.severityCases = compileCases(v.severity);
        }
        break;
      }
      case 'text': {
        const p = plain(v, 0);
        if (isMap(p)) rule.textSpec = p;
        break;
      }
      case 'text_id': rule.textId = text(v); break;
      case 'data':
        if (isMap(v)) {
          for (const [dk, dv] of Object.entries(v)) {
            if (dk === 'copy') addScalar(dv, facts);
          }
          for (const [dk, dv] of Object.entries(v)) {
            if (dk === 'copy') rule.dataCopy = text(dv);
          }
        }
        break;
      default:
    }
  }
  rule.factsRead = [...facts];
  return rule;
}

/** severity.cases in file order, as {when, severity}; a case without a when or a word is left out. */
function compileCases(severity) {
  if (!isMap(severity) || !Array.isArray(severity.cases)) return [];
  const out = [];
  for (const c of severity.cases) {
    if (!isMap(c) || c.when === undefined || c.when === null) continue;
    if (typeof c.severity !== 'string') continue;
    out.push({ when: parseCond(c.when, 0), severity: c.severity });
  }
  return out;
}

// ---------------------------------------------------------------- compile a bundle once

const COMPILED = new WeakMap();

function compileBundle(bundle) {
  const cached = COMPILED.get(bundle);
  if (cached) return cached;
  const diagnostics = [];
  const rules = [];
  for (const entry of Array.isArray(bundle.rules) ? bundle.rules : []) {
    const root = entry && entry.rule;
    if (!isMap(root)) {
      diagnostics.push({ level: 'ERROR', message: `Rule file ${entry && entry.file}: this is not a rule.`, ruleId: '' });
      continue;
    }
    try {
      rules.push(compileRule(root));
    } catch (e) {
      const id = text(root.id);
      diagnostics.push({ level: 'ERROR', message: `Rule ${id}: ${e && e.message ? e.message : e}`, ruleId: id });
    }
  }
  const compiled = {
    rules,
    diagnostics,
    factNames: new Set((Array.isArray(bundle.facts) ? bundle.facts : []).map((f) => f && f.name)),
  };
  COMPILED.set(bundle, compiled);
  return compiled;
}

// ---------------------------------------------------------------- RuleRunner

function versionMatches(wanted, have) {
  if (wanted.length === 0) return true;
  for (const w of wanted) {
    if (w === 'all versions' || w === have) return true;
    if (w.endsWith('.x') && have !== '') {
      const prefix = w.slice(0, -1);
      if (have.startsWith(prefix) || have === prefix.slice(0, -1)) return true;
    }
  }
  return false;
}

function loaderMatches(wanted, have) {
  if (wanted.length === 0) return true;
  return wanted.some((w) => w === 'all loaders' || w.toLowerCase() === have.toLowerCase());
}

// Same grammar as the Minecraft list: an exact version or a ".x" prefix. Empty means no limit.
const watchtowerMatches = (wanted, have) => wanted === '' || versionMatches([wanted], have);

const appliesTo = (r, scope) => versionMatches(r.mc, scope.minecraft) && loaderMatches(r.loaders, scope.loader)
  && watchtowerMatches(r.watchtower, scope.watchtower);

function specificity(r) {
  return (r.mc.includes('all versions') ? 0 : 1) + (r.loaders.includes('all loaders') ? 0 : 1);
}

const ENCODER = new TextEncoder();

function compareBytes(a, b) {
  const x = ENCODER.encode(a);
  const y = ENCODER.encode(b);
  const n = Math.min(x.length, y.length);
  for (let i = 0; i < n; i++) {
    if (x[i] !== y[i]) return x[i] - y[i];
  }
  return x.length - y.length;
}

/** priority desc, specificity desc, fewer applies_to entries, more tests, then id in byte order. */
function ORDER(a, b) {
  return (b.priority - a.priority)
    || (specificity(b) - specificity(a))
    || ((a.mc.length + a.loaders.length) - (b.mc.length + b.loaders.length))
    || (b.when.leaves - a.when.leaves)
    || compareBytes(a.id, b.id);
}

/**
 * severity and mod may be { from, fallback }; severity may be { cases, else }, already picked as
 * caseSeverity (null means else). Everything else is kept as written.
 */
function resolveResult(key, value, facts, caseSeverity) {
  if (key === 'severity' && isMap(value) && hasOwn(value, 'cases')) {
    if (caseSeverity !== null && caseSeverity !== undefined) return caseSeverity;
    return value.else === undefined ? null : value.else;
  }
  if (isMap(value) && hasOwn(value, 'from')) {
    const got = factOfPlain(facts, javaString(value.from));
    if (got !== null && !(key === 'severity' && !isSeverityWord(got))) return got;
    const fb = value.fallback;
    if (key === 'mod' && fb !== null && fb !== undefined) return factOfPlain(facts, javaString(fb));
    return fb === undefined ? null : fb;
  }
  return value;
}

/** Twin of RuleRunner.isSeverityWord: a severity fact holding another word uses the fallback. */
function isSeverityWord(v) {
  if (typeof v !== 'string') return false;
  const w = v.trim().toLowerCase();
  return w === 'critical' || w === 'warning' || w === 'info';
}

function factOfPlain(facts, name) {
  if (!hasOwn(facts, name)) return null;
  const v = facts[name];
  return v === undefined ? null : v;
}

const str = (o) => (o === null || o === undefined ? '' : javaString(o));

function buildText(rule, bundle, facts, skipped) {
  const t = rule.textSpec;
  const notes = [];
  const fill = (template) => format(template, facts, notes);
  const title = fill(str(t.title));
  let summary = str(t.summary);
  if (summary === '' && rule.textId !== null) {
    summary = hasOwn(bundle.text, rule.textId) ? str(bundle.text[rule.textId]) : '';
  }
  summary = fill(summary);
  const detail = fill(str(t.detail));
  const fixSteps = Array.isArray(t.fix_steps) ? t.fix_steps.map((x) => fill(javaString(x))) : [];
  for (const d of notes) {
    skipped.push({ level: d.level, message: `Rule ${rule.id}: ${d.message}`, ruleId: rule.id });
  }
  return { title, summary, detail, fixSteps };
}

function buildFinding(rule, bundle, facts, ctx, skipped, source, caseSeverity) {
  const result = {};
  for (const [k, v] of Object.entries(rule.resultSpec)) {
    const r = resolveResult(k, v, facts, caseSeverity);
    if (r !== null && r !== undefined) result[k] = r;
  }
  const data = {};
  if (rule.dataCopy !== null) {
    const v = factOfPlain(facts, rule.dataCopy);
    if (v !== null) data[rule.dataCopy] = v;
  }
  return {
    ruleId: rule.id,
    showsOn: rule.showsOn,
    priority: rule.priority,
    result,
    text: buildText(rule, bundle, facts, skipped),
    data,
    source,
    rulebookVersion: typeof bundle.version === 'string' ? bundle.version : '',
    matchedFacts: Object.fromEntries(ctx.matched),
  };
}

/** The windows a run keeps when opts.windows is not given: the live scan's (twin of RuleRunner.LIVE_WINDOWS). */
const LIVE_WINDOWS = Object.freeze(['live', 'both']);

/** True when rule r runs in a pass over windows. Only issue rules carry a window. */
const inWindow = (r, windows) => r.showsOn !== 'issues' || windows.includes(r.window);

/**
 * The word of the first severity case whose test is true, with the rule's own context; null when none is,
 * so the rule's else is used. A case on a missing fact is not true. Case leaves stay out of the evidence.
 * Twin of RuleRunner.pickCase.
 */
function pickCase(rule, ctx) {
  const evidence = ctx.matched;
  try {
    for (const c of rule.severityCases) {
      ctx.matched = new Map();
      if (evalCond(c.when, ctx) === 'YES') return c.severity;
      if (ctx.timedOut) return null;
    }
    return null;
  } finally {
    ctx.matched = evidence;
  }
}

export function run(bundle, facts, limits, nowNanos, opts) {
  const clock = nowNanos || defaultClock;
  const budgetIn = (opts && opts.budget) || RUN_BUDGET;
  const budget = {
    perRegexMs: budgetIn.perRegexMs ?? RUN_BUDGET.perRegexMs,
    perScanMs: budgetIn.perScanMs ?? RUN_BUDGET.perScanMs,
    maxInputBytes: budgetIn.maxInputBytes ?? RUN_BUDGET.maxInputBytes,
  };
  const scopeIn = (opts && opts.scope) || {};
  const scope = {
    minecraft: typeof scopeIn.minecraft === 'string' ? scopeIn.minecraft : '',
    loader: typeof scopeIn.loader === 'string' ? scopeIn.loader : '',
    watchtower: typeof scopeIn.watchtower === 'string' ? scopeIn.watchtower : '',
  };
  const source = opts && opts.source ? opts.source : 'OFFICIAL';
  const windows = opts && Array.isArray(opts.windows) ? opts.windows : LIVE_WINDOWS;
  const compiled = compileBundle(bundle);
  const factValues = facts || {};
  const effectiveLimits = new Map(Object.entries(isMap(bundle.limits) ? bundle.limits : {}));
  for (const [k, v] of Object.entries(isMap(limits) ? limits : {})) effectiveLimits.set(k, v);
  const lists = isMap(bundle.lists) ? bundle.lists : {};
  const perRegexNanos = nanosOf(budget.perRegexMs);

  const start = clock();
  const findings = [];
  const skipped = compiled.diagnostics.map((d) => ({ ...d }));
  let partial = false;

  const todo = compiled.rules.filter(
    (r) => !r.disabled && r.when !== null && inWindow(r, windows) && r.timeouts < MAX_TIMEOUTS && appliesTo(r, scope));
  todo.sort(ORDER);

  const scanBudget = nanosOf(budget.perScanMs);
  for (const rule of todo) {
    const unknown = rule.factsRead.find((f) => !compiled.factNames.has(f));
    if (unknown !== undefined) {
      skipped.push({ level: 'WARNING', ruleId: rule.id,
        message: `${UNKNOWN_FACT}${unknown} (rule ${rule.id} was skipped).` });
      continue;
    }
    // Indexed by facts read: a rule with every fact missing cannot match unless it tests "present".
    if (!rule.when.hasPresent && rule.factsRead.every((f) => factOfPlain(factValues, f) === null)) continue;
    if (clock() - start >= scanBudget) {
      partial = true;
      skipped.push({ level: 'WARNING', ruleId: rule.id,
        message: `The time budget for this scan ran out before rule ${rule.id} could run. `
          + 'That rule and the ones after it were not checked.' });
      break;
    }
    const ctx = {
      facts: factValues, limits: effectiveLimits, lists, clock, perRegexNanos, maxInputBytes: budget.maxInputBytes,
      matched: new Map(), timedOut: false,
    };
    let answer;
    let caseSeverity = null;
    try {
      answer = evalCond(rule.when, ctx);
      if (answer === 'YES' && rule.severityCases.length > 0) caseSeverity = pickCase(rule, ctx);
    } catch (e) {
      const name = (e && e.constructor && e.constructor.name) || 'Error';
      skipped.push({ level: 'WARNING', ruleId: rule.id, message: `Rule ${rule.id} could not be checked (${name}).` });
      continue;
    }
    if (ctx.timedOut) {
      rule.timeouts += 1;
      const n = rule.timeouts;
      skipped.push({ level: 'WARNING', ruleId: rule.id,
        message: `Rule ${rule.id} hit the regex time limit (TIMEOUT), time-out ${n} of ${MAX_TIMEOUTS}.`
          + (n >= MAX_TIMEOUTS ? ' The rule is switched off until the rules are loaded again.' : '') });
      continue;
    }
    if (answer === 'YES') findings.push(buildFinding(rule, bundle, factValues, ctx, skipped, source, caseSeverity));
  }
  // suppress_if_raised (twin of IssueWriters.heldBack): after the whole run, a rule stays quiet when a rule it lists raised.
  // Java spans every bag of the round; the DR runs one bag, so the same check holds here.
  const held = new Map(todo.filter((r) => r.suppressIfRaised.length > 0).map((r) => [r.id, r.suppressIfRaised]));
  if (held.size > 0) {
    const raised = new Set(findings.map((x) => x.ruleId));
    return { findings: findings.filter((x) => !(held.get(x.ruleId) || []).some((id) => raised.has(id))), skipped, partial };
  }
  return { findings, skipped, partial };
}

// ---------------------------------------------------------------- severity ceiling

/**
 * Lowers a critical result of a rule that is not built-in to the ceiling of its kind and marks it
 * capped: true. Returns new findings; nothing else is lowered. Twin of SeverityCeiling.cap.
 */
export function capSeverity(findings) {
  return findings.map((f) => {
    const ceiling = SEVERITY_CEILING[f.showsOn];
    const sev = f.result && f.result.severity;
    if (!ceiling || f.source === 'BUILTIN' || typeof sev !== 'string' || sev.toLowerCase() !== 'critical') return f;
    return { ...f, result: { ...f.result, severity: ceiling, capped: true } };
  });
}

// ---------------------------------------------------------------- RuleTestHook.factsFrom

function typedValue(v, depth) {
  if (depth > 10) throw new Error('a fact value is nested too deeply');
  if (typeof v === 'boolean' || typeof v === 'string') return v;
  if (typeof v === 'number') return v;
  if (Array.isArray(v)) return v.map((x) => typedValue(x, depth + 1));
  throw new Error('a fact value must be text, a number, true/false or a list');
}

function checkList(name, l) {
  return l.map((o) => {
    if (Array.isArray(o)) return checkList(name, o);
    if (o === null || typeof o === 'string' || typeof o === 'boolean' || typeof o === 'number') return o;
    throw new Error(`fact ${name} list item has unsupported type`);
  });
}

/**
 * Types raw JSON facts by the bundle's facts[] list, as RuleTestHook.factsFrom does with the catalogue.
 * An entry may carry planned: true (a fact nobody produces yet). This function only reads name and type, so
 * the flag changes nothing here.
 * Throws for a name the bundle does not list, a null, or a value of the wrong type.
 */
export function typeFacts(bundle, rawFacts) {
  const types = new Map((Array.isArray(bundle.facts) ? bundle.facts : []).map((f) => [f.name, f.type]));
  const out = {};
  for (const [name, raw] of Object.entries(rawFacts || {})) {
    const type = types.get(name);
    if (type === undefined) throw new Error(`${UNKNOWN_FACT}${name}`);
    if (raw === null || raw === undefined) throw new Error('a fact value must be text, a number, true/false or a list');
    const v = typedValue(raw, 0);
    let ok;
    switch (type) {
      case 'TEXT': case 'VERSION': ok = typeof v === 'string'; break;
      case 'NUMBER': ok = typeof v === 'number' && Number.isFinite(v); break;
      case 'YES_NO': ok = typeof v === 'boolean'; break;
      case 'LIST':
        if (Array.isArray(v)) {
          out[name] = checkList(name, v);
          continue;
        }
        ok = false;
        break;
      default: ok = false;
    }
    if (!ok) throw new Error(`fact ${name} is ${type} but got ${Array.isArray(v) ? 'list' : typeof v}`);
    out[name] = v;
  }
  return out;
}
