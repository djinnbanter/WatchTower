// Final review cases for crash owners. Shared with CrashOwnerRowsTest.java and CrashRowTitlesTest.java.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runAnalysis } from './run.js';
import { parseCrashReport } from './crashScanner.js';
import { fatalCrashRow, useFatalLines } from './logFatalCrash.js';
import { narrateCrash } from './crashNarrator.js';
import { makeCrashDecider } from './crashKindRules.js';
import { installHintText } from './hintText.js';
import { useNamespaces } from './modResolver.js';
import { newKnownScan, useKnownIssues } from './logKnownIssues.js';
import { aggregateModLogErrors, useModErrors } from './modErrorCategory.js';
import { analyzeModIssues } from './modIssueAdvisor.js';
import { scanLogs } from './logScanner.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

const BOOK = await loadBuiltinBundle();
useNamespaces(BOOK.lists);
useFatalLines(BOOK.lists);
useKnownIssues(BOOK.lists);
useModErrors(BOOK.lists);
installHintText(BOOK.text);

const SHARED = JSON.parse(readFileSync(new URL('../../../samples/rulebook-conformance/ll4-task15.json', import.meta.url), 'utf8'));
const IDS = new Set(SHARED.installed);
const MODS = SHARED.installed.map((id) => ({ id }));

for (const c of SHARED.cases) {
  test(`crash row: ${c.id}`, () => {
    const row = c.kind === 'report' ? parseCrashReport(c.text, 'crash-x.txt', '2026-12-01T10:00:00.000Z', undefined, IDS)
      : fatalCrashRow(c.lines, false, { installed: IDS });
    assert.ok(row);
    const d = makeCrashDecider({ bundle: BOOK, staging: { optional: { mods: MODS } } })(row, c.text ?? '');
    const a = d.classification;
    const n = narrateCrash(row, a, BOOK.text, MODS, false);
    const said = `${n.plain_english} ${n.fix_hints.join(' ')} ${JSON.stringify(n.evidence ?? [])}`;
    if (c.kindOf) assert.equal(a.failure_kind, c.kindOf, said);
    if (c.rule) assert.equal(d.ruleId, c.rule, said);
    if (c.notRule) assert.notEqual(d.ruleId, c.notRule, said);
    if ('primary' in c) {
      assert.equal(a.primary_mod_id ?? null, c.primary, said);
      assert.ok(a.suspect_mod_id == null || a.suspect_mod_id === c.primary, said);
    }
    for (const w of c.says ?? []) assert.ok(said.includes(w), `${w} in ${said}`);
    for (const w of c.saysNot ?? []) assert.ok(!said.includes(w), `${w} in ${said}`);
  });
}

function rowsOf(lines) {
  const scan = newKnownScan(IDS);
  const out = new Map();
  for (const h of [...lines.flatMap((l) => scan.line(l)), ...scan.finish()]) {
    const key = `${h.id}|${h.mod ?? ''}`;
    if (h.drop) out.delete(key);
    else out.set(key, h);
  }
  return [...out.values()];
}

for (const c of SHARED.oneRow) {
  test(`one error, one row: ${c.id}`, () => {
    assert.ok(fatalCrashRow(c.lines, false, { installed: IDS }), 'the crash row');
    assert.deepEqual(rowsOf(c.lines), []);
  });
}

for (const c of SHARED.stays) {
  test(`a survived error keeps its row: ${c.id}`, () => {
    const rows = rowsOf(c.lines);
    assert.deepEqual(rows.map((h) => h.id), [c.known]);
    if (c.count) assert.equal(rows[0].count, c.count);
  });
}

for (const c of SHARED.oom) {
  test(`out of memory: ${c.id}`, () => {
    const mc = scanLogs([{ name: 'logs/latest.log', content: c.lines.join('\n') }], { installed: IDS }).minecraft;
    assert.equal(mc.oom_in_logs, c.want);
    assert.equal(mc.oom_evidence.length > 0, c.want);
  });
}

for (const c of SHARED.modlog) {
  test(`mod log: ${c.id}`, () => {
    for (const ids of [IDS, null]) {
      const rows = aggregateModLogErrors([c.line], ids);
      assert.deepEqual(rows, []);
      assert.deepEqual(analyzeModIssues({ mod_log_errors: rows }, BOOK.text, BOOK).recommendations, []);
    }
  });
}

const NOISE = '[01Dec2026 10:00:30.000] [Server thread/ERROR] [x/]: Attempted to load class net/minecraft/client/Minecraft for invalid dist DEDICATED_SERVER';

test('no internal name is shown as a mod', () => {
  const rows = aggregateModLogErrors([NOISE], IDS);
  assert.deepEqual(rows.map((r) => r.mod_id), ['client_noise']);
  for (const id of ['client_noise', 'unknown', 'multiple']) {
    const out = analyzeModIssues({ mod_log_errors: [{ ...rows[0], mod_id: id }, { mod_id: id, total: 3, by_category: { mod_load_failed: 3 } }] }, BOOK.text, BOOK);
    assert.doesNotMatch(JSON.stringify(out), /client_noise|"mod_id":"(?:unknown|multiple)"/, id);
  }
});

test('a run over a healthy log with a skipped client class names no internal word', async () => {
  const content = ['[01Dec2026 10:00:10.000] [Server thread/INFO] [x/]: Done (5.100s)! For help, type "help"', NOISE].join('\n');
  const r = await runAnalysis({ logs: [{ name: 'latest.log', content }], crashes: [], mods: [], priorFacts: null }, {});
  assert.doesNotMatch(JSON.stringify([r.facts.issues, r.facts.optional.mod_recommendations]), /client_noise/);
});

test('the missing mod steps start with a backup', () => {
  const line = '[01Dec2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModSorter/LOADING]: Mod alphamod requires gammalib 2.0 or above';
  const rec = analyzeModIssues({ mod_log_errors: aggregateModLogErrors([line], IDS) }, BOOK.text, BOOK).recommendations[0];
  assert.match(rec.fix_steps[0], /^Back up the server first\./);
});

test('an out of memory crash hides the issue of the same error only', async () => {
  const c = SHARED.oneRow.find((x) => x.id === 'oom-metaspace');
  const run = async (lines) => (await runAnalysis({ logs: [{ name: 'latest.log', content: lines.join('\n') }], crashes: [], mods: [], priorFacts: null },
    { loader: 'neoforge', lookbackHours: 1e7 })).facts;
  const facts = await run(c.lines);
  assert.ok(facts.optional.crash_summaries.length);
  assert.deepEqual(facts.issues.filter((i) => i.id === 'OOM'), []);
  const survived = await run(['[01Dec2026 09:30:00.000] [Server thread/ERROR] [x/]: failed', 'java.lang.OutOfMemoryError: Java heap space', ...c.lines]);
  assert.equal(survived.issues.filter((i) => i.id === 'OOM').length, 1);
});
