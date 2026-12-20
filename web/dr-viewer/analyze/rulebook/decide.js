/**
 * One advice answer per family from one rulebook pass (R15b spec 5.7). The DR twin of AdviceRules.decideAll
 * for a single book: the winner of a family is the first advice finding, in the runner's priority order, whose
 * result.data.family names it. A family no rule answers, a winner whose severity is present but not a schema word,
 * a missing book and a pass that throws all give fallback(family). A winner with no severity is accepted with
 * severity '' (AdviceRules.collect blocks only a present, non-schema word).
 */
import { run, typeFacts } from './runner.js';

const SEVERITY_WORDS = new Set(['critical', 'warning', 'info']);

function familyOf(finding) {
  const f = finding?.result?.data?.family;
  return typeof f === 'string' && f.trim() ? f.trim() : null;
}

/**
 * @param {object|null} book a rulebook bundle (builtin.json.gz shape)
 * @param {Record<string, unknown>} facts plain fact values; those the book's catalogue does not list are left out
 * @param {string[]} families the families to answer
 * @param {(family: string) => any} fallback the answer for a family no rule decides
 * @param {object} [opts] passed to run (scope, source, windows)
 * @returns {Record<string, any>} family -> { ruleId, verdict, severity, data, fromFallback: false } or fallback(family)
 */
export function decideAll(book, facts, families, fallback, opts) {
  const won = new Map();
  const want = new Set((families || []).filter((f) => typeof f === 'string' && f.trim()).map((f) => f.trim()));
  if (book && Array.isArray(book.rules) && want.size) {
    try {
      const known = new Set((Array.isArray(book.facts) ? book.facts : []).map((f) => f.name));
      const raw = {};
      for (const [k, v] of Object.entries(facts || {})) {
        if (known.has(k) && v !== null && v !== undefined) raw[k] = v;
      }
      const out = run(book, typeFacts(book, raw), {}, undefined, opts);
      for (const finding of out.findings) {
        if (finding.showsOn !== 'advice') continue;
        const family = familyOf(finding);
        if (family === null || !want.has(family) || won.has(family)) continue;
        const raw = finding.result?.severity;
        const severity = typeof raw === 'string' ? raw.trim() : raw;
        const ok = raw === undefined || raw === null || SEVERITY_WORDS.has(severity);
        won.set(family, ok ? {
          ruleId: finding.ruleId,
          verdict: typeof finding.result.verdict === 'string' ? finding.result.verdict : '',
          severity: ok && typeof severity === 'string' ? severity : '',
          data: finding.result.data || {},
          fromFallback: false,
        } : null);
      }
    } catch {
      won.clear();
    }
  }
  const answers = {};
  for (const f of families || []) {
    const t = typeof f === 'string' ? f.trim() : '';
    const d = t ? won.get(t) : undefined;
    answers[f] = d ? d : fallback(f);
  }
  return answers;
}
