/**
 * Version compare for rulebook tests. A line-for-line twin of
 * watchtower-core/.../core/rulebook/VersionCompare.java; the Java file is the authority.
 *
 * compare(a, b) gives 'less' | 'equal' | 'greater' | 'incomparable'. 'incomparable' means "no match" in a
 * rule, never older or newer. It never throws.
 *
 * Regex notes (Java to JavaScript):
 *  - Java CASE_INSENSITIVE is ASCII only; the JS `i` flag without `u` is too.
 *  - Java `.` also stops at U+0085, JS does not, so DOT spells the Java set out.
 *  - Java `$` also matches before one final line terminator, so EOL spells that out.
 */

const MC = '(?:1\\.(?:[7-9]|1\\d|2[01])|26\\.\\d+)(?:\\.(?:\\d+|x))?';
const LOADER = '(?:neoforge|forge|fabric|quilt)';
const DOT = '[^\\n\\r\\u0085\\u2028\\u2029]';
const EOL = '(?:\\r\\n|[\\n\\r\\u0085\\u2028\\u2029])?$';

const MC_PREFIX = new RegExp(`^(?:mc)?(${MC})[-_](?:${LOADER}[-_])?v?(?=\\d)`, 'i');
const MC_SUFFIX = new RegExp(`[-_+](?:${LOADER}[-_+]?)?(?:mc)?(${MC})(?:[-_+]${DOT}*)?(?=${EOL})`, 'i');
const MC_ANY = new RegExp(`(?:^|[-_+])(?:${LOADER}[-_+]?)?(?:mc)?(${MC})(?=(?:${EOL})|[-_+])`, 'i');
const PRE_META = new RegExp(`^(alpha|beta|rc|pre)(?=\\d|[.\\-_]|(?:${EOL}))`, 'i');
const CORE = /^\d+(?:\.\d+)*/;
const SPLIT = /[-._~]+|(?<=\d)(?=[a-z])|(?<=[a-z])(?=\d)/;
const STARTS_DIGIT = /^\d/;
const STARTS_MC_DIGIT = /^mc\d/i;
const ENDS_CUT = /[.\-+]$/;
const SINGLE_LETTER = /^[a-z]$/i;
const QUALIFIER_START = /^[-._~]?[a-z0-9]/i;
const DIGITS = /^\d+$/;
// A whole string that is itself a Minecraft version, used only to tell the 26.x era from the 1.x era.
const BARE_NEW_MC = /^26\.\d+(?:\.\d+)?$/;
const BARE_OLD_MC = /^1\.(?:1[2-9]|2[01])(?:\.\d+)?$/;
const UNICODE_DIGIT = /^\p{Nd}$/u;

const RANK = new Map([
  ['snapshot', 0], ['dev', 0],
  ['alpha', 1], ['a', 1],
  ['beta', 2], ['b', 2],
  ['pre', 3], ['rc', 3], ['cr', 3],
  ['release', 4], ['final', 4], ['ga', 4],
  ['build', 5],
]);
const IGNORE = new Set(['neoforge', 'forge', 'fabric', 'quilt', 'full', 'lts', 'mc']);

const RANK_RELEASE = 4;
const RANK_LETTER = 6;
const RANK_UNKNOWN = -1;
const LONG_MAX = 9223372036854775807n;

/** Long.parseLong for a run of ASCII digits. Throws when it does not fit, like Java. */
function parseLong(digits) {
  const v = BigInt(digits);
  if (v > LONG_MAX) throw new RangeError('number too large');
  return v;
}

/** String.trim() in Java removes every char up to U+0020, not JS white space. */
function javaTrim(s) {
  let a = 0;
  let b = s.length;
  while (a < b && s.charCodeAt(a) <= 0x20) a++;
  while (b > a && s.charCodeAt(b - 1) <= 0x20) b--;
  return s.slice(a, b);
}

function parse(raw) {
  let s = javaTrim(raw);
  if (s.length > 1 && (s[0] === 'v' || s[0] === 'V') && UNICODE_DIGIT.test(s[1])) {
    s = s.slice(1);
  }
  if (!STARTS_DIGIT.test(s) && !STARTS_MC_DIGIT.test(s)) return null;
  if (ENDS_CUT.test(s)) return null;
  const bareNew = BARE_NEW_MC.test(s);
  const bareOld = BARE_OLD_MC.test(s);
  let mc = null;
  let m = MC_PREFIX.exec(s);
  if (m) {
    mc = m[1];
    s = s.slice(m.index + m[0].length);
  }
  m = MC_SUFFIX.exec(s);
  if (m) {
    if (mc === null) mc = m[1];
    s = s.slice(0, m.index);
  }
  const plus = s.indexOf('+');
  if (plus >= 0) {
    const meta = s.slice(plus + 1);
    if (mc === null) {
      const any = MC_ANY.exec(`+${meta}`);
      if (any) mc = any[1];
    }
    s = s.slice(0, plus);
    if (PRE_META.test(meta)) {
      s += `-${meta.split('+')[0]}`;
    }
  }
  const c = CORE.exec(s);
  if (!c) return null;
  const nums = c[0].split('.').map(parseLong);
  const rest = s.slice(c.index + c[0].length);
  if (SINGLE_LETTER.test(rest)) {
    const letter = BigInt(rest.toLowerCase().charCodeAt(0) - 96);
    return { mc, bareNew, bareOld, nums, rank: RANK_LETTER, q: [letter] };
  }
  if (rest === '') {
    return { mc, bareNew, bareOld, nums, rank: RANK_RELEASE, q: [] };
  }
  if (!QUALIFIER_START.test(rest)) {
    return { mc, bareNew, bareOld, nums, rank: RANK_UNKNOWN, q: [] };
  }
  let rank = null;
  const q = [];
  for (const t of rest.toLowerCase().split(SPLIT)) {
    if (t === '') continue;
    if (DIGITS.test(t)) {
      if (rank === null) {
        return { mc, bareNew, bareOld, nums, rank: RANK_UNKNOWN, q: [] };
      }
      q.push(parseLong(t));
      continue;
    }
    if (IGNORE.has(t)) continue;
    if (rank === null && RANK.has(t)) {
      rank = RANK.get(t);
      continue;
    }
    return { mc, bareNew, bareOld, nums, rank: RANK_UNKNOWN, q: [] };
  }
  return { mc, bareNew, bareOld, nums, rank: rank === null ? RANK_RELEASE : rank, q };
}

function cmpList(x, y) {
  const n = Math.max(x.length, y.length);
  for (let i = 0; i < n; i++) {
    const a = i < x.length ? x[i] : 0n;
    const b = i < y.length ? y[i] : 0n;
    if (a !== b) return a < b ? -1 : 1;
  }
  return 0;
}

function of(c) {
  return c < 0 ? 'less' : c > 0 ? 'greater' : 'equal';
}

function compareInner(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return 'incomparable';
  const pa = parse(a);
  const pb = parse(b);
  if (pa === null || pb === null) return 'incomparable';
  if (pa.mc !== null && pb.mc !== null && pa.mc.toLowerCase() !== pb.mc.toLowerCase()) {
    return 'incomparable';
  }
  if ((pa.bareNew && pb.bareOld) || (pa.bareOld && pb.bareNew)) return 'incomparable';
  const c = cmpList(pa.nums, pb.nums);
  if (c !== 0) return of(c);
  if (pa.rank < 0 || pb.rank < 0) return 'incomparable';
  if (pa.rank !== pb.rank) return pa.rank < pb.rank ? 'less' : 'greater';
  return of(cmpList(pa.q, pb.q));
}

export function compare(a, b) {
  try {
    return compareInner(a, b);
  } catch {
    return 'incomparable';
  }
}
