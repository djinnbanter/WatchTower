/**
 * Limit numbers for the DR viewer's rulebook run. Same order as the Java LimitResolver: a number in the
 * pack's watchtower.conf beats the bundle, and is clamped to the limit's min and max.
 *
 * The conf key of a limit comes from bundle.limitMeta[name].conf (the Java ConfKeys name, for example
 * DISK_WARN_PCT). It is read the way Java reads it: parseConf mirrors WatchtowerConf.parse and the number
 * rules mirror Integer.parseInt (when limitMeta[name].int is true) or Double.parseDouble.
 *
 * Old forms (JS only, ruling 7): when the ConfKeys key is absent from the file, the dotted name with dots as
 * underscores (limit.disk.warn_pct is disk_warn_pct), then the exact limit name, are tried. They are read
 * loosely (legacy line reader: trailing # comment allowed) and as Java doubles. A ConfKeys key that is
 * present but bad is unset and does NOT fall back, like Java.
 */

// Java WatchtowerConf.LINE: ^[ \t]*([A-Z][A-Z0-9_]*)[ \t]*=(.*)$ applied to the stripped line.
const LINE = /^[ \t]*([A-Z][A-Z0-9_]*)[ \t]*=(.*)$/;
const LEGACY_LINE = /^\s*([^#=\s][^=]*?)\s*=\s*([^#]*?)\s*(?:#.*)?$/;

function stripQuotes(v) {
  if (v.length >= 2) {
    const first = v[0];
    if ((first === '"' || first === "'") && v[v.length - 1] === first && v.indexOf(first, 1) === v.length - 1) {
      return v.slice(1, -1);
    }
  }
  return v;
}

/** Same as WatchtowerConf.parse(text).present(): own-line # comments only, KEY uppercase, quotes stripped, last wins. */
export function parseConf(confText) {
  const out = new Map();
  let text = String(confText || '');
  if (text.charCodeAt(0) === 0xfeff) text = text.slice(1);
  for (const raw of text.split(/\r\n|\n|\r/)) {
    const line = raw.trim();
    if (line === '' || line.startsWith('#')) continue;
    const m = LINE.exec(line);
    if (!m) continue;
    out.set(m[1], stripQuotes(m[2].trim()));
  }
  return out;
}

/** The pre-R7 reader, kept for the old lowercase key forms only. */
function parseLegacy(confText) {
  const out = new Map();
  for (const line of String(confText || '').split(/\r?\n/)) {
    const m = LEGACY_LINE.exec(line);
    if (m) out.set(m[1], m[2]);
  }
  return out;
}

/** Java Integer.parseInt on trimmed text; null when Java would throw. */
export function parseJavaInt(text) {
  const s = String(text).trim();
  if (!/^[+-]?\d+$/.test(s)) return null;
  const n = Number(s);
  return n >= -2147483648 && n <= 2147483647 ? n : null;
}

/** Java Double.parseDouble on trimmed text, finite results only; null otherwise. */
export function parseJavaDouble(text) {
  const s = String(text).trim();
  let n = null;
  if (/^[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?[fFdD]?$/.test(s)) {
    n = Number(s.replace(/[fFdD]$/, ''));
  } else {
    const h = /^([+-]?)0[xX]([0-9a-fA-F]*)\.?([0-9a-fA-F]*)[pP]([+-]?\d+)[fFdD]?$/.exec(s);
    if (h && (h[2] !== '' || h[3] !== '')) {
      const mant = parseInt((h[2] || '0') + h[3], 16) / 16 ** h[3].length;
      n = (h[1] === '-' ? -1 : 1) * mant * 2 ** Number(h[4]);
    }
  }
  return n !== null && Number.isFinite(n) ? n : null;
}

function clamp(n, meta) {
  let v = n;
  if (meta && typeof meta.min === 'number' && v < meta.min) v = meta.min;
  if (meta && typeof meta.max === 'number' && v > meta.max) v = meta.max;
  return v;
}

/**
 * The limit values the rulebook runs with.
 * @param {{ limits?: Record<string, number>, limitMeta?: Record<string, {conf?: string, int?: boolean, min?: number, max?: number}> }} bundle
 * @param {string|null} [confText]
 * @returns {Record<string, number>}
 */
export function resolveLimits(bundle, confText) {
  const limits = {};
  for (const [name, value] of Object.entries(bundle?.limits || {})) {
    if (typeof value === 'number' && Number.isFinite(value)) limits[name] = value;
  }
  if (!confText) return limits;
  const meta = bundle?.limitMeta && typeof bundle.limitMeta === 'object' ? bundle.limitMeta : {};
  const conf = parseConf(confText);
  let legacy = null;
  for (const name of Object.keys(limits)) {
    const m = Object.prototype.hasOwnProperty.call(meta, name) ? meta[name] : null;
    const key = m && typeof m.conf === 'string' && m.conf.trim() !== '' ? m.conf : null;
    if (key && conf.has(key)) {
      const raw = conf.get(key).trim();
      const n = raw === '' ? null : (m.int === true ? parseJavaInt(raw) : parseJavaDouble(raw));
      if (n !== null) limits[name] = clamp(n, m);
      continue;
    }
    legacy = legacy || parseLegacy(confText);
    const olds = [];
    if (name.startsWith('limit.')) olds.push(name.slice('limit.'.length).replace(/\./g, '_'));
    olds.push(name);
    for (const k of olds) {
      if (!legacy.has(k)) continue;
      const n = parseJavaDouble(legacy.get(k));
      if (n !== null) {
        limits[name] = clamp(n, m);
        break;
      }
    }
  }
  return limits;
}
