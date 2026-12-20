/**
 * Port of ModIssueAdvisor.java (DR subset) + G-05 reconcileWithCrashes.
 */
import { ModErrorCategory, isClientOnlyRow } from './modErrorCategory.js';
import { format } from './rulebook/formatter.js';
import { decideAll } from './rulebook/decide.js';
import { redactLine } from './redactLine.js';
import { tells, rowWords, leading, oneRowPerMod, provenCounts } from './modLogCause.js';

const MAX_RECOMMENDATIONS = 12;
const NO_MOD = new Set(['client_noise', 'unknown', 'multiple']);
const ACTIVE_RUNTIME_KINDS = new Set([
  'mod_runtime',
  'watchdog',
  'watchdog_pregen',
  'watchdog_followup',
]);

function str(o, key) {
  return o?.[key] ?? null;
}

const CATEGORIES = Object.values(ModErrorCategory);

/** One advice sentence from the rulebook's text map (text.dradvice.*). A missing entry shows its id, as the crash narrator does. */
function say(text, id, values) {
  return text && Object.hasOwn(text, id) ? format(text[id], values) : id;
}

const DR_PREFIX = 'text.dradvice.';
const COMMON_PREFIX = 'text.common.';

/** A DR advice sentence id by its short name. Only the frozen advice below (no rule answered) uses this. */
function dr(name) {
  return DR_PREFIX + name;
}

function keep(pairs) {
  return new Map(pairs.map(([from, to]) => [from, dr(to)]));
}

/**
 * Where the DR viewer worded a row differently from the game at HEAD, it keeps its own words (R15b D22: the
 * DR advice snapshots do not move). Per field: the game's text id the rule names -> the DR viewer's text id.
 * Any other id, including one a local rule names, is read as the rule names it. The DR viewer has its own
 * sentences for corrupt, load-failed, server-config, missing-item and compat rows, and the default sentences
 * for every other category. severity: category -> { the game's built-in word -> the DR viewer's word }. No category is kept now:
 * the client-only rule moved to the known-issue path.
 */
export const DR_KEEPS = Object.freeze({
  why: keep([
    [dr('mod_why_missing_item'), 'why_missing_item'],
    [dr('mod_why_compat'), 'why_compat'],
    [dr('mod_why_format'), 'why_default'],
    [dr('mod_why_registry'), 'why_default'],
    [dr('mod_why_loot'), 'why_default'],
    [dr('mod_client_what'), 'why_default'],
    [`${COMMON_PREFIX}engine_packaging_why`, 'why_default'],
  ]),
  fix: keep([
    [dr('mod_fix_missing_item'), 'fix_missing_item'],
    [dr('mod_fix_compat'), 'fix_compat'],
    [dr('mod_fix_default'), 'fix_default'],
    [dr('action_format'), 'fix_default'],
    [dr('mod_fix_registry'), 'fix_default'],
    [dr('mod_fix_loot'), 'fix_default'],
    [dr('mod_client_worry'), 'fix_default'],
    [dr('mod_fix_engine_packaging'), 'fix_default'],
  ]),
  install_hint: keep([
    [dr('mod_hint_compat'), 'hint_compat'],
    [dr('mod_hint_format'), 'hint_default'],
    [dr('mod_hint_registry'), 'hint_default'],
    [dr('mod_hint_loot'), 'hint_default'],
    [dr('mod_hint_client'), 'hint_default'],
    [`${COMMON_PREFIX}engine_packaging_install_hint`, 'hint_default'],
  ]),
  steps: keep([]),
  partner_default: keep([[dr('mod_partner_default'), 'partner_other']]),
  severity: Object.freeze({}),
});

const MOD_FAMILY = 'mod';

/** The sentences the built-in rules name for the rows of modLogCause.js. A rule that names another one keeps its words. */
const BUILTIN_WHY = new Set(['mod_why_missing_item', 'mod_why_compat', 'mod_why_format', 'mod_why_registry', 'mod_why_loot',
  'log_why_load', 'log_why_version', 'log_why_corrupt', 'log_why_config', 'why_default'].map(dr).concat(`${COMMON_PREFIX}engine_packaging_why`));

function applyUpdateAction(text, rec, category, modId) {
  const partner = say(text, dr('partner_paired'), {});
  switch (category.id) {
    case 'recipe_compat':
      rec.action = 'pair_update';
      rec.action_detail = say(text, dr('action_pair_update'), { mod: modId, partner });
      break;
    case 'recipe_missing_item':
    case 'registry_missing':
      rec.action = 'install';
      rec.action_detail = say(text, dr('action_install'), { mod: modId });
      break;
    case 'recipe_format':
      rec.action = 'update';
      rec.action_detail = say(text, dr('action_format'), { mod: modId });
      break;
    default:
      break;
  }
}

function dependencyLabel(text, dep) {
  return dep.min_version
    ? say(text, dr('dep_label_min'), { dep: dep.mod_id, min: dep.min_version })
    : dep.mod_id;
}

/** "Mod X requires Y 1.3 or above": the fix is to add or update Y, not to remove X. */
function applyMissingDependency(text, rec, modId, deps) {
  const dep = deps[0];
  const need = dependencyLabel(text, dep);
  rec.missing_dependencies = deps;
  // installed: null = the log says not installed, a string = the older version it has, absent = log did not say
  rec.why = dep.installed === null
    ? say(text, dr('dep_why_missing'), { mod: modId, need, dep: dep.mod_id })
    : dep.installed
      ? say(text, dr('dep_why_older'), { mod: modId, need, dep: dep.mod_id, installed: dep.installed })
      : say(text, dr('dep_why_needs'), { mod: modId, need });
  rec.fix = dep.installed
    ? say(text, dr('dep_fix_update'), {
      dep: dep.mod_id,
      target: dep.min_version || say(text, dr('dep_target_asked'), { mod: modId }),
      mod: modId,
    })
    : say(text, dr('dep_fix_install'), { need, mod: modId });
  rec.fix_steps = [
    say(text, dr('dep_step_backup'), {}),
    say(text, dr('dep_step_download'), { need }),
    dep.installed
      ? say(text, dr('dep_step_put_old'), { dep: dep.mod_id, installed: dep.installed })
      : say(text, dr('dep_step_put'), {}),
    say(text, dr('dep_step_start'), {}),
    say(text, dep.installed ? dr('dep_step_rather_update') : dr('dep_step_rather_add'), { dep: dep.mod_id, mod: modId }),
  ];
  if (deps.length > 1) {
    rec.fix_steps.splice(2, 0, say(text, dr('dep_step_also'), {
      mod: modId,
      others: deps.slice(1).map((d) => dependencyLabel(text, d)).join(', '),
    }));
  }
  rec.action = 'install';
  rec.action_detail = dep.installed
    ? say(text, dr('dep_action_update'), { dep: dep.mod_id, target: dep.min_version || say(text, dr('dep_target_newer'), {}) })
    : say(text, dr('dep_action_install'), { need });
}

/** Same rule as ModIssueAdvisor.isSevere (LL2 #1): a version mismatch alone is not a failed mod. */
function isSevere(category, cats) {
  if (!category || category.severityRank < 4) return false;
  if (category.id === 'mod_version_mismatch') {
    return Object.entries(cats ?? {}).some(([id, n]) => id !== category.id && Number(n) > 0);
  }
  return true;
}

/**
 * LL4 #2: a missing access transformer line on its own is info. NeoForge skips the entry and keeps loading, so the
 * row carries no action, no remove-the-mod steps and no blocking. Twin of ModIssueAdvisor.quietAccessTransformer.
 */
function quietAccessTransformer(text, rec, modId) {
  const why = say(text, dr('why_version_mismatch_alone'), { mod: modId });
  const fix = say(text, dr('fix_version_mismatch_alone'), { mod: modId });
  // The bundle may predate the new ids; then the old sentences stay rather than showing a bare id.
  if (why !== dr('why_version_mismatch_alone')) {
    rec.why = why;
    rec.explanation = why;
  }
  if (fix !== dr('fix_version_mismatch_alone')) rec.fix = fix;
  rec.action_needed = false;
  rec.worry_level = 'informational';
  for (const key of ['action', 'action_detail', 'parent_mod', 'parent_note', 'should_worry']) delete rec[key];
  if ('blocking' in rec) rec.blocking = false;
}

function buildRecommendation(text, modId, category, total, cats, row) {
  const rec = {
    mod_id: modId,
    category: category.id,
    count: total,
    severity: category.id === 'mod_version_mismatch' ? 'info'
      : category.severityRank >= 4 ? 'warning' : category.severityRank >= 2 ? 'info' : 'low',
    by_category: { ...cats },
  };
  if (row.sample_line) rec.sample_line = redactLine(String(row.sample_line));
  if (row.top_recipes) rec.top_recipes = row.top_recipes;
  if (row.boot_only) rec.boot_only = true;

  switch (category.id) {
    case 'mod_version_mismatch':
      rec.why = say(text, dr('log_why_version'), { mod: modId });
      rec.fix = say(text, dr('log_step_match'), { mod: modId });
      rec.fix_steps = ['log_step_look_backup', 'log_step_match', 'log_step_author'].map((id) => say(text, dr(id), { mod: modId }));
      break;
    case 'mod_corrupt':
      rec.why = say(text, dr('log_why_corrupt'), { mod: modId });
      rec.fix = say(text, dr('log_step_match'), { mod: modId });
      rec.fix_steps = ['log_step_corrupt', 'log_step_match', 'log_step_author'].map((id) => say(text, dr(id), { mod: modId }));
      break;
    case 'mod_load_failed':
      if (row.missing_dependencies?.length) {
        applyMissingDependency(text, rec, modId, row.missing_dependencies);
        return rec;
      }
      rec.why = say(text, dr('log_why_load'), { mod: modId });
      rec.fix = say(text, dr('log_step_match'), { mod: modId });
      rec.fix_steps = ['log_step_load', 'log_step_match', 'log_step_author'].map((id) => say(text, dr(id), { mod: modId }));
      break;
    case 'server_config_corrupt':
      rec.why = say(text, dr('log_why_config'), { mod: modId });
      rec.fix = say(text, dr('log_step_config_fix'), {});
      rec.fix_steps = ['log_step_config_read', 'log_step_config_none', 'log_step_config_fix'].map((id) => say(text, dr(id), {}));
      break;
    case 'recipe_missing_item':
      rec.why = say(text, dr('why_missing_item'), { mod: modId });
      rec.fix = say(text, dr('fix_missing_item'), { mod: modId });
      rec.install_hint = say(text, dr('hint_missing_item'), { mod: modId });
      break;
    case 'recipe_compat':
      rec.why = say(text, dr('why_compat'), { mod: modId, partner: say(text, dr('partner_other'), {}) });
      rec.fix = say(text, dr('fix_compat'), {});
      rec.install_hint = say(text, dr('hint_compat'), {});
      break;
    default:
      rec.why = say(text, dr('why_default'), { mod: modId, total: String(total) });
      rec.fix = say(text, dr('fix_default'), {});
      rec.install_hint = say(text, dr('hint_default'), { mod: modId });
  }

  applyUpdateAction(text, rec, category, modId);
  return rec;
}

/** The severity word the report uses, as the game writes it: warning stays warning, the log_noise verdict reads low. */
function severityWord(d, categoryId) {
  let word;
  if (d.severity === 'critical' || d.severity === 'warning') word = d.severity;
  else word = d.verdict === 'log_noise' ? 'low' : 'info';
  return DR_KEEPS.severity[categoryId]?.[word] ?? word;
}

/** The text id the rule names for a field, or the DR viewer's own twin for it. Null when the rule names none. */
function ruleId(d, field, id = d.data[field]) {
  if (typeof id !== 'string' || !id) return null;
  return DR_KEEPS[field]?.get(id) ?? id;
}

function ruleWords(text, d, field, values) {
  const id = ruleId(d, field);
  return id === null ? '' : say(text, id, values);
}

/** The advice for one mod row from the rule that answered it (R15b spec 5.7). Same fields and order as the frozen one. */
function ruleRecommendation(text, d, modId, category, total, cats, row) {
  const data = d.data;
  const rec = {
    mod_id: modId,
    category: category.id,
    count: total,
    severity: severityWord(d, category.id),
    by_category: { ...cats },
  };
  if (row.sample_line) rec.sample_line = redactLine(String(row.sample_line));
  if (row.top_recipes) rec.top_recipes = row.top_recipes;
  if (row.boot_only) rec.boot_only = true;

  // A load failure that names its missing dependencies gets the dependency words, which only the DR viewer has.
  if (category.id === 'mod_load_failed' && row.missing_dependencies?.length) {
    applyMissingDependency(text, rec, modId, row.missing_dependencies);
    return rec;
  }

  const values = { mod: modId, total: String(total), partner: ruleWords(text, d, 'partner_default', {}) };
  rec.why = ruleWords(text, d, 'why', values);
  rec.fix = ruleWords(text, d, 'fix', values);
  if (typeof data.install_hint === 'string') rec.install_hint = ruleWords(text, d, 'install_hint', values);
  if (Array.isArray(data.steps)) {
    rec.fix_steps = data.steps.map((id) => say(text, ruleId(d, 'steps', String(id)), values));
  }
  if (typeof data.action === 'string' && data.action) {
    rec.action = data.action;
    rec.action_detail = ruleWords(text, d, 'action_detail', {
      mod: modId,
      partner: ruleWords(text, d, 'action_partner_default', {}),
    });
  }
  return rec;
}

/** The book's own text map, or undefined when the book has none or cannot be read. */
function bookText(book) {
  try {
    return book ? book.text : undefined;
  } catch {
    return undefined;
  }
}

/** The rule's answer for one mod row, or null when no rule gave one with words (the frozen advice answers then). */
function ruleDecision(book, category, total, row, priorityCrash) {
  if (!book) return null;
  const facts = {
    'mod.error_category': category.id,
    'mod.category_rank': category.severityRank,
    'mod.error_count': total,
    'mod.boot_only': row.boot_only === true,
    'mod.priority_crash': priorityCrash,
  };
  const d = decideAll(book, facts, [MOD_FAMILY], () => null)[MOD_FAMILY];
  return d && d.data && typeof d.data.why === 'string' ? d : null;
}

function hasActiveRuntimeCrash(optional) {
  const summaries = optional?.crash_summaries || [];
  return summaries.some((c) => {
    if (c.historical || c.acknowledged) return false;
    const kind = c.failure_kind || '';
    return ACTIVE_RUNTIME_KINDS.has(kind) || kind.startsWith('watchdog');
  });
}

/**
 * G-05: when an active runtime crash exists, demote boot-only / boot mod_corrupt
 * recommendations so they do not headline over the real Fix advice.
 */
export function reconcileWithCrashes(recommendations, optional) {
  if (!recommendations?.length || !hasActiveRuntimeCrash(optional)) {
    return recommendations || [];
  }

  const demoted = [];
  const kept = [];
  for (const rec of recommendations) {
    const bootHygiene = rec.boot_only === true
      || rec.category === 'mod_corrupt'
      || (rec.by_category && rec.by_category.mod_corrupt && !rec.by_category.mod_load_failed);
    if (bootHygiene) {
      const copy = {
        ...rec,
        severity: 'info',
        demoted: true,
        demotion_reason: 'boot_hygiene',
        blocking: false,
      };
      demoted.push(copy);
    } else {
      kept.push(rec);
    }
  }
  // Crash-linked / runtime advice stays first; boot hygiene last
  return [...kept, ...demoted];
}

/** Names the installed mod this one adds to: an installed id that is a prefix of the mod id (4+ letters). */
function addParentModStep(text, rec, modId, optional) {
  let parent = null;
  for (const m of optional?.mods ?? []) {
    const id = str(m, 'id');
    if (id.length >= 4 && id !== modId && modId.startsWith(id) && (!parent || id.length > str(parent, 'id').length)) {
      parent = m;
    }
  }
  if (!parent) return;
  const name = str(parent, 'name') || str(parent, 'id');
  const version = str(parent, 'version') || '?';
  const step = say(text, dr('version_parent_step'), { mod: modId, parent: name, version });
  rec.parent_mod = name;
  rec.parent_note = step;
}

/**
 * @param {object} optional the staging's optional block
 * @param {Record<string,string>} [text] the rulebook text map (bundle.text); the advice sentences are its text.dradvice.* entries
 * @param {object} [book] the rulebook bundle this run uses; its advice.mod.* rules decide each row. Without one,
 *   or for a row no rule answers, the frozen advice above answers.
 */
export function analyzeModIssues(optional, text, book) {
  const words = text || bookText(book);
  const priorityCrash = hasActiveRuntimeCrash(optional);
  const recommendations = [];
  const severeIssues = [];
  const seen = new Set();

  const errors = oneRowPerMod(optional?.mod_log_errors, CATEGORIES, isClientOnlyRow);
  const ranked = [...errors].sort((a, b) => (b.total || 0) - (a.total || 0));

  for (const row of ranked) {
    if (recommendations.length >= MAX_RECOMMENDATIONS) break;
    const modId = str(row, 'mod_id');
    // A word the reader uses for lines of no mod is no mod to give advice about.
    if (!modId || NO_MOD.has(modId)) continue;
    const total = row.total || 0;
    const cats = row.by_category || {};
    const topCat = Object.keys(cats).length ? leading(row, CATEGORIES) : null;
    if (!topCat) continue;
    const key = `${modId}:${topCat.id}`;
    if (seen.has(key)) continue;
    seen.add(key);

    // A chat line or a quote that has the words of a failed load is no failed load.
    const unproven = Array.isArray(row.unproven) && row.unproven.includes(topCat.id);
    const severe = isSevere(topCat, provenCounts(row));
    const d = ruleDecision(book, topCat, total, row, priorityCrash);
    const rec = d
      ? ruleRecommendation(words, d, modId, topCat, total, cats, row)
      : buildRecommendation(text, modId, topCat, total, cats, row);
    // A load failure that names its missing dependencies keeps the dependency words, which only the DR viewer has.
    const builtin = !d || BUILTIN_WHY.has(d.data.why);
    const cause = tells(topCat.id) && builtin && !rec.missing_dependencies ? rowWords(words ?? text, modId, topCat.id, row, !severe) : null;
    if (cause) {
      // LL4 task 14: what the lines prove, the same words as the issue row, and no update that nothing proves.
      rec.why = cause.why;
      // A serious row says the backup first, also where only the fix is shown.
      rec.fix = topCat.severityRank >= 4 && !unproven ? `${cause.steps[0]} ${cause.steps[1]}` : cause.steps[1];
      rec.fix_steps = cause.steps;
      if (topCat.severityRank < 4) for (const key of ['install_hint', 'action', 'action_detail']) delete rec[key];
    }
    if (topCat.id === 'mod_version_mismatch') {
      addParentModStep(words, rec, modId, optional);
      if (!severe && !unproven) quietAccessTransformer(words, rec, modId);
      else if (!unproven) rec.action_needed = true;
    }
    if (unproven) {
      // Nothing is proven, so the advice row is as quiet as the issue row.
      rec.severity = 'info';
      rec.action_needed = false;
      rec.worry_level = 'informational';
      for (const key of ['should_worry', 'parent_mod', 'parent_note', 'action', 'action_detail', 'install_hint']) delete rec[key];
      if ('blocking' in rec) rec.blocking = false;
    }
    recommendations.push(rec);
    if (severe && !unproven && total > 0 && !rec.boot_only) {
      severeIssues.push({ modId, message: rec.fix, category: topCat.id });
    }
  }

  const reconciled = reconcileWithCrashes(recommendations, optional);
  // Drop severe flags for demoted boot hygiene
  const demotedIds = new Set(
    reconciled.filter((r) => r.demoted).map((r) => `${r.mod_id}:${r.category}`),
  );
  const filteredSevere = severeIssues.filter(
    (s) => !demotedIds.has(`${s.modId}:${s.category}`),
  );

  return { recommendations: reconciled, severeIssues: filteredSevere };
}
