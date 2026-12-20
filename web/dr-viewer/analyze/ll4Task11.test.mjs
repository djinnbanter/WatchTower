import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { parseCrashReport } from './crashScanner.js';
import { fatalCrashRow, useFatalLines } from './logFatalCrash.js';
import { narrateCrash } from './crashNarrator.js';
import { classifyMissingDependency } from './crashClassifier.js';
import { makeCrashDecider } from './crashKindRules.js';
import { installHintText } from './hintText.js';
import { useNamespaces } from './modResolver.js';
import { newKnownScan, useKnownIssues } from './logKnownIssues.js';
import { classifyModErrorLine, useModErrors } from './modErrorCategory.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 11, twin of Ll4Task11Test.java. Both read samples/rulebook-conformance/ll4-task11.json: inputs in which a row or
// a title could be wrong.
const BOOK = await loadBuiltinBundle();
useNamespaces(BOOK.lists);
useFatalLines(BOOK.lists);
useKnownIssues(BOOK.lists);
useModErrors(BOOK.lists);
installHintText(BOOK.text);

const SHARED = JSON.parse(readFileSync(new URL('../../../samples/rulebook-conformance/ll4-task11.json', import.meta.url), 'utf8'));
const IDS = new Set(SHARED.installed);
const MODS = SHARED.installed.map((id) => ({ id }));

function rowOf(c) {
  if (c.kind === 'report') return parseCrashReport(c.text, 'crash-x.txt', '2026-11-30T10:00:00.000Z', undefined, IDS);
  return fatalCrashRow(c.lines, c.reportPresent === true, { installed: IDS });
}

function checkRow(c) {
  const row = rowOf(c);
  if (c.row === false) {
    assert.equal(row, null);
    return;
  }
  assert.ok(row);
  const d = makeCrashDecider({ bundle: BOOK, staging: { optional: { mods: MODS } } })(row, c.text ?? '');
  const n = narrateCrash(row, d.classification, BOOK.text, MODS, false);
  const a = d.classification;
  const said = `${n.plain_english} ${n.fix_hints.join(' ')}`;
  if (c.kindOf) assert.equal(a.failure_kind, c.kindOf, said);
  if (c.rule) assert.equal(d.ruleId ?? d.rule_id, c.rule, said);
  if (c.notRule) assert.notEqual(d.ruleId ?? d.rule_id, c.notRule, said);
  if ('primary' in c) {
    assert.equal(a.primary_mod_id ?? null, c.primary, said);
    assert.ok(a.suspect_mod_id == null || a.suspect_mod_id === c.primary, said);
  }
  for (const w of c.says ?? []) assert.ok(said.includes(w), `${w} in ${said}`);
  for (const w of c.saysNot ?? []) assert.ok(!said.includes(w), `${w} in ${said}`);
}

function checkKnown(c) {
  const scan = newKnownScan(IDS);
  const hits = c.lines.flatMap((l) => scan.line(l));
  hits.push(...scan.finish());
  assert.deepEqual(hits.map((h) => [h.id, h.severity, h.mod ?? null]), c.hits);
}

function checkModLine(c) {
  const hit = classifyModErrorLine(c.line, IDS);
  const mod = hit == null || hit.primaryMod === 'unknown' ? null : hit.primaryMod;
  if (c.mod != null && c.mod.startsWith('not:')) assert.notEqual(mod, c.mod.slice(4));
  else assert.equal(mod, c.mod);
}

for (const c of SHARED.cases) {
  test(`LL4 task 11: ${c.id}`, () => {
    if (c.kind === 'known') checkKnown(c);
    else if (c.kind === 'modline') checkModLine(c);
    else checkRow(c);
  });
}

test('LL4 task 11: a very long line is read in linear time', () => {
  const long = 'a'.repeat(100_000);
  const at = Date.now();
  for (const l of [long, `[30Nov2026 10:00:20.000] [Server thread/ERROR] [${long}`, `Attempted to load class ${long}`,
    `Mod ${long} requires ${long}`, `java.lang.NoClassDefFoundError: ${long}`, `at TRANSFORMER/${long}`]) {
    const row = parseCrashReport(`---- Minecraft Crash Report ----\nDescription: x\n\n${l}\n\tat a.B.c(A.java:1)\n`, 'crash-x.txt',
      '2026-11-30T10:00:00.000Z', undefined, IDS);
    makeCrashDecider({ bundle: BOOK, staging: { optional: { mods: MODS } } })(row, '');
    fatalCrashRow([l, l], false, { installed: IDS });
    const scan = newKnownScan(IDS);
    scan.line(l);
    scan.line(l);
    classifyModErrorLine(l, IDS);
    for (const need of [`Mod alphamod requires betamod 1.0 or above, and below ${l}`, `Mod alphamod only supports betamod ${l}`]) classifyMissingDependency(need, null);
    fatalCrashRow([`[10:00:00] [main/INFO] [x/]: ModLauncher running: args [${l}`, l], false, { installed: IDS });
  }
  assert.ok(Date.now() - at < 10_000);
});
