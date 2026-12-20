/**
 * Fills the placeholders in rule text. A line-for-line twin of
 * watchtower-core/.../core/rulebook/TextFormatter.java; the Java file is the authority.
 *
 * {fact} inserts a fact. {fact:fmt} formats it: int, 1dp, 2dp, pct, bytes, duration, time, date, and
 * {count:plural:one:many}. Digits never depend on the machine's language: no Intl, no toLocaleString.
 * A fact with no value shows "unknown" and adds one note.
 */
import { fromNumber, setScale, multiplyInt, divideInt, compareTo, toPlainString, abs, signum, number } from './decimal.js';

const UNKNOWN = 'unknown';
const PLACEHOLDER = /\{([a-z][a-z0-9_.]*)(?::([^{}]*))?\}/g;
const BYTE_UNITS = ['B', 'KB', 'MB', 'GB', 'TB'];
const K = { u: 1024n, s: 0 };

const LONG_BITS = 64;
// Instant.MIN / Instant.MAX in whole seconds; Instant.ofEpochMilli throws outside these.
const INSTANT_MIN_SECOND = -31557014167219200n;
const INSTANT_MAX_SECOND = 31556889864403199n;

function note(out, message) {
  if (out) out.push({ level: 'WARNING', message });
}

function plain(v) {
  if (typeof v === 'string') return v;
  if (typeof v === 'boolean') return v ? 'yes' : 'no';
  if (typeof v === 'number') return number(v);
  if (Array.isArray(v)) return v.map(plain).join(', ');
  return String(v);
}

function decimal(n) {
  if (!Number.isFinite(n)) throw new RangeError('Infinite or NaN');
  return fromNumber(n);
}

/** BigDecimal.setScale(0, HALF_UP).longValue(): the low 64 bits as a signed long. */
function longOf(d) {
  return BigInt.asIntN(LONG_BITS, setScale(d, 0).u);
}

function bytes(value) {
  let v = abs(value);
  let unit = 0;
  while (compareTo(v, K) >= 0 && unit < BYTE_UNITS.length - 1) {
    v = divideInt(v, 1024, 12);
    unit++;
  }
  const sign = signum(value) < 0 ? '-' : '';
  if (unit === 0) return `${sign}${toPlainString(setScale(v, 0))} B`;
  let r = setScale(v, 1);
  if (compareTo(r, K) >= 0 && unit < BYTE_UNITS.length - 1) {
    r = setScale(divideInt(r, 1024, 12), 1);
    unit++;
  }
  return `${sign}${toPlainString(r)} ${BYTE_UNITS[unit]}`;
}

function duration(ms) {
  const sign = ms < 0n ? '-' : '';
  const absMs = BigInt.asIntN(LONG_BITS, ms < 0n ? -ms : ms); // Math.abs(Long.MIN_VALUE) stays negative
  if (absMs < 1000n) return `${sign}${absMs} ms`;
  const total = absMs / 1000n;
  const days = total / 86400n;
  const hours = (total % 86400n) / 3600n;
  const minutes = (total % 3600n) / 60n;
  const seconds = total % 60n;
  const parts = [];
  if (days > 0n) parts.push(`${days}d`);
  if (hours > 0n) parts.push(`${hours}h`);
  if (minutes > 0n) parts.push(`${minutes}m`);
  if (seconds > 0n) parts.push(`${seconds}s`);
  return sign + parts.join(' ');
}

function floorDiv(a, b) {
  const q = a / b;
  return a % b !== 0n && (a < 0n) !== (b < 0n) ? q - 1n : q;
}

function floorMod(a, b) {
  return a - floorDiv(a, b) * b;
}

const pad2 = (n) => String(n).padStart(2, '0');

/** Split epoch milliseconds into UTC seconds-of-day and a civil date. Throws like Instant.ofEpochMilli out of range. */
function utc(ms) {
  const epochSecond = floorDiv(ms, 1000n);
  if (epochSecond < INSTANT_MIN_SECOND || epochSecond > INSTANT_MAX_SECOND) {
    throw new RangeError('Instant exceeds minimum or maximum instant');
  }
  const days = floorDiv(epochSecond, 86400n);
  const secOfDay = Number(floorMod(epochSecond, 86400n));
  // civil-from-days (Howard Hinnant), proleptic Gregorian, same as java.time.
  const z = days + 719468n;
  const era = floorDiv(z, 146097n);
  const doe = z - era * 146097n;
  const yoe = (doe - doe / 1460n + doe / 36524n - doe / 146096n) / 365n;
  const doy = doe - (365n * yoe + yoe / 4n - yoe / 100n);
  const mp = (5n * doy + 2n) / 153n;
  const day = Number(doy - (153n * mp + 2n) / 5n + 1n);
  const month = Number(mp < 10n ? mp + 3n : mp - 9n);
  let year = yoe + era * 400n;
  if (month <= 2) year += 1n;
  return { secOfDay, year, month, day };
}

function timeText(ms) {
  const { secOfDay } = utc(ms);
  const h = Math.floor(secOfDay / 3600);
  const m = Math.floor((secOfDay % 3600) / 60);
  const s = secOfDay % 60;
  return `${pad2(h)}:${pad2(m)}:${pad2(s)} UTC`;
}

function dateText(ms) {
  const { year, month, day } = utc(ms);
  // pattern yyyy is year-of-era: 4 digits minimum, a plus sign once it needs more.
  const yoe = year >= 1n ? year : 1n - year;
  const digits = yoe.toString();
  const yyyy = digits.length > 4 ? `+${digits}` : digits.padStart(4, '0');
  return `${yyyy}-${pad2(month)}-${pad2(day)}`;
}

function cannot(name, spec, out) {
  note(out, `The text uses {${name}:${spec}} but that fact is not a number, so it shows '${UNKNOWN}'.`);
  return UNKNOWN;
}

function render(name, spec, facts, out) {
  const v = facts && Object.hasOwn(facts, name) ? facts[name] : null;
  if (v === null || v === undefined) {
    note(out, `The text uses {${name}} but that fact has no value, so it shows '${UNKNOWN}'.`);
    return UNKNOWN;
  }
  if (spec === undefined) return plain(v);
  if (spec.startsWith('plural:')) {
    const w = spec.split(':');
    if (typeof v === 'number' && w.length === 3) {
      const d = decimal(v);
      const count = toPlainString(setScale(d, 0));
      return `${count} ${compareTo(d, { u: 1n, s: 0 }) === 0 ? w[1] : w[2]}`;
    }
    return cannot(name, spec, out);
  }
  if (typeof v !== 'number') return cannot(name, spec, out);
  const d = decimal(v);
  switch (spec) {
    case 'int': return toPlainString(setScale(d, 0));
    case '1dp': return toPlainString(setScale(d, 1));
    case '2dp': return toPlainString(setScale(d, 2));
    case 'pct': return `${toPlainString(setScale(multiplyInt(d, 100), 0))}%`;
    case 'bytes': return bytes(d);
    case 'duration': return duration(longOf(d));
    case 'time': return timeText(longOf(d));
    case 'date': return dateText(longOf(d));
    default: return cannot(name, spec, out);
  }
}

/**
 * format(template, facts, notes?) fills the placeholders of one template.
 * facts is a plain object of fact name to value. notes, when given, collects { level, message } entries.
 * A null, undefined or empty template gives "".
 */
export function format(template, facts, notes) {
  if (template === null || template === undefined || template === '' || !template.includes('{')) {
    return template === null || template === undefined ? '' : template;
  }
  return template.replace(PLACEHOLDER, (_m, name, spec) => render(name, spec, facts, notes));
}
