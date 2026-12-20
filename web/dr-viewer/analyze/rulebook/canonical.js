/**
 * Canonical JSON for a list of findings: the same bytes as Finding.canonicalJson in
 * watchtower-core/.../core/rulebook/Finding.java, which is the authority.
 *
 * Object keys are sorted by UTF-16 code unit and there is no white space. Whole numbers are written as
 * integers and other numbers as the shortest decimal that reads back the same (no exponent). Quote,
 * backslash, new line, carriage return and tab use short escapes, other control characters use \u00xx
 * in lower-case hex, and every other character is written as it is.
 */
import { number } from './decimal.js';

const MAX_DEPTH = 60;

function str(s) {
  let out = '"';
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    switch (c) {
      case 0x22: out += '\\"'; break;
      case 0x5c: out += '\\\\'; break;
      case 0x0a: out += '\\n'; break;
      case 0x0d: out += '\\r'; break;
      case 0x09: out += '\\t'; break;
      default:
        out += c < 0x20 ? `\\u${c.toString(16).padStart(4, '0')}` : s[i];
    }
  }
  return `${out}"`;
}

function write(v, depth) {
  if (depth > MAX_DEPTH) throw new Error('A finding is nested too deeply to write.');
  if (v === null || v === undefined) return 'null';
  if (typeof v === 'string') return str(v);
  if (typeof v === 'boolean') return v ? 'true' : 'false';
  if (typeof v === 'number' || typeof v === 'bigint') return number(v);
  if (Array.isArray(v)) return `[${v.map((x) => write(x, depth + 1)).join(',')}]`;
  if (typeof v === 'object') {
    const keys = Object.keys(v).sort();
    return `{${keys.map((k) => `${str(k)}:${write(v[k], depth + 1)}`).join(',')}}`;
  }
  return str(String(v));
}

function asMap(f) {
  const t = f.text || {};
  return {
    ruleId: f.ruleId,
    showsOn: f.showsOn,
    priority: f.priority,
    result: f.result || {},
    text: {
      title: t.title ?? '',
      summary: t.summary ?? '',
      detail: t.detail ?? '',
      fixSteps: t.fixSteps ?? [],
    },
    data: f.data || {},
    source: f.source ?? '',
    rulebookVersion: f.rulebookVersion ?? '',
    matchedFacts: f.matchedFacts || {},
  };
}

/** canonicalFindings(findings) is one JSON text for a list of findings. */
export function canonicalFindings(findings) {
  return write(findings.map(asMap), 0);
}
