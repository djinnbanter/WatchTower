/**
 * Port of FactsBuilder.java (DR subset).
 */
import { senseCrash, isBootFailed, buildScanText, failureText, stackBlob, isModLoad, sanitizeModId, isWatchdog } from './crashClassifier.js';
import { narrateCrash, enrichSummary } from './crashNarrator.js';
import { analyzeModIssues } from './modIssueAdvisor.js';
import { fromMods } from './modListGate.js';
import { mapRow } from './legacyKindMap.js';

function addIssue(issues, id, message, severity, extra = {}) {
  issues.push({ id, message, severity, historical: false, ...extra });
}

function enrichCrashModLinks(summaries, recommendations) {
  for (const row of summaries) {
    const suspect = row.suspect_mod_id || row.mod_file?.replace(/\.jar$/, '').split('-')[0]?.toLowerCase();
    if (!suspect) continue;
    // The quiet access transformer row (LL4 #2) says the server keeps loading, so it never answers a crash.
    const match = recommendations.find((r) => r.mod_id === suspect
      && !(r.category === 'mod_version_mismatch' && !r.action));
    if (match) {
      row.linked_mod_id = suspect;
      row.mod_fix = {
        action: match.action,
        fix: match.fix,
        install_hint: match.install_hint,
      };
    }
  }
}

/** With no decider, a crash answers unknown: the kind rules own the kind, and none ran. */
function unknownDecision(row, staging) {
  const sensed = crashSensed(staging, { row });
  return { classification: sensed.candidates['crash.other.unknown'], ruleId: null, sensed };
}

function buildCrashSummaries(staging, decide, text) {
  const mc = staging.minecraft;
  const optional = staging.optional;
  const reports = mc.new_crash_reports || [];
  const summaries = [];

  for (const c of reports) {
    // No historical tier: every crash row counts, whenever it happened. The field stays false so the row keeps its shape.
    const row = { ...c, historical: false };

    const decision = decide ? decide(c) : unknownDecision(c, staging);
    const classification = decision.classification;
    row.category = classification.category;
    if (decision.ruleId) {
      row.rule_id = decision.ruleId;
      row.matched_pack_id = 'builtin';
    }
    if (classification.failure_kind) row.failure_kind = classification.failure_kind;
    if (classification.suspect_mod_id) row.suspect_mod_id = classification.suspect_mod_id;
    if (classification.primary_mod_id) row.primary_mod_id = classification.primary_mod_id;
    if (classification.stall_mod_id) row.stall_mod_id = classification.stall_mod_id;
    if (c.watchdog_tick_ms != null) row.watchdog_tick_ms = c.watchdog_tick_ms;
    if (classification.details?.shutdown_hang === true) row.shutdown_hang = true;
    const narrative = narrateCrash(c, classification, text || {}, Array.isArray(optional.mods) ? optional.mods : null,
      isBootFailed(optional));
    enrichSummary(row, narrative);
    summaries.push(row);
  }

  linkCrashIncidents(summaries);
  optional.crash_summaries = summaries;
  return summaries;
}

/** G-11: pair mod_runtime with watchdog within 120s. */
export function linkCrashIncidents(summaries) {
  if (!summaries || summaries.length < 2) return;
  const rows = [...summaries].sort((a, b) => new Date(a.time || 0) - new Date(b.time || 0));
  for (let i = 0; i < rows.length; i++) {
    const primary = rows[i];
    const kind = primary.failure_kind;
    if (kind !== 'mod_runtime' && primary.category !== 'mod') continue;
    const pt = primary.time ? new Date(primary.time).getTime() : 0;
    if (!pt) continue;
    for (let j = i + 1; j < rows.length; j++) {
      const follow = rows[j];
      const ft = follow.time ? new Date(follow.time).getTime() : 0;
      if (!ft) continue;
      const delta = (ft - pt) / 1000;
      if (delta < 0 || delta > 120) break;
      const fk = follow.failure_kind || '';
      const watchdog = fk.startsWith('watchdog')
        || (follow.exception || '').includes('ServerHangWatchdog');
      if (!watchdog) continue;
      const incidentId = `inc-${String(primary.file || 'x').replace(/[^a-zA-Z0-9._-]/g, '_')}`;
      primary.incident_id = incidentId;
      follow.incident_id = incidentId;
      follow.paired_primary_file = primary.file || '';
      follow.failure_kind = 'watchdog_followup';
      follow.rule_id = 'crash.watchdog.followup';
      follow.matched_pack_id = 'builtin';
      break;
    }
  }
}

const SEVERITY_RANK = { info: 1, ok: 1, warning: 2, critical: 3, error: 3, danger: 3 };

/** As the jar's computeCurrentStatus: the worst live row. With no live row, a stopped server is a warning. */
function currentStatusOf(issues, javaRunning, javaUnknown) {
  const live = issues.filter((i) => i.historical !== true);
  if (live.length === 0) {
    return javaRunning || javaUnknown ? 'ok' : 'warning';
  }
  const worst = Math.max(...live.map((i) => SEVERITY_RANK[i.severity] || 2));
  return worst >= 3 ? 'critical' : worst >= 2 ? 'warning' : 'ok';
}

/**
 * Health as the jar words it. status: only an unreviewed crash (a live CRASH_REPORT row) sets it. current_status:
 * the worst live row. When they differ the note comes from the rulebook text (text.brief.fmt.status_note_overall).
 * @param {{ javaRunning?: boolean, javaUnknown?: boolean, text?: Record<string,string> }} [options]
 */
export function deriveHealth(issues, { javaRunning, javaUnknown = javaRunning === undefined, text } = {}) {
  const status = issues.some((i) => i.id === 'CRASH_REPORT' && i.historical !== true) ? 'critical' : 'ok';
  const current = currentStatusOf(issues, javaRunning === true, javaUnknown === true);
  const noteId = 'text.brief.fmt.status_note_overall';
  const note = status === current
    ? 'Analyzed from uploaded export (server was not running).'
    : (text && Object.hasOwn(text, noteId)
      ? text[noteId].replace('{overall}', status).replace('{current}', current)
      : noteId);
  return {
    status,
    current_status: current,
    java_running: javaRunning === true,
    panel_running: null,
    status_note: note,
  };
}

const MEMORY_BEFORE_MS = 120000;
const MEMORY_AFTER_MS = 60000;

/** True when every out of memory line of the log is close to a crash that says the same error: then the crash row tells it. */
export function crashTellsMemory(times, crashes) {
  const at = (crashes || [])
    .filter((c) => [c.exception, c.root_exception, c.failure_message].some((t) => String(t ?? '').includes('OutOfMemoryError')))
    .map((c) => Date.parse(c.time)).filter(Number.isFinite);
  return at.length > 0 && (times || []).length > 0 && times.every((t) => {
    const ms = Date.parse(t);
    return at.some((c) => ms >= c - MEMORY_BEFORE_MS && ms <= c + MEMORY_AFTER_MS);
  });
}

/**
 * @param {object} staging
 * @param {{ decide?: (row: object) => {classification: object, ruleId: string|null}, text?: Record<string,string> }} [options]
 *   decide: runs the kind rules on one crash row (makeCrashDecider). Without it every crash answers unknown.
 *   text: the rulebook text map (bundle.text) the crash narrator reads its sentences from.
 */
export function buildFacts(staging, options = {}) {
  const issues = [];
  const mc = staging.minecraft;
  const optional = staging.optional;
  const meta = staging.meta;

  if (!mc.log_had_activity_in_window) {
    addIssue(issues, 'NO_LOG_ACTIVITY', 'No log activity found in the uploaded files.', 'warning');
  }

  // SERVER_DOWN and ABNORMAL_STOP come from the rulebook (rules issue.server.down and
  // issue.server.abnormal-stop), added by applyServerRules after this runs.

  if (mc.oom_in_logs && !crashTellsMemory(staging.oom_times, mc.new_crash_reports)) {
    addIssue(issues, 'OOM', 'OutOfMemoryError detected in logs.', 'critical');
  }

  // Crash summaries first so G-05 reconcile can demote boot hygiene advice
  const summaries = buildCrashSummaries(staging, options.decide, options.text);
  const { recommendations, severeIssues } = analyzeModIssues(optional, options.text, options.modBook);
  optional.mod_recommendations = recommendations;
  enrichCrashModLinks(summaries, recommendations);

  for (const sev of severeIssues) {
    addIssue(issues, 'MOD_LOAD_FAILED', sev.message, 'warning', { mod_id: sev.modId });
  }

  // Every crash on disk counts, the ones from before the last start too (maintainer, 21 Nov).
  if (summaries.length) {
    const names = summaries.map((c) => c.file).join(', ');
    addIssue(issues, 'CRASH_REPORT', `New crash report(s): ${names}`, 'critical');
  }

  if (optional.prior_mod_changes) {
    optional.mod_changes = optional.prior_mod_changes;
  }

  return {
    meta,
    health: deriveHealth(issues, { text: options.text }),
    system: {
      disk_use_pct: null,
      mem_available_gb: null,
      note: 'Host metrics unavailable in DR mode.',
    },
    minecraft: {
      ...mc,
      tps: null,
    },
    events: staging.events,
    issues,
    optional,
    thresholds: staging.thresholds,
    collection_warnings: staging.collection_warnings,
  };
}

// ---------------------------------------------------------------- facts for the rulebook (shadow run)

function str(v) {
  return v === undefined || v === null ? '' : String(v);
}

/** Same pieces, same order as the Java CrashRuleEvaluator.stackText. */
function crashStackText(row) {
  let out = `${str(row.stack)}\n${str(row.stack_trace)}\n`;
  if (Array.isArray(row.stack_frames)) {
    for (const f of row.stack_frames) {
      out += `${typeof f === 'string' ? f : JSON.stringify(f)}\n`;
    }
  }
  return out;
}

/** Same pieces, same order as the Java CrashRuleEvaluator.crashReportText; the raw file stands in for "raw". */
function crashReportText(crash) {
  const row = crash.row || {};
  return `${str(row.summary)}\n${str(row.description)}\n${str(row.exception)}\n${str(crash.text)}\n\n`
    + crashStackText(row);
}

/** Same six fields, same order, as the Java CrashClassifier.combinedText. */
function crashCombined(row) {
  return [row.exception, row.mod_file, row.summary, row.description, row.failure_message, row.root_exception]
    .map(str).join(' ').toLowerCase();
}

/** A non-blank text field of staging.meta, or undefined when the run did not record it. */
function metaText(staging, key) {
  const v = staging?.meta?.[key];
  return typeof v === 'string' && v.trim() !== '' ? v.trim() : undefined;
}

/**
 * What the checks read off one crash, worked out once and kept on the crash object. The mod list and the
 * startup profile come from staging, like the Java side reads them from the optional block.
 */
export function crashSensed(staging, crash) {
  if (!crash.sensed) {
    const optional = staging?.optional || {};
    crash.sensed = senseCrash(crash.row || {}, {
      mods: Array.isArray(optional.mods) ? optional.mods : null,
      bootFailed: isBootFailed(optional),
    });
  }
  return crash.sensed;
}

/** The longest part of the scan text one regex search reads. It is under the 256 KB regex guard. */
export const SCAN_PART_CHARS = 200000;
/** Neighbouring parts share at least this many characters, so a match this long sits whole in one part. */
export const SCAN_PART_OVERLAP = 8192;

/**
 * Start (inclusive) and end (exclusive) of each part of the scan text, in UTF-16 units. Same cuts as the Java
 * FactsBuilder.scanPartBounds: one part when the text fits, else overlapping parts cut after a line end.
 */
export function scanPartBounds(text) {
  const t = typeof text === 'string' ? text : '';
  const len = t.length;
  if (len <= SCAN_PART_CHARS) return [[0, len]];
  const out = [];
  let start = 0;
  for (;;) {
    if (len - start <= SCAN_PART_CHARS) {
      out.push([start, len]);
      return out;
    }
    let end = start + SCAN_PART_CHARS;
    const nl = t.lastIndexOf('\n', end - 1);
    if (nl >= start + 2 * SCAN_PART_OVERLAP) end = nl + 1;
    else if (isHigh(t.charCodeAt(end - 1))) end--;
    out.push([start, end]);
    const next = end - SCAN_PART_OVERLAP;
    const lineStart = t.lastIndexOf('\n', next - 1);
    start = lineStart >= start ? lineStart + 1 : next;
    if (isLow(t.charCodeAt(start))) start--;
  }
}

/** The scan text as the crash.text.scan list, so a rule reads the middle of a long log as well as its ends. */
export function scanParts(text) {
  const t = typeof text === 'string' ? text : '';
  return scanPartBounds(t).map(([a, b]) => t.slice(a, b));
}

const isHigh = (c) => c >= 0xd800 && c <= 0xdbff;
const isLow = (c) => c >= 0xdc00 && c <= 0xdfff;

/** One entry per catalogue fact the DR viewer can fill. A value of undefined means "cannot tell here". */
const RULE_FACTS = {
  'crash.text.report': (staging, facts, crash) => (crash ? crashReportText(crash) : undefined),
  'crash.text.stack': (staging, facts, crash) => (crash ? crashStackText(crash.row || {}) : undefined),
  'crash.text.description': (staging, facts, crash) => (crash ? str(crash.row?.description) : undefined),
  'crash.text.combined': (staging, facts, crash) => (crash ? crashCombined(crash.row || {}) : undefined),
  'crash.text.scan': (staging, facts, crash) => {
    const row = crash?.row;
    return row ? scanParts(buildScanText(row, stackBlob(row))) : undefined;
  },
  'crash.text.failure': (staging, facts, crash) => {
    const row = crash?.row;
    return row ? scanParts(failureText(row)) : undefined;
  },
  'crash.mod_load_signal': (staging, facts, crash) => {
    const row = crash?.row;
    return row ? Boolean(isModLoad(crashCombined(row), row.failure_message, row.exception)) : undefined;
  },
  'crash.has_mod_frame': (staging, facts, crash) => (crash ? crashSensed(staging, crash).modFrame : undefined),
  'crash.mod_file_id': (staging, facts, crash) => {
    const row = crash?.row;
    return row ? (sanitizeModId(str(row.mod_file)) || '') : undefined;
  },
  'crash.signals': (staging, facts, crash) => (crash ? [...crashSensed(staging, crash).signals] : undefined),
  'crash.oom': (staging, facts, crash) => (crash ? crashSensed(staging, crash).oom : undefined),
  'crash.stall_mod_id': (staging, facts, crash) => (crash ? (crashSensed(staging, crash).stall || '') : undefined),
  'crash.boot_failed': (staging, facts, crash) => (crash ? crashSensed(staging, crash).bootFailed : undefined),
  'crash.primary_mod_id': (staging, facts, crash) => (crash ? (crashSensed(staging, crash).primary || '') : undefined),
  'crash.is_watchdog': (staging, facts, crash) => (crash ? isWatchdog(crash.row || {}) : undefined),
  // The kind a stored row already carries (old kinds read mapped), and its incident once crashes are paired.
  'crash.failure_kind': (staging, facts, crash) => {
    if (!crash) return undefined;
    const kind = mapRow(crash.row || {})?.failure_kind;
    return typeof kind === 'string' ? kind : '';
  },
  'crash.group.incident_id': (staging, facts, crash) => (crash ? str(crash.row?.incident_id) : undefined),
  'crash.exception': (staging, facts, crash) => (crash ? str(crash.row?.exception) : undefined),
  'crash.mod_file': (staging, facts, crash) => (crash ? str(crash.row?.mod_file) : undefined),
  'crash.summary': (staging, facts, crash) => (crash ? str(crash.row?.summary) : undefined),
  'crash.failure_message': (staging, facts, crash) => (crash ? str(crash.row?.failure_message) : undefined),
  'crash.root_exception': (staging, facts, crash) => (crash ? str(crash.row?.root_exception) : undefined),
  'mods.installed_ids': (staging) => {
    const mods = staging?.optional?.mods;
    if (!Array.isArray(mods) || mods.length === 0) return undefined;
    return [...fromMods(mods).modIds()].sort();
  },
  // The report-window server facts (R63 T7). A bare folder has no process to ask: DR means the server is down,
  // unless the pack's own facts file says Java was running or could not be told.
  'report.server.java_down': (staging) => staging?.flags?.java_running !== true && staging?.flags?.java_running_unknown !== true,
  'report.server.java_running': (staging) => staging?.flags?.java_running === true,
  'report.server.log_activity': (staging) => staging?.minecraft?.log_had_activity_in_window === true,
  'report.server.clean_stop': (staging) => staging?.minecraft?.clean_shutdown_seen === true,
  'report.log.gap_minutes': (staging) => {
    const gap = staging?.health_log_gap_minutes;
    return typeof gap === 'number' && Number.isFinite(gap) ? Math.max(0, gap) : undefined;
  },
  // Players online when the facts file knows, else -1 (no source), as the Java report does. A bare folder has none, so the
  // stale-log row still raises there, as it did before the player check.
  'report.players.online': (staging) => {
    const n = staging?.minecraft?.players_online_now;
    return typeof n === 'number' && Number.isFinite(n) ? n : -1;
  },
  // The sentence for the stop, as the Java report picks it: the gap sentence only when there is no log activity.
  'abnormal_stop.summary': (staging, facts, crash, text) => {
    const t = text || {};
    const gap = staging?.health_log_gap_minutes;
    if (staging?.minecraft?.log_had_activity_in_window !== true && typeof gap === 'number' && gap > 30 && t['text.crash.issue_abnormal_stop_gap']) {
      return t['text.crash.issue_abnormal_stop_gap'].replace('{minutes}', gap.toFixed(0));
    }
    if (staging?.minecraft?.log_had_activity_in_window === true && !staging?.minecraft?.server_started && t['text.crash.issue_abnormal_stop_startup']) {
      return t['text.crash.issue_abnormal_stop_startup'];
    }
    return t['text.crash.issue_abnormal_stop'] || undefined;
  },
  'server.loader': (staging) => metaText(staging, 'loader'),
  'server.minecraft_version': (staging) => metaText(staging, 'minecraft_version'),
  'server.loader_version': (staging) => metaText(staging, 'loader_version'),
  'server.watchtower_version': (staging) => metaText(staging, 'watchtower_version'),
};

/**
 * Facts for the rulebook, keyed by catalogue name. Only facts the catalogue marks drComputable are filled,
 * and only when this viewer can work them out from the pack. Nothing is written back into staging or facts.
 * Operator notes, SupportComposeOptions and Modrinth lookup rows are never copied.
 *
 * @param {object} staging  the staging object buildFacts read
 * @param {object} facts    the facts buildFacts returned
 * @param {{ catalogue?: Array<{name: string, drComputable?: boolean}>, crash?: {text: string, row: object} }} [options]
 *   catalogue: the bundle's facts[] list. crash: one crash report (its raw text and parsed row).
 * @returns {Record<string, unknown>}
 */
export function buildRuleFacts(staging, facts, options = {}) {
  const catalogue = Array.isArray(options.catalogue) ? options.catalogue : [];
  const crash = options.crash || null;
  const out = {};
  for (const entry of catalogue) {
    if (!entry || entry.drComputable !== true) continue;
    const compute = RULE_FACTS[entry.name];
    if (!compute) continue;
    const value = compute(staging, facts, crash, options.text);
    if (value !== undefined) out[entry.name] = value;
  }
  return out;
}
