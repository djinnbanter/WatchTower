import { test } from 'node:test';
import assert from 'node:assert/strict';
import { deriveHealth } from './drFactsBuilder.js';

// Same rule as the jar: only an unreviewed crash (a live CRASH_REPORT row) sets the status. Other rows count but never set it.
test('a historical critical row alone leaves the status ok', () => {
  const health = deriveHealth([{ id: 'issue.memory.oom', severity: 'critical', historical: true }]);
  assert.equal(health.status, 'ok');
  assert.equal(health.current_status, 'ok');
});

test('a live critical or warning row without a crash leaves the status ok', () => {
  assert.equal(deriveHealth([{ id: 'issue.memory.oom', severity: 'critical', historical: false }]).status, 'ok');
  assert.equal(deriveHealth([{ id: 'issue.log.stale', severity: 'warning' }]).status, 'ok');
});

test('a live CRASH_REPORT row gives critical', () => {
  const health = deriveHealth([{ id: 'CRASH_REPORT', severity: 'critical' }]);
  assert.equal(health.status, 'critical');
  assert.equal(health.current_status, 'critical');
});

test('a historical CRASH_REPORT row leaves the status ok', () => {
  assert.equal(deriveHealth([{ id: 'CRASH_REPORT', severity: 'critical', historical: true }]).status, 'ok');
});


// The words follow the jar: current_status comes from the live rows, status only from a crash.
test('a live critical row without a crash gives status ok and current_status critical', () => {
  const text = { 'text.brief.fmt.status_note_overall': 'Overall {overall}; current session status is {current}.' };
  const health = deriveHealth([{ id: 'SERVER_DOWN', severity: 'critical' }], { javaRunning: false, text });
  assert.equal(health.status, 'ok');
  assert.equal(health.current_status, 'critical');
  assert.equal(health.status_note, 'Overall ok; current session status is critical.');
});

test('a live warning row gives current_status warning, a historical one gives ok', () => {
  assert.equal(deriveHealth([{ id: 'issue.log.stale', severity: 'warning' }]).current_status, 'warning');
  assert.equal(deriveHealth([{ id: 'issue.memory.oom', severity: 'critical', historical: true }]).current_status, 'ok');
});

test('no rows: running Java is ok, a stopped one is warning, an unknown one is ok', () => {
  assert.equal(deriveHealth([], { javaRunning: true }).current_status, 'ok');
  assert.equal(deriveHealth([], { javaRunning: false }).current_status, 'warning');
  assert.equal(deriveHealth([], { javaRunning: false, javaUnknown: true }).current_status, 'ok');
});
// R63 (OPS-02): every unreviewed crash is in the issue, the ones from before the last start included.
import { buildFacts } from './drFactsBuilder.js';
import { buildStagingSkeleton } from './stagingBuilder.js';

function stagingWithCrashes(files, serverStarted) {
  const s = buildStagingSkeleton({});
  s.minecraft.log_had_activity_in_window = true;
  s.minecraft.clean_shutdown_seen = true;
  s.minecraft.server_started = serverStarted;
  s.minecraft.new_crash_reports = files.map(([file, time]) => ({ file, time, text: 'Description: test' }));
  return s;
}

test('preStartCrashIsInTheIssue', () => {
  const s = stagingWithCrashes(
    [['crash-2026-11-19_09.00.00-server.txt', '2026-11-19T09:00:00Z'],
      ['crash-2026-11-20_12.00.00-server.txt', '2026-11-20T12:00:00Z']],
    '2026-11-20T10:00:00Z');
  const facts = buildFacts(s, {});
  const row = facts.issues.find((i) => i.id === 'CRASH_REPORT');
  assert.ok(row, 'a CRASH_REPORT issue is raised');
  assert.match(row.message, /crash-2026-11-19_09\.00\.00-server\.txt/);
  assert.match(row.message, /crash-2026-11-20_12\.00\.00-server\.txt/);
});

test('onlyPreStartCrashStillGivesCritical', () => {
  const s = stagingWithCrashes([['crash-2026-11-19_09.00.00-server.txt', '2026-11-19T09:00:00Z']], '2026-11-20T10:00:00Z');
  const facts = buildFacts(s, {});
  assert.equal(facts.health.status, 'critical');
});

// R63 (OPS-07): the Java rule has no upper bound on the gap, so neither does the DR viewer.
// R63 (OPS-08): the server rows now come from the built-in rules, so the test runs them.
import { applyServerRules } from './serverRules.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';
import { runAnalysis } from './run.js';
import { readFileSync } from 'node:fs';

async function withServerRules(s, flags = {}) {
  Object.assign(s.flags, flags);
  const facts = buildFacts(s, {});
  applyServerRules(facts, s, await loadBuiltinBundle());
  return facts;
}

for (const gap of [61, 600]) {
  test(`abnormalStopHasNoUpperBound (gap ${gap})`, async () => {
    const s = buildStagingSkeleton({});
    s.minecraft.log_had_activity_in_window = true;
    s.minecraft.clean_shutdown_seen = false;
    s.minecraft.server_started = '2026-11-20T10:00:00Z';
    s.health_log_gap_minutes = gap;
    const facts = await withServerRules(s);
    const row = facts.issues.find((i) => i.id === 'ABNORMAL_STOP');
    assert.ok(row, 'ABNORMAL_STOP is raised');
    assert.equal(row.severity, 'critical');
  });
}

test('serverDownComesFromTheRunner', async () => {
  const s = buildStagingSkeleton({});
  s.minecraft.log_had_activity_in_window = true;
  s.minecraft.clean_shutdown_seen = true;
  s.minecraft.server_started = false;
  const facts = await withServerRules(s);
  const row = facts.issues.find((i) => i.id === 'SERVER_DOWN');
  assert.ok(row, 'SERVER_DOWN is raised for a log with activity and no Java process');
  assert.equal(row.title, 'Server not running');
  assert.equal(row.severity, 'warning');
  // A down server is an issue row, not a crash: the word stays ok, as in the jar.
  assert.equal(facts.health.status, 'ok');
  assert.equal(facts.health.current_status, 'warning');
  const src = readFileSync(new URL('./drFactsBuilder.js', import.meta.url), 'utf8');
  assert.ok(!src.includes('did not reach'), 'the JS wording for SERVER_DOWN is gone');
});

test('runningJavaDoesNotRaiseDown', async () => {
  const s = buildStagingSkeleton({});
  s.minecraft.log_had_activity_in_window = true;
  s.minecraft.clean_shutdown_seen = false;
  s.minecraft.server_started = true;
  const facts = await withServerRules(s, { java_running: true });
  assert.ok(!facts.issues.some((i) => i.id === 'SERVER_DOWN' || i.id === 'ABNORMAL_STOP'));
  assert.equal(facts.health.java_running, true);
});

test('runAnalysisTakesJavaRunningFromThePack', async () => {
  const lines = ['[10:00:00] [Server thread/INFO]: Starting minecraft server', '[10:00:05] [Server thread/INFO]: Done (4.0s)! For help, type "help"'];
  const log = { name: 'latest.log', content: lines.join(String.fromCharCode(10)) + String.fromCharCode(10) };
  const running = await runAnalysis({ logs: [log], crashes: [], mods: [], priorFacts: { health: { java_running: true } } }, {});
  assert.ok(!running.facts.issues.some((i) => i.id === 'SERVER_DOWN' || i.id === 'ABNORMAL_STOP'));
  assert.equal(running.facts.health.java_running, true);
});

// R63 (OPS-08): java_running comes from the pack, not a constant.
test('javaRunningComesFromPack', () => {
  assert.equal(deriveHealth([], { javaRunning: true }).java_running, true);
  assert.equal(deriveHealth([]).java_running, false);
});

// A DR pack never probes the panel, so the panel state is unknown, not down.
test('the panel is unknown in a DR snapshot, not down', async () => {
  const { buildStagingSkeleton } = await import('./stagingBuilder.js');
  assert.equal(deriveHealth([]).panel_running, null);
  assert.equal('panel_running' in buildStagingSkeleton().flags, false);
});

// R63 review M4: a rulebook error must not make the server rows vanish without a word.
test('brokenServerRulesShowANotice', async () => {
  const s = buildStagingSkeleton({});
  s.minecraft.log_had_activity_in_window = true;
  s.minecraft.clean_shutdown_seen = false;
  s.flags.java_running = false;
  s.collection_warnings = [];
  const facts = buildFacts(s, {});
  const real = await loadBuiltinBundle();
  const broken = { ...real };
  Object.defineProperty(broken, 'facts', { get() { throw new Error('rulebook facts unreadable'); } });
  const origWarn = console.warn;
  console.warn = () => {};
  try {
    applyServerRules(facts, s, broken);
  } finally {
    console.warn = origWarn;
  }
  assert.equal(s.collection_warnings.length, 1, 'one visible notice');
  const note = s.collection_warnings[0];
  assert.ok(note.startsWith('The server checks could not run'), note);
  assert.ok(note.endsWith('rulebook facts unreadable'), 'the reason is filled in: ' + note);
  assert.ok(!facts.issues.some((i) => i.id === 'SERVER_DOWN' || i.id === 'ABNORMAL_STOP'));
});

// 23 Nov ruling (I4): one row for one stop. Server not running only when the abnormal stop row is not raised.
test('oneRowForOneStop', async () => {
  const s = buildStagingSkeleton({});
  s.minecraft.log_had_activity_in_window = true;
  s.minecraft.clean_shutdown_seen = false;
  s.minecraft.server_started = '2026-11-20T10:00:00Z';
  const facts = await withServerRules(s);
  assert.ok(facts.issues.some((i) => i.id === 'ABNORMAL_STOP'), 'the stop row is raised');
  assert.ok(!facts.issues.some((i) => i.id === 'SERVER_DOWN'), 'no second row for the same stop');
});

test('neverReachedDoneKeepsTheStartupWording', async () => {
  const s = buildStagingSkeleton({});
  s.minecraft.log_had_activity_in_window = true;
  s.minecraft.clean_shutdown_seen = false;
  s.minecraft.server_started = false;
  const facts = await withServerRules(s);
  const rows = facts.issues.filter((i) => i.id === 'ABNORMAL_STOP' || i.id === 'SERVER_DOWN');
  assert.equal(rows.length, 1, 'one row: ' + JSON.stringify(rows.map((r) => r.id)));
  assert.equal(rows[0].id, 'ABNORMAL_STOP');
  assert.match(rows[0].message, /failed during startup/);
});

// R63 final review, Important 1: a pack is judged at its own time, not at the time it is opened.

const PACK_TIME = '2026-11-20T12:00:00Z';
const CRASH_TEXT = 'Time: 2026-11-17 12:00:00\nDescription: Ticking entity\n\njava.lang.NullPointerException: boom\n\tat com.example.Thing.tick(Thing.java:1)\n';

async function crashRowsOpenedAt(nowIso) {
  const realNow = Date.now;
  Date.now = () => new Date(nowIso).getTime();
  try {
    const packSec = Math.floor(new Date(PACK_TIME).getTime() / 1000);
    const bundle = {
      logs: [],
      // three days before the pack was made, inside the 168 hour window of the pack
      crashes: [{ name: 'crash-2026-11-17_12.00.00-server.txt', content: CRASH_TEXT, mtime: packSec - 3 * 86400 }],
      mods: [],
      priorFacts: { meta: { generated: PACK_TIME }, health: { java_running: false } },
    };
    const { facts } = await runAnalysis(bundle, { loader: 'neoforge' });
    return (facts.optional?.crash_summaries || []).map((c) => c.file);
  } finally {
    Date.now = realNow;
  }
}

test('crashWindowUsesPackTimeNotOpenTime', async () => {
  const sameDay = await crashRowsOpenedAt('2026-11-20T13:00:00Z');
  const monthLater = await crashRowsOpenedAt('2026-12-25T13:00:00Z');
  assert.equal(sameDay.length, 1, 'the crash is in the window at pack time');
  assert.deepEqual(monthLater, sameDay);
});
