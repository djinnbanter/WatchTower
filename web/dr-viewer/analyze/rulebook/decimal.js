/**
 * Exact decimal arithmetic for the text formatter and the canonical JSON writer, so digits come out the
 * same as Java's BigDecimal. Internal to the rulebook twin; no other file in the DR viewer needs it.
 *
 * A Dec is { u: BigInt, s: number } and means u * 10^-s. A JavaScript number becomes a Dec through its
 * shortest round-trip digits, which is what `new BigDecimal(Double.toString(d))` does on Java 19 and later.
 * Known difference: Double.MIN_VALUE is "4.9E-324" in Java and "5e-324" in JavaScript, so its digits differ.
 * No real fact has that value.
 */

const pow10 = (n) => 10n ** BigInt(n);

/** Dec of a finite JavaScript number. */
export function fromNumber(x) {
  if (x === 0) return { u: 0n, s: 0 };
  const neg = x < 0;
  const [mant, exp] = Math.abs(x).toExponential().split('e');
  const digits = mant.replace('.', '');
  const fraction = mant.includes('.') ? mant.length - 2 : 0;
  const u = BigInt(digits);
  return { u: neg ? -u : u, s: fraction - Number(exp) };
}

export function signum(d) {
  return d.u < 0n ? -1 : d.u > 0n ? 1 : 0;
}

export function abs(d) {
  return d.u < 0n ? { u: -d.u, s: d.s } : d;
}

/** Integer division of a non-negative num by a positive den, rounding half up. */
function divHalfUp(num, den) {
  const q = num / den;
  const r = num % den;
  return r * 2n >= den ? q + 1n : q;
}

/** BigDecimal.setScale(scale, RoundingMode.HALF_UP). Half up rounds away from zero on a tie. */
export function setScale(d, scale) {
  if (scale >= d.s) return { u: d.u * pow10(scale - d.s), s: scale };
  const neg = d.u < 0n;
  const q = divHalfUp(neg ? -d.u : d.u, pow10(d.s - scale));
  return { u: neg ? -q : q, s: scale };
}

export function multiplyInt(d, n) {
  return { u: d.u * BigInt(n), s: d.s };
}

/** BigDecimal.divide(divisor, scale, HALF_UP) for a non-negative dividend and a whole-number divisor. */
export function divideInt(d, n, scale) {
  let num = d.u * pow10(scale);
  let den = BigInt(n);
  if (d.s > 0) den *= pow10(d.s);
  else num *= pow10(-d.s);
  const neg = num < 0n;
  const q = divHalfUp(neg ? -num : num, den);
  return { u: neg ? -q : q, s: scale };
}

export function compareTo(a, b) {
  const s = Math.max(a.s, b.s);
  const x = a.u * pow10(s - a.s);
  const y = b.u * pow10(s - b.s);
  return x < y ? -1 : x > y ? 1 : 0;
}

/** BigDecimal.toPlainString() for a scale of zero or more. */
export function toPlainString(d) {
  if (d.s <= 0) return (d.u * pow10(-d.s)).toString();
  const neg = d.u < 0n;
  let digits = (neg ? -d.u : d.u).toString();
  if (digits.length <= d.s) digits = '0'.repeat(d.s - digits.length + 1) + digits;
  const cut = digits.length - d.s;
  return `${neg ? '-' : ''}${digits.slice(0, cut)}.${digits.slice(cut)}`;
}

/**
 * Finding.number: whole numbers as integer digits, everything else as the shortest decimal that reads back
 * the same, never with an exponent. Negative zero is "0" and a number that is not finite is "null".
 */
export function number(x) {
  if (typeof x === 'bigint') return x.toString();
  if (!Number.isFinite(x)) return 'null';
  if (x === 0) return '0';
  let d = fromNumber(x);
  while (d.s > 0 && d.u % 10n === 0n) d = { u: d.u / 10n, s: d.s - 1 };
  return d.s <= 0 ? (d.u * pow10(-d.s)).toString() : toPlainString(d);
}
