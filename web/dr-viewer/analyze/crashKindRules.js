/**
 * The built-in rules that decide a crash's failure_kind, for the Disaster Recovery viewer.
 * Same job as the Java CrashKindRules: the rules own the kind. The classifier only senses facts and keeps the
 * extraction (suspect, hints, details) for the rule that wins. When several kind rules match, the one with the
 * highest priority wins and its id is the row's rule_id.
 */
import { buildRuleFacts, crashSensed } from './drFactsBuilder.js';
import { run as runRulebook, typeFacts } from './rulebook/runner.js';
import { resolveLimits } from './rulebook/limits.js';
import { installHintText } from './hintText.js';

/** Rule id to the category its kind has always had. A rule listed here owns the kind when it matches. */
export const CATEGORY = Object.freeze({
  'crash.world.nbt-corrupt': 'host_resource',
  'crash.world.data-file-corrupt': 'host_resource',
  'crash.watchdog.pregen': 'host_resource',
  'crash.watchdog.fired': 'host_resource',
  'crash.host.resource': 'host_resource',
  'crash.host.disk-full': 'host_resource',
  'crash.host.open-files': 'host_resource',
  'crash.host.file-access': 'host_resource',
  'crash.mod.load-mixin': 'mod',
  'crash.mod.load-mixin-conflict': 'mod',
  'crash.mod.load-config': 'mod',
  'crash.mod.load-asset': 'mod',
  'crash.mod.load-duplicate': 'mod',
  'crash.mod.load-provider-mismatch': 'mod',
  'crash.mod.load-worldgen': 'mod',
  'crash.mod.load-compat': 'mod',
  'crash.mod.load-ecosystem': 'mod',
  'crash.mod.load-kubejs-datapack': 'mod',
  'crash.platform.mismatch': 'loader',
  'crash.env.lock': 'host_resource',
  'crash.mod.load-dependency': 'mod',
  'crash.mod.load-error': 'mod',
  'crash.mod.load-script': 'mod',
  'crash.mod.runtime': 'mod',
  'crash.loader.failed': 'loader',
  // LL2 crash rules, same map as CrashKindRules.java.
  'crash.mod.client-on-server': 'mod',
  'crash.mod.mekanism-cap-cache': 'mod',
  'crash.mod.carryon-potion': 'mod',
  'crash.mod.intdyn-unbound': 'mod',
  'crash.mod.quark-double-namespace': 'mod',
  'crash.mod.kotlin-missing-library': 'mod',
  'crash.mod.mixin-injection-failed': 'mod',
  'crash.world.nbt-too-big': 'host_resource',
  'crash.host.native-library-sable': 'host_resource',
  'crash.client.manual-debug': 'unknown',
  // LL4 task 12
  'crash.mod.duplicate-registry-key': 'mod',
});

export const VALID_CATEGORIES = new Set(['host_resource', 'mod', 'loader', 'unknown']);

export function sanitizeCategory(category) {
  return typeof category === 'string' && VALID_CATEGORIES.has(category) ? category : 'unknown';
}

export function isKindRule(ruleId, ruleMeta = null) {
  if (typeof ruleId !== 'string') return false;
  if (Object.hasOwn(CATEGORY, ruleId)) return true;
  const meta = ruleMeta?.get(ruleId);
  return Boolean(meta?.category && meta?.hasType);
}

/**
 * The winning kind rule's answer and its id. With no kind rule matched, the unknown answer the checks gathered,
 * and a null id.
 *
 * @param {object} sensed  the answer of senseCrash
 * @param {Array<{ruleId: string, priority: number, result?: {type?: string}}>} findings
 * @param {Map<string, object>|null} ruleMeta
 */
const NARRATED_BY_RULE = new Set(['crash.mod.duplicate-registry-key', 'crash.mod.intdyn-unbound']);

export function decideKind(sensed, findings, ruleMeta = null) {
  let best = null;
  for (const f of findings || []) {
    // A rule whose answer the checks dropped (a mixin text about another mod) never wins.
    if (!isKindRule(f.ruleId, ruleMeta) || sensed.dropped?.has(f.ruleId)) continue;
    if (best === null || f.priority > best.priority) best = f;
  }
  if (best === null) {
    return { classification: sensed.candidates['crash.other.unknown'], ruleId: null, sensed };
  }
  const candidate = sensed.candidates[best.ruleId];
  if (candidate) return { classification: candidate, ruleId: best.ruleId, sensed };
  const meta = ruleMeta?.get(best.ruleId);
  const category = Object.hasOwn(CATEGORY, best.ruleId)
    ? CATEGORY[best.ruleId]
    : sanitizeCategory(meta?.category);
  const details = NARRATED_BY_RULE.has(best.ruleId) ? { narrator_rule: best.ruleId } : {};
  const fixHints = [];
  if (meta?.category) {
    if (Array.isArray(meta.fixHints)) fixHints.push(...meta.fixHints);
    if (meta.summary) details.dynamic_summary = meta.summary;
    if (meta.title) details.dynamic_title = meta.title;
    if (meta.confidence) details.dynamic_confidence = meta.confidence;
  }
  return {
    classification: {
      category,
      failure_kind: best.result?.type ?? null,
      suspect_mod_id: null,
      primary_mod_id: meta?.noBlame ? null : sensed.primary,
      stall_mod_id: null,
      fix_hints: fixHints,
      details,
    },
    ruleId: best.ruleId,
    sensed,
  };
}

function buildRuleMeta(bundle) {
  const ruleMeta = new Map();
  for (const entry of bundle?.rules || []) {
    const r = entry?.rule ?? entry;
    if (!r || typeof r.id !== 'string') continue;
    const rawCat = r.meta?.category;
    ruleMeta.set(r.id, {
      category: typeof rawCat === 'string' && rawCat.trim() ? sanitizeCategory(rawCat.trim()) : null,
      hasType: r.result?.type != null && String(r.result.type).trim() !== '',
      noBlame: r.meta?.blame === 'none',
      title: r.text?.title || null,
      summary: r.text?.summary || null,
      fixHints: Array.isArray(r.text?.fix_steps) ? r.text.fix_steps.map(String) : [],
      confidence: r.result?.confidence || null,
    });
  }
  return ruleMeta;
}

/**
 * Builds the function that decides one crash row. It runs the built-in rules on the facts of that one crash,
 * with no server scope, like the Java side.
 *
 * @param {{ bundle: object, staging: object }} opts  bundle: the built-in rulebook; staging: the run's staging
 * @returns {(row: object, text?: string) => {classification: object, ruleId: string|null, sensed: object}}
 */
export function makeCrashDecider({ bundle, staging }) {
  const limits = resolveLimits(bundle, undefined);
  const scope = { minecraft: '', loader: '', watchtower: '' };
  const catalogue = bundle.facts;
  const lean = { optional: staging?.optional || {}, meta: {} };
  let ruleMeta = null;
  let warned = false;
  return (row, text = '') => {
    installHintText(bundle.text);
    const crash = { text, row };
    const sensed = crashSensed(lean, crash);
    let findings = [];
    try {
      if (ruleMeta === null) ruleMeta = buildRuleMeta(bundle);
      const raw = buildRuleFacts(lean, {}, { catalogue, crash });
      findings = runRulebook(bundle, typeFacts(bundle, raw), limits, undefined, { scope, source: 'BUILTIN' }).findings;
    } catch (err) {
      // A broken rule pack must not turn every crash into a thrown error: the crash answers unknown.
      // It is said once per decider, so a broken pack does not go unseen and does not flood the console.
      if (!warned) {
        warned = true;
        console.warn(`Crash rules could not run (${err?.message ?? err}); crashes read as unknown.`);
      }
      findings = [];
    }
    return decideKind(sensed, findings, ruleMeta);
  };
}
