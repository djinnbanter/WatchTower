/**
 * Port of CrashNarrator.java. The words come from the rulebook's text map (text.crash.narrator.*), the same
 * text the Java narrator reads, so both sides say the same thing. The classification comes from the kind rules
 * (crashKindRules.js); this file only chooses a sentence by failure_kind and the extraction facts.
 */
import {
  FK_MOD_CLIENT_ON_SERVER,
  isOom,
  isModLoad,
  FK_WORLD_NBT_CORRUPT,
  FK_WATCHDOG,
  FK_WATCHDOG_PREGEN,
  FK_WATCHDOG_FOLLOWUP,
  FK_MOD_RUNTIME,
  FK_HOST_RESOURCE,
  HOST_FILE_RULES,
  listedKind, FK_MOD_LOAD_MIXIN,
  FK_MOD_LOAD_MIXIN_CONFLICT,
  FK_MOD_LOAD_DUPLICATE,
  FK_MOD_LOAD_CONFIG,
  FK_MOD_LOAD_ASSET,
  FK_MOD_LOAD_WORLDGEN,
  FK_MOD_LOAD_COMPAT,
  FK_MOD_LOAD_ECOSYSTEM,
  FK_MOD_LOAD_SCRIPT,
  FK_MOD_LOAD_DEPENDENCY,
  FK_MOD_LOAD_FAILED,
  FK_PLATFORM_MISMATCH,
  FK_ENV_LOCK,
  CREATE_ISSUE_CONTRAPTION,
  sanitizeModId,
  installedIdSet,
  dependencyName,
} from './crashClassifier.js';
import { mapRow } from './legacyKindMap.js';
import { bulletText } from './loadBullets.js';
import { fatalText } from './logFatalCrash.js';
import { format } from './rulebook/formatter.js';

function str(o, key) {
  const v = o?.[key];
  return v === undefined || v === null ? null : v;
}

function isWatchdog(combined, exception, root) {
  return combined.includes('serverhangwatchdog')
    || (exception != null && exception.includes('ServerHangWatchdog'))
    || (root != null && root.includes('ServerHangWatchdog'));
}

function nonBlank(v) {
  return v != null && String(v).trim() !== '';
}

const MAX_REASON = 300;
/** What a report prints under a failure when there was no exception. It is no reason. */
const NO_EXCEPTION = 'MISSING EXCEPTION MESSAGE';

const FROM_MOD_RE = /\bfrom mod ([\w-]+)/gi;

/**
 * What the loader's own lines say about the mod: the bullet and the line under it, or null. A line about the mixin of
 * another mod is left out, since the row is not about that mod.
 */
function bulletReason(crash, mod) {
  if (mod == null) return null;
  const from = str(crash, 'source') === 'latest_log' ? fatalText(str(crash, 'log_excerpt')) : str(crash, 'loader_said');
  const said = bulletText(from, mod).split('\n')
    .map((l) => l.replace(LOG_HEAD_RE, '').replace(/§./g, '').trim().replace(/^- /, ''))
    .filter((l) => l !== '' && [...l.matchAll(FROM_MOD_RE)].every((m) => m[1].toLowerCase() === mod));
  return said.length ? [...new Set(said)].slice(0, 2).map(shortFile).join('; ') : null;
}
const LOG_HEAD_RE = /^\[[^\]]*\]\s*\[[^\]]*\]\s*(?:\[[^\]]*\]\s*)?:\s*/;
const ISSUE_FOR_RE = /Mod loading issue for:\s*([a-z0-9][\w-]*)/i;
const FAILURE_LINE_RE = /^[ \t]*Failure message:[ \t]*(.+)/;

/** The mod loading issue blocks of a text, in order, each once. Twin of CrashReportParser.loadIssues. */
function loadIssues(text) {
  const out = [];
  let mod = null;
  for (const line of String(text ?? '').split(/\r\n|[\n\r]/)) {
    if (line.startsWith('-- ')) {
      const head = ISSUE_FOR_RE.exec(line);
      mod = head ? sanitizeModId(head[1]) : null;
    }
    const m = FAILURE_LINE_RE.exec(line);
    if (m) {
      const message = m[1].trim();
      if (!out.some((i) => i.mod === mod && i.message === message)) out.push({ mod, message });
    }
  }
  return out;
}

/** One failure message line without the folder of its jar. */
function shortFile(message) {
  return String(message).trim().replace(/\bFile\s+\S*[/\\]([^/\\\s]+\.jar)/gi, '$1');
}

function firstNonBlank(...values) {
  for (const v of values) if (nonBlank(v)) return v;
  return null;
}

function truncate(s, max) {
  return s.length > max ? `${s.slice(0, max)}…` : s;
}

/**
 * @param {object} crash           the crash row
 * @param {object} classification  the answer of the kind rules (decideKind): category, failure_kind, suspect_mod_id, ...
 * @param {Record<string,string>} text  the rulebook text map (bundle.text)
 */
export function narrateCrash(crash, classification, text, mods = null, bootFailed = false) {
  const say = (id, values = {}) => (Object.hasOwn(text, id) ? format(text[id], values) : id);
  const T = (name) => `text.crash.narrator.${name}`;
  const hintsModLoad = (suspect, failureText) => {
    const hints = [];
    if (suspect != null) {
      hints.push(say(T('hint_mod_update'), { mod: suspect }));
      hints.push(say(T('hint_mod_check_log'), { mod: suspect }));
    } else {
      hints.push(say(T('hint_mod_find_failed')));
    }
    if (failureText != null && failureText.toLowerCase().includes('dependency')) {
      hints.push(say(T('hint_mod_install_dependency')));
    }
    hints.push(say(T('hint_mod_remove_recent')));
    return hints;
  };
  const hintsManualReview = () => ['hint_review_open_report', 'hint_review_search', 'hint_review_mark_reviewed']
    .map((k) => say(T(k)));

  const exception = str(crash, 'exception');
  const root = str(crash, 'root_exception');
  const causedBy = str(crash, 'caused_by');
  const modFile = str(crash, 'mod_file');
  const summary = str(crash, 'summary');
  const failure = str(crash, 'failure_message');
  const description = str(crash, 'description');
  const file = str(crash, 'file');
  const time = str(crash, 'time');
  const watchdogMs = crash.watchdog_tick_ms ?? null;

  const combined = `${exception || ''} ${modFile || ''} ${summary || ''} ${failure || ''} ${description || ''}`.toLowerCase();
  const details = classification.details || {};
  const fixHints = classification.fix_hints || [];
  let suspect = classification.suspect_mod_id;
  if (!suspect) suspect = classification.primary_mod_id;
  // With two or more failed mods, or an owner nothing proves, a mod file line is about one of them only.
  if (!suspect && nonBlank(modFile) && crash.owner_unclear !== true && !(Array.isArray(crash.failed_mods) && crash.failed_mods.length > 1)) suspect = sanitizeModId(modFile, installedIdSet(mods));
  suspect = suspect || null;
  let failureKind = classification.failure_kind;
  if (mapRow(crash).failure_kind === FK_WATCHDOG_FOLLOWUP) failureKind = FK_WATCHDOG_FOLLOWUP;
  const stallMod = classification.stall_mod_id;
  if (details.narrator_rule === 'crash.world.data-file-corrupt') {
    return {
      plain_english: say(T('data_file_corrupt')),
      likely_cause: say(T('cause_data_file_corrupt')),
      confidence: 'medium',
      fix_hints: fixHints,
      manual_review: false,
    };
  }
  const host = HOST_FILE_RULES[details.narrator_rule];
  if (host) {
    // text-ids: text.crash.narrator.disk_full, text.crash.narrator.open_files, text.crash.narrator.file_access
    return {
      plain_english: say(T(host)),
      likely_cause: say(T(`cause_${host}`)),
      confidence: 'high',
      fix_hints: fixHints,
      manual_review: false,
    };
  }
  if (details.narrator_rule === 'crash.mod.kotlin-missing-library') {
    return {
      plain_english: say(T('kotlin_missing_library')),
      likely_cause: say(T('cause_kotlin_missing_library')),
      confidence: 'high',
      fix_hints: fixHints,
      manual_review: false,
    };
  }
  if (nonBlank(details.dynamic_summary)) {
    return {
      plain_english: String(details.dynamic_summary),
      likely_cause: nonBlank(details.dynamic_title) ? String(details.dynamic_title) : say(T('cause_unknown')),
      confidence: nonBlank(details.dynamic_confidence) ? String(details.dynamic_confidence) : 'high',
      fix_hints: fixHints,
      manual_review: false,
    };
  }
  const lowerRange = (version) => say('text.crash.range.lower', { version });
  const result = (plain, cause, confidence, hints) => ({
    plain_english: plain,
    likely_cause: cause,
    confidence,
    fix_hints: hints,
    manual_review: false,
  });

  // A mod that failed to load, in the words of the log: the named failure blocks of a log with no crash report, else
  // the parsed failure message and the first line under it. Only with neither does WatchTower say it cannot tell.
  const modLoadFailed = (noReasonText) => {
    let hints = fixHints.length > 0 ? fixHints : hintsModLoad(suspect, failure);
    const cause = say(T('cause_mod_load'));
    const failedMods = Array.isArray(crash?.failed_mods) ? crash.failed_mods.map(String) : [];
    if (failedMods.length > 1) {
      return result(say(T('mod_load_many'), { count: String(failedMods.length), list: failedMods.join(', ') }), cause, 'high',
        // The steps of a client-only mod are about the mods the loader's own lines name, so they stay above the list step.
        [...(failureKind === FK_MOD_CLIENT_ON_SERVER ? fixHints : []), say(T('hint_mod_listed_one_by_one'))]);
    }
    let mod = suspect;
    let reason = null;
    const messages = nonBlank(failure) ? String(failure).split(/\r?\n/) : [];
    if (messages.length) reason = shortFile(messages.join('; '));
    // "MISSING EXCEPTION MESSAGE" is the loader saying nothing, so that one line is not quoted.
    const first = String(str(crash, 'failure_detail') ?? '').split(/\r?\n/).map((l) => l.trim())
      .find((l) => l && !l.includes(NO_EXCEPTION));
    if (first != null && messages.length < 2) {
      let line = first;
      if (suspect != null && line.startsWith(`${suspect}: `)) line = line.slice(suspect.length + 2);
      reason = reason == null ? line : `${reason}; ${line}`;
    }
    if (reason == null) {
      const issues = loadIssues(str(crash, 'log_excerpt'));
      if (issues.length > 1) {
        const items = issues.map((i) => (i.mod != null ? `${i.mod}: ` : '') + shortFile(i.message));
        return result(say(T('mod_load_list'), { list: items.join('; ') }), cause, 'high',
          suspect != null ? hints : [say(T('hint_mod_fix_listed'))]);
      }
      if (issues.length === 1) {
        const i = issues[0];
        reason = shortFile(i.message);
        if (mod == null && i.mod != null) {
          mod = i.mod;
          hints = [say(T('hint_mod_fix_listed'))];
        } else if (i.mod != null && i.mod !== mod) {
          reason = `${i.mod}: ${reason}`;
        }
      }
      if (reason == null) reason = bulletReason(crash, mod);
    }
    let plain;
    if (reason != null) {
      const shown = truncate(reason, MAX_REASON);
      plain = mod != null ? say(T('mod_load_reason'), { mod, reason: shown }) : say(T('mod_load_unnamed_reason'), { reason: shown });
    } else {
      plain = mod != null ? say(T(noReasonText), { mod }) : say(T('mod_load_unnamed'));
    }
    return result(plain, cause, mod != null ? 'high' : 'medium', hints);
  };

  if (listedKind(crash, failureKind)) return modLoadFailed('mod_load_generic');

  if (failureKind === FK_MOD_LOAD_MIXIN) {
    const config = details.mixin_config ?? null;
    // With a config named, only the owner of that config is said. The mod of a frame is not.
    const configOwner = config != null ? classification.suspect_mod_id : suspect;
    let plain;
    if (details.mixin_failure != null) {
      plain = details.mixin_owner != null ? say(T('mixin_inject_with_mod'), { mod: details.mixin_owner }) : say(T('mixin_inject_generic'));
    }
    else if (configOwner != null && config != null) plain = say(T('mixin_load_with_mod'), { config, mod: configOwner });
    else if (config != null) plain = say(T('mixin_load_config_only'), { config });
    else plain = say(T('mixin_load_generic'));
    const named = details.mixin_failure != null ? details.mixin_owner != null : configOwner != null;
    return result(plain, say(T('cause_mixin_load')), named ? 'high' : 'medium', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_MIXIN_CONFLICT) {
    const conflict = details.conflict_mod_id ?? null;
    const plain = conflict != null && suspect != null
      ? say(T('mixin_conflict_pair'), { mod: suspect, other: conflict })
      : say(T('mixin_conflict_generic'));
    return result(plain, say(T('cause_mixin_conflict')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_CONFIG) {
    return result(say(T('config_corrupt')), say(T('cause_config_corrupt')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_ASSET) {
    const location = details.invalid_location ?? say(T('asset_location_default'));
    return result(say(T('asset_invalid'), { location }), say(T('cause_asset_invalid')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_DUPLICATE) {
    return result(say(T('duplicate_mods')), say(T('cause_duplicate_mods')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_WORLDGEN) {
    return result(say(T('worldgen_cycle')), say(T('cause_worldgen_cycle')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_COMPAT) {
    return result(say(T('ferritecore_compat')), say(T('cause_ferritecore_compat')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_ECOSYSTEM) {
    const mod = suspect != null ? suspect : say(T('ecosystem_default'));
    return result(say(T('ecosystem_mismatch'), { mod }), say(T('cause_ecosystem_mismatch')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_SCRIPT) {
    return result(say(T('kubejs_script')), say(T('cause_kubejs_script')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_DEPENDENCY && Array.isArray(details.dependency_pairs)) {
    const items = details.dependency_pairs.map((p) => {
      const values = { requirer: p.mod, dep: dependencyName(p.dependency), range: p.range ?? lowerRange(p.version) };
      if (p.installed_version != null) return say(T('dependency_pair_has'), { ...values, has: p.installed_version });
      return say(T('installed_version' in p ? 'dependency_pair_missing' : 'dependency_pair'), values);
    });
    const also = Array.isArray(details.requirement_lines)
      ? ` ${say(T('dependency_also'), { reason: truncate(details.requirement_lines.join('; '), MAX_REASON) })}` : '';
    return result(say(T('dependency_pairs'), { list: items.join('; ') }) + also, say(T('cause_dependency_unclear')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_CLIENT_ON_SERVER) {
    if (Array.isArray(crash?.failed_mods) && crash.failed_mods.length > 1) return modLoadFailed('mod_load_generic');
    return result(suspect != null ? say(T('client_on_server_mod'), { mod: suspect }) : say(T('client_on_server')),
      say('text.crash.client_on_server.title'), suspect != null ? 'high' : 'medium',
      fixHints.length > 0 ? fixHints : [say('text.crash.hint.backup_first'), say('text.crash.client_on_server.find')]);
  }

  const loadFailures = failure ? String(failure).split(/\r?\n/) : [];
  if ((failureKind === FK_MOD_LOAD_DEPENDENCY || failureKind === FK_MOD_LOAD_FAILED) && loadFailures.length > 1) {
    const items = loadFailures.map(shortFile);
    return result(say(T('mod_load_many'), { count: String(items.length), list: items.join('; ') }),
      say(T('cause_mod_load')), 'high', fixHints.length > 0 ? fixHints : hintsModLoad(suspect, failure));
  }

  if (failureKind === FK_MOD_LOAD_DEPENDENCY && Array.isArray(details.requirement_lines)) {
    const reason = truncate(details.requirement_lines.join('; '), MAX_REASON);
    return result(suspect != null ? say(T('mod_load_reason'), { mod: suspect, reason }) : say(T('mod_load_unnamed_reason'), { reason }),
      say(T('cause_dependency_unclear')), 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_DEPENDENCY && details.missing_mod_id != null) {
    const dep = dependencyName(details.missing_mod_id);
    const range = details.range ?? lowerRange(details.min_version);
    const known = 'installed_version' in details;
    const has = known && details.installed_version != null ? details.installed_version : null;
    const who = suspect != null ? suspect : say(T('who_default'));
    const plain = !known
      ? say(T(`dependency_unknown_installed`), { who, dep, range })
      : has != null
        ? say(T(`dependency_too_old`), { who, dep, range, has })
        : say(T(`dependency_not_installed`), { who, dep, range });
    const cause = has != null && details.range != null ? say(T('cause_dependency_range'))
      : has != null ? say(T('cause_dependency_too_old'))
      : known ? say(T('cause_dependency_missing'))
        : say(T('cause_dependency_unclear'));
    return result(plain, cause, 'high', fixHints);
  }

  if (failureKind === FK_MOD_LOAD_DEPENDENCY) {
    const providerMod = suspect != null ? suspect : details.mod_file;
    if (details.required_provider != null && providerMod != null) {
      return result(say(T('mod_load_provider'), { mod: providerMod, provider: details.required_provider }),
        say(T('cause_mod_load')), suspect != null ? 'high' : 'medium', fixHints);
    }
    if (/^fml\.modloading(?:issue)?\.missingdependency$/.test(String(failure ?? '').trim())) {
      return result(suspect != null ? say(T('dependency_unstated_mod'), { mod: suspect }) : say(T('dependency_unstated')),
        say(T('cause_dependency_unclear')), suspect != null ? 'high' : 'medium',
        fixHints.length > 0 ? fixHints : hintsModLoad(suspect, failure));
    }
    return modLoadFailed('mod_load_dependency');
  }

  if (failureKind === FK_PLATFORM_MISMATCH) {
    const java = details.java_mismatch;
    if (details.java_too_new) {
      return result(say(T('java_too_new'), { needs: String(details.compiled_java) }), say(T('cause_java_too_new')), 'high', fixHints);
    }
    const plain = java && java.runtime_java != null ? say(T('java_version_mismatch_versions'), { needs: String(java.compiled_java), runs: String(java.runtime_java) })
      : say(T('java_version_mismatch'));
    return result(plain, say(T('cause_java_version_mismatch')), 'high', fixHints);
  }

  if (failureKind === FK_ENV_LOCK) {
    return result(say(T('file_locked')), say(T('cause_file_locked')), 'high', fixHints);
  }

  if (failureKind === FK_WORLD_NBT_CORRUPT) {
    return result(say(T('world_data_corrupt')), say(T('cause_world_data_corrupt')), 'high', fixHints);
  }

  if (isWatchdog(combined, exception, root)
    || failureKind === FK_WATCHDOG
    || failureKind === FK_WATCHDOG_PREGEN
    || failureKind === FK_WATCHDOG_FOLLOWUP) {
    const ms = watchdogMs ?? 60000;
    const sec = String(Math.max(1, Math.floor(ms / 1000)));
    if (failureKind === FK_WATCHDOG_PREGEN) {
      const stall = stallMod != null ? stallMod : say(T('stall_default'));
      return result(say(T('tick_hang_pregen'), { stall, seconds: sec }), say(T('cause_tick_hang_pregen')), 'high', fixHints);
    }
    return result(say(T('server_hung'), { seconds: sec }), say(T('cause_server_hung')), 'high', fixHints);
  }

  if (isOom(combined) || (failureKind === FK_HOST_RESOURCE && details.oom_kind != null)) {
    const oomKind = details.oom_kind ?? 'heap';
    if (oomKind === 'metaspace') {
      return result(say(T('oom_metaspace')), say(T('cause_oom_metaspace')), 'high', fixHints);
    }
    if (oomKind === 'native') {
      return result(say(T('oom_native')), say(T('cause_oom_native')), 'high', fixHints);
    }
    return result(say(T('oom_heap')), say(T('cause_oom_heap')), 'high', fixHints);
  }

  if (classification.category === 'mod' && (suspect != null || classification.primary_mod_id != null)
    && failureKind === FK_MOD_RUNTIME) {
    const mod = suspect != null ? suspect : classification.primary_mod_id;
    const createIssue = details.create_issue ?? null;
    let plain;
    if (details.api_called != null && details.api_caller != null) {
      plain = say(T('mod_api_mismatch'), { mod: details.api_caller, other: details.api_called });
    } else if (details.api_lacks != null && details.api_expects != null) {
      plain = say(T('mod_api_lacks'), { mod: details.api_lacks, other: details.api_expects });
    } else if (details.thrower_mod != null && details.caller_mod != null) {
      plain = say(T('mod_called_early'), { mod: details.caller_mod, other: details.thrower_mod });
    } else if (mod === 'create' && createIssue === CREATE_ISSUE_CONTRAPTION && details.collider_null_axis === true) plain = say(T('create_null_axis'), { mod });
    else if (mod === 'create' && createIssue === CREATE_ISSUE_CONTRAPTION) plain = say(T('create_contraption'), { mod });
    else if (mod === 'create') plain = say(T('create_crash'), { mod });
    else plain = say(T('mod_crash'), { mod });
    return result(plain, say(T('cause_mod_crash')), 'medium', fixHints);
  }

  if (isModLoad(combined, failure, exception)
    || (classification.category === 'mod' && failureKind != null && failureKind.startsWith('mod_load_'))) {
    return modLoadFailed('mod_load_generic');
  }

  if (classification.category === 'host_resource') {
    return result(say(T('host_resource')), say(T('cause_host_resource')), 'medium', fixHints);
  }

  if (classification.category === 'loader') {
    // "Was starting" is said only when the boot is known to have failed.
    return result(say(T(bootFailed ? 'loader_bootstrap' : 'loader_failed')), say(T('cause_loader_bootstrap')), 'medium', fixHints);
  }

  const known = firstNonBlank(description, failure, causedBy, exception, summary);
  const ruleSaid = details.narrator_rule === 'crash.mod.duplicate-registry-key' ? say(T('registry_duplicate'))
    : details.narrator_rule === 'crash.mod.intdyn-unbound' ? say(T('registry_unbound')) : null;
  if (ruleSaid != null) {
    // These rules prove one fact and name no culprit; say it, then what the report mentions.
    return {
      plain_english: ruleSaid + (nonBlank(known) ? say(T('unknown_mentions'), { known: truncate(String(known), 160) }) : ''),
      likely_cause: say(T('cause_unknown')),
      confidence: 'low',
      fix_hints: hintsManualReview(),
      manual_review: true,
    };
  }
  let plain = say(T('unknown_lead'));
  if (nonBlank(file)) plain += say(T('unknown_file'), { file });
  if (nonBlank(time)) plain += say(T('unknown_time'), { time });
  plain += '.';
  if (nonBlank(known)) plain += say(T('unknown_mentions'), { known: truncate(String(known), 160) });
  if (!classification.primary_mod_id && !classification.suspect_mod_id) {
    // Set only when the first frame under the exception is in a Fabric module.
    const inside = str(crash, 'inside_library');
    if (nonBlank(inside)) plain += say(T('unknown_inside'), { mod: inside });
  }

  return {
    plain_english: plain,
    likely_cause: say(T('cause_unknown')),
    confidence: 'low',
    fix_hints: hintsManualReview(),
    manual_review: true,
  };
}

export function enrichSummary(row, narrative) {
  row.plain_english = narrative.plain_english;
  row.likely_cause = narrative.likely_cause;
  row.confidence = narrative.confidence;
  row.manual_review = narrative.manual_review;
  row.fix_hints = narrative.fix_hints;
}
