/**
 * LL4 task 13: errors the server caught, plugin errors, boots that ended in the main thread, loggers that are no mod. The
 * cases are samples/rulebook-conformance/ll4-task13.json, shared with Ll4Task13Test (Java).
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { fatalCrashRow, useFatalLines } from './logFatalCrash.js';
import { newKnownScan, useKnownIssues } from './logKnownIssues.js';
import { aggregateModLogErrors, useModErrors } from './modErrorCategory.js';
import { runAnalysis } from './run.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

const SHARED = JSON.parse(readFileSync(new URL('../../../samples/rulebook-conformance/ll4-task13.json', import.meta.url), 'utf8'));
const bundle = await loadBuiltinBundle();
useKnownIssues(bundle.lists);
useFatalLines(bundle.lists);
useModErrors(bundle.lists);

function rows(lines, installed) {
  const scan = newKnownScan(installed && installed.length ? new Set(installed) : null);
  const out = new Map();
  for (const h of [...lines.flatMap((l) => scan.line(l)), ...scan.finish()]) {
    const key = `${h.id}|${h.mod ?? ''}`;
    if (h.drop) out.delete(key);
    else out.set(key, { id: h.id, mod: h.mod ?? null, ...(h.count ? { count: h.count } : {}) });
  }
  return [...out.values()];
}

for (const c of SHARED.cases) {
  test(`known issue: ${c.id}`, () => assert.deepEqual(rows(c.lines, c.installed), c.hits));
}

for (const c of SHARED.crash) {
  test(`crash row: ${c.id}`, () => {
    const row = fatalCrashRow(c.lines, false, { installed: new Set(SHARED.installed), now: '2026-12-01T10:00:00Z' });
    if (c.row === null) assert.equal(row, null);
    else assert.equal(row.primary_mod_id ?? null, c.row.mod);
  });
}

for (const c of SHARED.oneRow) {
  test(`one row: ${c.id}`, () => {
    assert.deepEqual(rows(c.lines).filter((r) => r.id === 'handler-error'), []);
    const row = fatalCrashRow(c.lines, false, { installed: new Set(SHARED.installed), now: '2026-12-01T10:00:00Z' });
    assert.equal(row.primary_mod_id ?? null, c.mod);
  });
}

// A record that another record of a running server follows is a caught error, whatever the log says above it.
test('every oneRow log without its end gives the issue row and no crash row with Done', () => {
  const log = SHARED.oneRow.find((c) => c.id === 'noMessage').lines;
  const cut = log.slice(0, log.findIndex((l) => l.includes('Encountered')));
  assert.deepEqual(rows([...cut, '[01Dec2026 10:00:00.000] [Server thread/INFO] [x/]: hello']).map((r) => r.mod), ['alphamod']);
  assert.equal(fatalCrashRow(cut, false, {}), null);
});

test('4,000 task errors of a running server are read in linear time', () => {
  const frame = '\tat TRANSFORMER/alphamod@1.0/com.alphamod.A.b(X.java:1) ~[alphamod-1.0.jar%23300!/:?] {re:classloading}';
  const one = ['[01Dec2026 10:00:00.000] [Server thread/ERROR] [net.minecraft.util.thread.BlockableEventLoop/FATAL]: Error executing task on Server',
    'java.lang.NullPointerException: boom', ...Array(40).fill(frame)];
  const timed = (n) => {
    const log = Array.from({ length: n }, () => one).flat();
    const t = performance.now();
    assert.equal(fatalCrashRow(log, false, {}), null);
    return performance.now() - t;
  };
  timed(500);
  const small = timed(1000);
  const large = timed(4000);
  assert.ok(large < 10 * Math.max(small, 20), `${small} ${large}`);
});

for (const c of SHARED.modlog) {
  test(`mod log: ${c.id}`, () => {
    const named = aggregateModLogErrors([c.line], new Set(c.installed ?? SHARED.installed)).map((r) => r.mod_id);
    assert.deepEqual(named, c.mod ? [c.mod] : []);
    if (!c.mod) assert.deepEqual(aggregateModLogErrors([c.line], null).map((r) => r.mod_id).filter((m) => m !== 'gone'), []);
  });
}

test('a caught error is in no crash list, and no text of the rows says crash', async () => {
  for (const id of ['eventWithListeners', 'packetWarn', 'pluginEnable', 'reportWhileRunning']) {
    const lines = SHARED.cases.find((c) => c.id === id).lines;
    const r = await runAnalysis({ logs: [{ name: 'latest.log', content: lines.join('\n') }], crashes: [], mods: [], priorFacts: null }, {});
    assert.equal((r.facts.optional.crash_summaries || []).length, 0, id);
  }
  for (const rule of bundle.rules.filter((r) => /^issue\.known\.(?:handler-error|plugin-error)/.test(r.id))) {
    assert.doesNotMatch(JSON.stringify(rule.text), /crash|stopped/i, rule.id);
  }
});

test('the patterns are linear on 100,000 characters', () => {
  const scan = newKnownScan(null);
  for (const l of ['['.repeat(100000), '[x/ERROR] ['.repeat(9000), `[a] [b/ERROR] [${'EventBus/'.repeat(11000)}`, `[a]${' [b]'.repeat(25000)}`]) {
    const t = Date.now();
    scan.line(l);
    fatalCrashRow([l, l], false, {});
    aggregateModLogErrors([l, `[ERROR] ${'.json:a from mod '.repeat(6000)}`], null);
    assert.ok(Date.now() - t < 2000);
  }
});

test('a bad stack or stop item is a problem', async () => {
  const { knownIssueProblems } = await import('./logKnownIssues.js');
  // A stack item may have more lines, each an item with the same id.
  assert.equal(knownIssueProblems(['a-b warning stack line=x', 'a-b warning stack line=y']).length, 0);
  assert.equal(knownIssueProblems(['a-b warning stack line=x', 'a-b warning line=y', 'c-d info line=x', 'c-d info line=y', 'e-f info line=x', 'e-f info stack line=y', 'g-h info stack line=x', 'g-h warning stack line=y']).length, 4);
  assert.equal(knownIssueProblems(['a-b warning stack line=x near=y', 'c-d info stop line=x', 'e-f info stop bare line=x']).length, 1);
});
