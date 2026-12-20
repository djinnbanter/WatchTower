/**
 * The two server issues of the report window, run from the built-in rulebook (R63 T7). They used to be
 * hard-coded in drFactsBuilder.js. The rules are issue.server.down and issue.server.abnormal-stop; the words
 * and the severity come from them, so the DR viewer says what the jar says.
 */
import { buildRuleFacts, deriveHealth } from './drFactsBuilder.js';
import { run as runRulebook, typeFacts } from './rulebook/runner.js';
import { resolveLimits } from './rulebook/limits.js';
import { REPORT_ID_TO_VIEWER_ID } from './bundleIngest.js';

// Same order the old JS checks added them in.
const SERVER_RULES = ['issue.server.abnormal-stop', 'issue.server.down'];

/**
 * Runs the built-in server rules over the facts and puts the rows they raise at the front of facts.issues,
 * then works health out again. Returns the findings it used. A failure leaves facts as they were and adds a notice
 * to staging.collection_warnings.
 */
export function applyServerRules(facts, staging, builtin, options = {}) {
  const javaRunning = staging?.flags?.java_running === true;
  try {
    const raw = buildRuleFacts(staging, facts, { catalogue: builtin.facts, crash: null, text: builtin.text });
    const limits = resolveLimits(builtin, options.confText);
    const scope = {
      minecraft: staging.meta?.minecraft_version || '',
      loader: staging.meta?.loader || '',
      watchtower: staging.meta?.watchtower_version || '',
    };
    const out = runRulebook(builtin, typeFacts(builtin, raw), limits, undefined,
      { scope, source: 'BUILTIN', windows: ['report', 'both'] });
    const rows = [];
    for (const id of SERVER_RULES) {
      const f = out.findings.find((x) => x.ruleId === id);
      if (!f) continue;
      rows.push({
        id: REPORT_ID_TO_VIEWER_ID[id] || id,
        title: f.text.title,
        message: f.text.summary,
        severity: f.result.severity || 'warning',
        historical: false,
      });
    }
    facts.issues.unshift(...rows);
    facts.health = deriveHealth(facts.issues, { javaRunning: staging?.flags?.java_running === true ? true : (staging?.flags?.java_running === undefined ? undefined : false), text: builtin.text });
    return out.findings.filter((f) => SERVER_RULES.includes(f.ruleId));
  } catch (e) {
    const reason = e && e.message ? e.message : String(e);
    console.warn('DR could not run the server rules:', reason);
    // Visible in the result ("Collection notes"), worded by the rulebook text, so the missing rows are explained.
    const id = 'text.issue.dr_server_rules_failed';
    const sentence = builtin?.text && Object.hasOwn(builtin.text, id) ? builtin.text[id] : id;
    if (Array.isArray(staging?.collection_warnings)) {
      staging.collection_warnings.push(sentence.replace('{reason}', reason));
    }
    return [];
  }
}
