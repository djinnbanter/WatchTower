/**
 * Port of the Java line redactor (RedactionRules.redactLine, the rules SupportRedactor.redactLine uses), without
 * the per-pack player tokens. The DR viewer calls it on log lines that end up in facts.json, so a file the owner
 * downloads and shares holds no secrets, addresses, user folders or UUIDs. Keep it in step with the Java rules.
 * Java's possessive quantifiers are plain here: they only change backtracking, not what matches.
 */

const KEYS = 'password|passwd|passphrase|pwd|token|secret|webhook|api[_-]?key'
  + '|rcon[_-]?password|auth[_-]?token|client[_-]?secret|access[_-]?key|secret[_-]?key|private[_-]?key'
  + '|signing[_-]?key|encryption[_-]?key|license[_-]?key|credentials?|authorization|cookie'
  + '|session[_-]?(?:id|key|token)|jwt|password[_-]?hash|webhook[_-]?url'
  + '|recovery[_-]?codes?(?:[_-]?hashes)?|totp[_-]?seed|otpauth(?:[_-]?uri)?';

const IPV4 = /\b(?:(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\b/g;
const IPV6_FULL = /(?<![0-9A-Fa-f:])(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}(?::\d{1,5})?(?![0-9A-Fa-f]|:[0-9A-Fa-f:])/g;
const IPV6_COMPRESSED = new RegExp(
  '(?<![\\w:.])(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?::'
  + '(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?(?::\\d{1,5})?(?![\\w(]|:[\\w:])', 'g');
const IPV6_GLUED = new RegExp(
  '(?<![\\w:.])([A-Za-z][A-Za-z0-9_-]{0,31}:)'
  + '((?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}'
  + '|(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?::(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?)'
  + '(?::\\d{1,5})?(?![\\w(]|:[\\w:])', 'g');
const UUID = /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])/g;
const SECRET_ASSIGN = new RegExp(`^(\\s*(?:[A-Za-z0-9_.\\-]*?)?(?:${KEYS})\\s*[=:]\\s*)(.*)$`, 'i');
const INLINE_SECRET_ASSIGN = new RegExp(`((?:${KEYS})\\s*[=:]\\s*)(?!\\[REDACTED\\])([^"\\s,\\]}]+)`, 'gi');
const AUTH_HEADER = /(authorization\s*[=:]\s*)(?!\[REDACTED\])(?:(?:bearer|basic|token)\s+)?[^\s"',]+/gi;
const BEARER = /\b(bearer\s+)[A-Za-z0-9._~+/=-]{8,}/gi;
const JSON_QUOTED_SECRET = new RegExp(
  `("[A-Za-z0-9_.\\-]{0,64}(?:${KEYS})[A-Za-z0-9_.\\-]{0,64}"\\s*:\\s*")([^"\\\\]*(?:\\\\.[^"\\\\]*)*)(")`, 'gi');
const JSON_QUOTED_ARRAY = new RegExp(
  `("[A-Za-z0-9_.\\-]{0,64}(?:${KEYS})[A-Za-z0-9_.\\-]{0,64}"\\s*:\\s*)\\[([^\\]]+)\\]`, 'gi');
const URL_CREDENTIALS = /\b([a-z][a-z0-9+.-]{0,31}:\/\/)[^/\s:@]+:[^/\s@]+@/gi;
const WEBHOOK_URL = /(\/api\/webhooks\/)\d+\/[\w-]+/gi;
const PEM_BEGIN = /-----BEGIN [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----/;
const PEM_END = /-----END [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----/;
const ACCESS_TOKEN_ARG = /(--accessToken["']?(?:\s{1,8}|\s{0,8}=\s{0,8}|\s{0,8},\s{0,8})["']?)(?!--|\[REDACTED\])[^\s"',\]]{1,4096}/gi;

const UW = '[^\\\\/:*?"<>|\\s,;\'()\\[\\]%$=]{1,64}';
const WIN_NAME = `(${UW}(?: ${UW}){0,3}(?=[\\\\/])|${UW})`;
const NIX_NAME = `(${UW})`;
const USER_PATH_WIN = new RegExp(`((?<![A-Za-z0-9])(?:[A-Za-z]:|[A-Za-z]\\$)[\\\\/]{1,4}users[\\\\/]{1,4})${WIN_NAME}`, 'gi');
const USER_PATH_WSL = new RegExp(`(/mnt/[a-z]/users/)${NIX_NAME}`, 'gi');
const USER_PATH_NIX = new RegExp(`((?<![\\w.\\-])/(?:home|Users)/)${NIX_NAME}`, 'g');
const VAR_NAME = `(${UW}(?: (?!-)${UW}){0,3})`;
const USER_VAR = new RegExp(`((?<![\\w.])(?:-D)?(?:USERNAME|user\\.name)["']?\\s{0,8}[=:]\\s{0,8}["']?)${VAR_NAME}`, 'g');
const USER_SCANS = [USER_PATH_WIN, USER_PATH_WSL, USER_PATH_NIX, USER_VAR];
const SETTING_USER = /(Setting user: +)(?!<player>)\S+/g;
const NOT_A_PERSON = new Set([
  'public', 'default', 'default user', 'all users', 'shared', '[user]',
  'container', 'minecraft', 'mc', 'steam', 'ubuntu', 'ec2-user', 'opc', 'pi']);
const DEFAULT_USER_N = /^defaultuser\d{0,10}$/;

const VERSION_WORD_BEFORE = /(?:version|java_version|\bjdk|\bjre|openjdk)[\s:="']*$/i;
const MOD_LIST_MANIFEST_AFTER = /^\s*\|\s*Manifest/;
const LOG_MOD_ROW_BEFORE = /^\t+[A-Za-z0-9][^\t()]*\s$/;
const LOG_MOD_ROW_AFTER = /^ \([a-z][a-z0-9_.-]*\)\s*$/;
const MOD_ID_ROW_BEFORE = /^[a-z][a-z0-9_.-]*\t$/;
const MOD_ID_ROW_AFTER = /^\t(?=[^\t]*[A-Z ])[^\t\d][^\t]*$/;

function isNotAPerson(name) {
  const n = name.toLowerCase();
  if (NOT_A_PERSON.has(n) || DEFAULT_USER_N.test(n)) return true;
  return /^\.*$/.test(n);
}

function mayHaveUserName(text) {
  const lc = text.toLowerCase();
  return lc.includes('sers') || lc.includes('home') || lc.includes('sername') || lc.includes('user.name');
}

function redactUserNames(text) {
  if (text.length < 6 || !mayHaveUserName(text)) return text;
  let s = text;
  for (const re of USER_SCANS) {
    re.lastIndex = 0;
    s = s.replace(re, (m, g1, g2) => (isNotAPerson(g2) ? m : `${g1}[USER]`));
  }
  return s;
}

function looksLikeVersion(text, start, end) {
  const after = text.slice(end);
  if (after.startsWith('.jar') || after.startsWith('+')) return true;
  const before = text.slice(Math.max(0, start - 40), start);
  if (VERSION_WORD_BEFORE.test(before)) return true;
  if (MOD_LIST_MANIFEST_AFTER.test(after)) return true;
  if (LOG_MOD_ROW_AFTER.test(after) && LOG_MOD_ROW_BEFORE.test(text.slice(0, start))) return true;
  return MOD_ID_ROW_AFTER.test(after) && MOD_ID_ROW_BEFORE.test(text.slice(0, start));
}

function redactIpv4(text) {
  IPV4.lastIndex = 0;
  return text.replace(IPV4, (m, ...rest) => {
    const offset = rest[rest.length - 2];
    return looksLikeVersion(text, offset, offset + m.length) ? m : '[IP_REDACTED]';
  });
}

const hasDigit = (s) => /\d/.test(s);

function redactCompressedIpv6(text) {
  IPV6_COMPRESSED.lastIndex = 0;
  return text.replace(IPV6_COMPRESSED, (m) => (hasDigit(m) ? '[IP_REDACTED]' : m));
}

function redactGluedIpv6(text) {
  IPV6_GLUED.lastIndex = 0;
  return text.replace(IPV6_GLUED, (m, label, addr) => (hasDigit(addr) ? `${label}[IP_REDACTED]` : m));
}

function redactOne(line) {
  let s = line.replace(URL_CREDENTIALS, '$1[REDACTED]@');
  s = s.replace(WEBHOOK_URL, '$1[REDACTED]');
  s = s.replace(AUTH_HEADER, '$1[REDACTED]');
  s = s.replace(BEARER, '$1[REDACTED]');
  if (s.toLowerCase().includes('--accesstoken')) s = s.replace(ACCESS_TOKEN_ARG, '$1[REDACTED]');
  s = s.replace(JSON_QUOTED_SECRET, '$1[REDACTED]$3');
  s = s.replace(JSON_QUOTED_ARRAY, '$1["[REDACTED]"]');
  const m = SECRET_ASSIGN.exec(s);
  s = m ? `${m[1]}[REDACTED]` : s.replace(INLINE_SECRET_ASSIGN, '$1[REDACTED]');
  s = redactUserNames(s);
  if (s.includes('Setting user: ')) s = s.replace(SETTING_USER, '$1<player>');
  s = redactIpv4(s);
  s = s.replace(IPV6_FULL, '[IP_REDACTED]');
  s = redactCompressedIpv6(s);
  s = redactGluedIpv6(s);
  s = s.replace(UUID, '[UUID_REDACTED]');
  return s;
}

/** One redactor for one entry, fed line by line. It remembers whether it is inside a PEM private key block. */
export function redactSession() {
  let inPem = false;
  function line(text) {
    if (text == null || text === '') return text == null ? '' : text;
    if (text.endsWith('\r')) return `${line(text.slice(0, -1))}\r`;
    if (inPem) {
      if (PEM_END.test(text)) { inPem = false; return text; }
      return '[REDACTED]';
    }
    const begin = PEM_BEGIN.exec(text);
    if (begin) {
      const before = text.slice(0, begin.index);
      const rest = text.slice(begin.index + begin[0].length);
      const end = PEM_END.exec(rest);
      if (end) return `${redactOne(before)}${begin[0]}[REDACTED]${redactOne(rest.slice(end.index))}`;
      inPem = true;
      return `${redactOne(before)}${begin[0]}${rest === '' ? '' : '[REDACTED]'}`;
    }
    return redactOne(text);
  }
  return { line };
}

/** One line on its own, like SupportRedactor.redactLine. */
export function redactLine(text) {
  return redactSession().line(text);
}
