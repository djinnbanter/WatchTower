/**
 * Main DR analysis pipeline.
 */
import { buildStagingSkeleton } from './stagingBuilder.js';
import { scanLogs, useLagLines } from './logScanner.js';
import { scanCrashReports } from './crashScanner.js';
import { useFatalLines, fatalCrashRow } from './logFatalCrash.js';
import { useThreadDetectors } from './crashStack.js';
import { redactLogResult } from './excerptRedaction.js';
import { useKnownIssues } from './logKnownIssues.js';
import { useModListLines, installedFromLog } from './logModList.js';
import { useModErrors } from './modErrorCategory.js';
import { useClientClassLines } from './crashClassifier.js';
import { listModsFromJars } from './modJarReader.js';
import { applyModSideScoring, useModLists } from './modSideScorer.js';
import { useConnectorList } from './modListGate.js';
import { useFramePrefixes } from './framePackages.js';
import { useNamespaces } from './modResolver.js';
import { buildFacts, buildRuleFacts } from './drFactsBuilder.js';
import { applyServerRules } from './serverRules.js';
import { makeCrashDecider } from './crashKindRules.js';
import { run as runRulebook, typeFacts, capSeverity } from './rulebook/runner.js';
import { chooseRulebook, loadBuiltinBundle } from './rulebook/bundleSource.js';
import { writeBrief } from './briefWriter.js';
import { validateBundle } from './ingest.js';
import { resolveLimits } from './rulebook/limits.js';

export { resolveLimits };

/**
 * Points the mod-side scorer and the connector gate at the lists of the rulebook this run uses. A bundle
 * with no lists block, or a rulebook that cannot be loaded, leaves the built-in literals in place.
 */
async function useBundleLists(bundle, options) {
  let lists = null;
  let builtin = null;
  try {
    builtin = options.rulebookBundle || await loadBuiltinBundle();
    lists = chooseRulebook(builtin, options.rulebookCopy || bundle.rulebookCopy || null).bundle.lists || null;
  } catch {
    lists = null;
  }
  useModLists(lists);
  useConnectorList(lists);
  useFramePrefixes(lists);
  useNamespaces(lists);
  useLagLines(lists);
  // A pack copy that fails to load must not silence the known issues: the built-in bundle is the next source.
  useKnownIssues(lists || (builtin && builtin.lists) || null);
  useModErrors(lists || (builtin && builtin.lists) || null);
  useClientClassLines(lists || (builtin && builtin.lists) || null);
  useFatalLines(lists);
  useThreadDetectors(lists);
  useModListLines(lists);
}

/**
 * The built-in kind rules and the narrator's text map for this run. The kind of a crash always comes from the
 * built-in rules, like the server, whatever rulebook copy the shadow run uses. If the built-in rulebook cannot
 * be loaded, every crash answers unknown and the narrator has no sentences to read.
 */
async function crashKindDecider(bundle, staging, options) {
  try {
    const builtin = options.rulebookBundle || await loadBuiltinBundle();
    const decide = makeCrashDecider({ bundle: builtin, staging });
    const textOf = (row) => (bundle.crashes || []).find((c) => c.name === row.file)?.content || row.log_excerpt || '';
    return { decide: (row) => decide(row, textOf(row)), text: builtin.text || {} };
  } catch (e) {
    console.warn('DR could not load the built-in crash rules, so every crash will read as unknown:', e && e.message ? e.message : e);
    return {};
  }
}

/**
 * The rulebook this run uses: the dropped pack copy when it is good, else the built-in one. Null when neither
 * loads, so the mod advice falls back to its frozen words.
 */
async function chosenBook(bundle, options) {
  try {
    const builtin = options.rulebookBundle || await loadBuiltinBundle();
    return chooseRulebook(builtin, options.rulebookCopy || bundle.rulebookCopy || null).bundle;
  } catch {
    return null;
  }
}

/**
 * Runs the rulebook next to the existing analysis and only reports. Nothing here is written into facts,
 * the brief or the crash rows. Any failure becomes a warning in the result, never an error for the caller.
 */
async function shadowRulebook(bundle, staging, facts, options) {
  const result = { version: '', source: 'builtin', signature: null, findings: [], skipped: [], partial: false };
  try {
    const builtin = options.rulebookBundle || await loadBuiltinBundle();
    const chosen = chooseRulebook(builtin, options.rulebookCopy || bundle.rulebookCopy || null);
    result.version = chosen.bundle.version;
    result.source = chosen.source;
    result.signature = chosen.signature;
    for (const note of chosen.notes) result.skipped.push({ level: 'WARNING', message: note, ruleId: '' });

    const limits = resolveLimits(chosen.bundle, options.confText ?? bundle.confText);
    const scope = {
      minecraft: staging.meta?.minecraft_version || '',
      loader: staging.meta?.loader || '',
      watchtower: staging.meta?.watchtower_version || '',
    };
    const source = chosen.source === 'builtin' ? 'BUILTIN' : 'OFFICIAL';
    const catalogue = chosen.bundle.facts;
    const rows = staging.minecraft?.new_crash_reports || [];
    // One run per crash report, like the server (crash facts belong to one report); one run without a crash if there is none.
    const contexts = rows.map((row) => {
      const file = (bundle.crashes || []).find((c) => c.name === row.file);
      return { text: file ? file.content : '', row };
    });
    if (!contexts.length) contexts.push(null);
    const seen = new Set();
    for (const crash of contexts) {
      const raw = buildRuleFacts(staging, facts, { catalogue, crash, text: chosen.bundle.text });
      const out = runRulebook(chosen.bundle, typeFacts(chosen.bundle, raw), limits, undefined, { scope, source });
      // Same ceiling as the server: a rule that is not built in cannot raise critical.
      result.findings.push(...capSeverity(out.findings));
      for (const d of out.skipped) {
        const key = `${d.level}|${d.ruleId}|${d.message}`;
        if (!seen.has(key)) {
          seen.add(key);
          result.skipped.push(d);
        }
      }
      if (out.partial) result.partial = true;
    }
  } catch (e) {
    result.skipped.push({ level: 'WARNING', ruleId: '', message: `The rulebook check was skipped: ${e.message}` });
  }
  return result;
}

/**
 * @param {import('./ingest.js').FileBundle} bundle
 * @param {{ loader?: string, lookbackHours?: number, confText?: string, rulebookCopy?: {bytes: Uint8Array, version: string}, rulebookBundle?: object }} options
 */
export async function runAnalysis(bundle, options = {}) {
  const warnings = validateBundle(bundle);
  const staging = buildStagingSkeleton({
    loader: options.loader || 'neoforge',
    lookbackHours: options.lookbackHours ?? 168,
    now: bundle.priorFacts?.meta?.generated,
  });

  // A bare folder has no process to ask. DR means the server is down, unless the pack's own facts file says
  // Java was running (or could not be told).
  staging.flags.java_running = bundle.priorFacts?.health?.java_running === true;
  if (bundle.priorFacts?.health?.java_running_unknown === true) staging.flags.java_running_unknown = true;

  // The bundle lists (lag lines, mod sides, connectors) are chosen before the log scan, which reads the lag lines.
  await useBundleLists(bundle, options);

  // DR has no jar folder, so the installed set is the log's own mod list (the Java side prefers jar ids).
  const scanLatest = (() => {
    const all = bundle.logs || [];
    const named = all.filter((f) => f.name.includes('latest.log'));
    const files = named.length ? named : (all.length === 1 ? all : []);
    return files.flatMap((f) => String(f.content || '').split(/\r?\n/));
  })();
  const logResult = scanLogs(bundle.logs, {
    installed: installedFromLog(scanLatest),
    previousTotalSec: bundle.priorFacts?.optional?.startup_profile?.total_sec ?? null,
    now: bundle.priorFacts?.meta?.generated ?? undefined,
  });
  redactLogResult(logResult);
  Object.assign(staging.minecraft, logResult.minecraft);
  staging.health_log_gap_minutes = logResult.health_log_gap_minutes;
  staging.oom_times = logResult.oomTimes;
  staging.optional.mod_log_errors = logResult.modLogErrors;
  if (logResult.startupProfile) {
    staging.optional.startup_profile = logResult.startupProfile;
  }
  if (logResult.fmlIssues?.length) {
    staging.optional.fml_issues = logResult.fmlIssues;
  }
  if (logResult.mapRender) {
    staging.optional.map_render = logResult.mapRender;
  }
  staging.events.push(...logResult.events);

  if (bundle.mods.length) {
    try {
      staging.optional.mods = await listModsFromJars(bundle.mods);
    } catch (e) {
      warnings.push(`Mod jar scan failed: ${e.message}`);
    }
  }

  // The mods of this server: the jars, and the mods the log lists. They only check a mixin handler id and a loader line.
  const knownIds = new Set(installedFromLog(scanLatest));
  for (const m of Array.isArray(staging.optional.mods) ? staging.optional.mods : []) if (m?.id) knownIds.add(String(m.id).toLowerCase());
  const { reports, events } = scanCrashReports(bundle.crashes, staging._cutoffEpoch, knownIds);
  staging.minecraft.new_crash_reports = reports;
  // A boot with no Done, a fatal line and no crash report becomes a crash row built from latest.log (LL2 #5).
  // A bundle with no file named latest.log but a single log file reads that one, like the Java side's one log.
  const allLogs = bundle.logs || [];
  const latestFiles = allLogs.some((f) => f.name.includes('latest.log'))
    ? allLogs.filter((f) => f.name.includes('latest.log'))
    : (allLogs.length === 1 ? allLogs : []);
  const latestLines = latestFiles
    .flatMap((f) => String(f.content || '').split(/\r?\n/));
  // Only a report written since this boot began hides the row (I7). A file with no real time (a zip entry reads as
  // "now") counts as new, so the viewer can only err toward showing no row, as before.
  // DR has no jar folder, so the installed set is the log's own mod list (the Java side prefers jar ids).
  const logCrash = fatalCrashRow(latestLines, reports.length > 0, {
    installed: installedFromLog(latestLines),
    now: bundle.priorFacts?.meta?.generated,
    lastLogTime: logResult.minecraft?.last_log_time,
    reportMtimes: (bundle.crashes || []).map((c) => c.mtime || Math.floor(Date.now() / 1000)),
  });
  if (logCrash) reports.push(logCrash);
  staging.events.push(...events);

  if (Array.isArray(staging.optional.mods) && staging.optional.mods.length) {
    applyModSideScoring(staging.optional);
  }

  if (bundle.priorFacts?.optional?.mods) {
    const priorIds = new Set(
      (bundle.priorFacts.optional.mods || []).map((m) => m.id),
    );
    const currentIds = new Set((staging.optional.mods || []).map((m) => m.id));
    const added = [...currentIds].filter((id) => !priorIds.has(id));
    const removed = [...priorIds].filter((id) => !currentIds.has(id));
    if (added.length || removed.length) {
      staging.optional.prior_mod_changes = { added, removed };
    }
  }

  staging.collection_warnings = warnings;
  staging.meta.collection_warnings = warnings;

  const kinds = await crashKindDecider(bundle, staging, options);
  // The book is chosen before buildFacts: its advice.mod.* rules decide the mod advice (R15b spec 5.7).
  const modBook = await chosenBook(bundle, options);
  const facts = buildFacts(staging, { ...kinds, modBook });
  // The server rows come from the built-in rulebook (issue.server.down, issue.server.abnormal-stop).
  try {
    applyServerRules(facts, staging, options.rulebookBundle || await loadBuiltinBundle(), { confText: options.confText ?? bundle.confText });
  } catch (e) {
    warnings.push(`The server rules were skipped: ${e.message}`);
  }
  const brief = writeBrief(facts);

  // Shadow mode: findings are reported in `rulebook` and change no answer above.
  const rulebook = await shadowRulebook(bundle, staging, facts, options);

  return { facts, brief, warnings, rulebook };
}
