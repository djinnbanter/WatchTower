import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseCrashReport } from './crashScanner.js';
import { MAX_LINES, frameOfLine, threadOfLine } from './crashStack.js';
import { fatalCrashRow, useFatalLines } from './logFatalCrash.js';
import { extractMixinConfigs } from './crashClassifier.js';
import { narrateCrash } from './crashNarrator.js';
import { makeCrashDecider } from './crashKindRules.js';
import { installHintText } from './hintText.js';
import { useNamespaces } from './modResolver.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 10 round 3, twin of Ll4Task10Round3Test.java (the log and report inputs). Names are made up.
const BOOK = await loadBuiltinBundle();
useNamespaces(BOOK.lists);
useFatalLines(BOOK.lists);
installHintText(BOOK.text);

const FATAL = '[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed';
const STOP = '[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server';
const HEADER = '---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: ';
const HEAD = `${HEADER}Exception in server tick loop\n\n`;
const NPE = 'java.lang.NullPointerException: x';
const IDS = ['alphamod', 'betamod', 'gammamod', 'squaremap'];
const L = (...lines) => lines.join('\n') + '\n';
const xf = (id, cls) => `\tat TRANSFORMER/${id}@1.0/${cls}.run(A.java:1)`;
const mc = (cls, method = 'tick') => `\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.${cls}.${method}(A.java:1)`;
const ALPHA = xf('alphamod', 'com.ex.alphamod.A');
const BETA = xf('betamod', 'com.ex.betamod.B');
const game = (n) => Array.from({ length: n }, (_, i) => mc(`G${i}`)).join('\n');
const repeat = (n, ...lines) => Array.from({ length: n }, () => lines.join('\n')).join('\n');
const raw = (text, ids = IDS) => parseCrashReport(text, 'crash-x.txt', '2026-11-30T10:00:00.000Z', undefined, new Set(ids));
const parse = (body, ...ids) => raw(HEAD + body, ids).primary_mod_id ?? null;
const logRow = (ids, ...lines) => fatalCrashRow(lines.join('\n').split('\n'), false, { installed: new Set(ids) });
const logMod = (...lines) => logRow([], ...lines).primary_mod_id ?? null;

function loadReport(...ids) {
  let s = `${HEADER}Mod loading failures have occurred; consult the issue messages for more details\n\n`
    + 'net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed\n\n\n'
    + 'A detailed walkthrough of the error, its code path and all known details is as follows:\n-----\n\n-- Head --\nThread: main\n\n';
  for (const id of ids) {
    s += `-- Mod loading issue for: ${id} --\nDetails:\n\tMod file: /srv/mods/${id}-1.0.jar\n`
      + `\tFailure message: The Mod (${id}) has failed to load correctly\n\t\t${NPE}\n`
      + `\tException message: ${NPE}\nStacktrace:\n${xf(id, `com.ex.${id}.A`)}\n\n`;
  }
  return `${s}\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n`;
}

test('R2-2: the cause of a log entry is read past the excerpt', () => {
  assert.equal(logMod(FATAL, 'java.lang.RuntimeException: one', ALPHA, game(90),
    'Caused by: java.lang.RuntimeException: two', ALPHA, game(90), `Caused by: ${NPE}`, game(20), BETA, STOP), 'betamod');
  assert.equal(logMod(FATAL, 'java.lang.RuntimeException: one', ALPHA, game(198), `Caused by: ${NPE}`, BETA, STOP), 'betamod');
  assert.equal(logMod(FATAL, 'java.lang.RuntimeException: one', ALPHA, game(198), `Caused by: ${NPE}`, mc('A'), STOP), 'alphamod');
  assert.equal(logMod(FATAL, NPE, ALPHA, game(300), STOP, BETA), 'alphamod');
  assert.equal(logRow([], FATAL, 'java.lang.RuntimeException: one', ALPHA, game(300), STOP).log_excerpt.split('\n').length, 200);
});

test('R2-2: an entry longer than the bound names none', () => {
  const endless = game(MAX_LINES + 10);
  assert.equal(logMod(FATAL, 'java.lang.RuntimeException: one', ALPHA, endless, `Caused by: ${NPE}`, BETA, STOP), null);
  assert.equal(logMod(FATAL, 'java.lang.RuntimeException: one', ALPHA, game(MAX_LINES - 10), STOP), 'alphamod');
  assert.equal(logMod(FATAL, NPE, ALPHA, STOP, endless), 'alphamod');
});

test('R2-2: an endless entry is read in time', () => {
  const lines = [FATAL, '[30Nov2026 10:00:03.000] [main/WARN] [x/]: next', ...Array(20000).fill('Mod loading has failed')];
  const t = performance.now();
  fatalCrashRow(lines, false, { installed: new Set(['alphamod']) });
  assert.ok(performance.now() - t < 3000, `took ${performance.now() - t} ms`);
});

const soe = (...frames) => parse(L('java.lang.StackOverflowError: null', ...frames), 'alphamod', 'betamod', 'sodium');

test('R2-3: only the mod whose frames repeat owns an overflow', () => {
  const sodium = xf('sodium', 'net.caffeinemc.mods.sodium.A');
  assert.equal(soe(repeat(20, mc('A'), mc('B')), ALPHA), null);
  assert.equal(soe(repeat(20, sodium, xf('sodium', 'net.caffeinemc.mods.sodium.B')), ALPHA), null);
  assert.equal(soe(repeat(20, mc('A')), ALPHA, BETA), null);
  assert.equal(soe(ALPHA, mc('A')), null);
  assert.equal(soe(repeat(20, ALPHA)), 'alphamod');
  assert.equal(soe(repeat(20, ALPHA, mc('A')), BETA), 'alphamod');
  assert.equal(soe(repeat(20, ALPHA, BETA)), null);
  assert.equal(logMod(FATAL, 'java.lang.StackOverflowError: null', repeat(20, mc('A'), mc('B')), ALPHA, STOP), null);
});

test('R2-m1: a jstack dump names no worker mod', () => {
  for (const head of ['"W" #31 prio=5 tid=0x2 waiting', '"W" #31 [1234] daemon prio=5 os_prio=0 cpu=1.0ms tid=0x2 nid=0x4 waiting',
    '#31 "W" virtual', '"W" prio=5 Id=31 WAITING']) {
    assert.equal(logMod(FATAL, NPE, mc('A'), head, ALPHA, STOP), null, head);
    assert.equal(parse(L(NPE, mc('A'), '', head, ALPHA), 'alphamod'), null, head);
  }
  assert.equal(logMod(FATAL, NPE, mc('A'), '"Server thread" #31 prio=5 tid=0x2 waiting', ALPHA, STOP), 'alphamod');
  assert.equal(logMod(FATAL, 'java.lang.IllegalStateException: "W" is not here', ALPHA, STOP), 'alphamod');
});

test('R2-m2: a handler that met a disk or database error is not named', () => {
  const handler = mc('Level', 'handler$abc000$alphamod$onTick');
  for (const e of ['java.util.zip.ZipException: x', 'java.sql.SQLException: x', 'java.util.concurrent.TimeoutException: x']) {
    assert.equal(parse(L(e, handler), 'alphamod'), null, e);
  }
  assert.equal(parse(L('java.util.ConcurrentModificationException: x', handler), 'alphamod'), 'alphamod');
});

test('R2-m3: the bootstrap layer is not a mod', () => {
  const boot = xf('mc-bootstrap', 'com.ex.Boot');
  assert.equal(parse(L(NPE, boot)), null);
  assert.equal(logMod(FATAL, NPE, boot, STOP), null);
  assert.equal(parse(L(NPE, boot, ALPHA)), 'alphamod');
});

test('R2-m4: a frame with a knot prefix or none reads the same as in Java', () => {
  for (const p of ['knot//', '']) {
    const a = `\tat ${p}com.ex.alphamod.A.run(A.java:1)`;
    const b = `\tat ${p}com.ex.betamod.B.run(B.java:1)`;
    // No name by the words of a package: only the class is kept (round 4).
    assert.equal(parse(L(NPE, a), 'alphamod', 'betamod'), null, p);
    assert.equal(raw(HEAD + L(NPE, a)).first_class, 'com.ex.alphamod.A', p);
    assert.equal(raw(HEAD + L('java.lang.RuntimeException: o', a, `Caused by: ${NPE}`, b)).first_class, 'com.ex.betamod.B', p);
    assert.equal(logRow(['alphamod', 'betamod'], FATAL, NPE, a, STOP).primary_mod_id ?? null, null, p);
  }
});

test('R2-m4: bare carriage returns read like line feeds', () => {
  const text = `${HEAD}${L('java.lang.RuntimeException: outer', ALPHA, `Caused by: ${NPE}`, BETA)}\n-- System Details --\n${xf('gammamod', 'com.ex.G')}`;
  const plain = `${HEAD}${L(NPE, mc('A'))}\n-- System Details --\n${ALPHA}`;
  for (const end of ['\n', '\r\n', '\r']) {
    assert.equal(raw(text.replaceAll('\n', end)).primary_mod_id, 'betamod');
    assert.equal(raw(plain.replaceAll('\n', end)).primary_mod_id ?? null, null);
  }
});

test('R2-m5: a line of prose is not a frame', () => {
  assert.equal(frameOfLine('at least one mod failed (see above)'), null);
  assert.equal(frameOfLine('\tat first(sight)'), null);
  assert.ok(frameOfLine('\tat LAYER PLUGIN/x@1/com.ex.A.run(A.java:1)'));
  assert.ok(frameOfLine('\tat com.ex.A$$Lambda/0x0000012.run(Unknown Source)'));
  assert.equal(parse(L(NPE, 'at least one mod failed', mc('Level', 'handler$abc000$alphamod$onTick')), 'alphamod'), 'alphamod');
});

test('R2-m6: a second report or a pasted log names no mod', () => {
  const first = `${HEAD}${L(NPE, mc('A'))}\n\nA detailed walkthrough\n\n-- Head --\nThread: x\n`;
  for (const more of [`${HEAD}${L(NPE, ALPHA)}`, `[10:00:01] [main/ERROR]: x\n${ALPHA}\n`, `[30Nov2026 10:00:01.000] [main/ERROR]: x\n${ALPHA}\n`,
    `2026-11-30 10:00:01 x\n${ALPHA}\n`, `Description: y\n${ALPHA}\n`]) {
    assert.equal(raw(`${first}\n${more}`).primary_mod_id ?? null, null, more);
  }
  assert.equal(raw(`${first}Stacktrace:\n${ALPHA}\n`).primary_mod_id, 'alphamod');
});

test('the loading issue sections name one mod or list them all', () => {
  assert.equal(raw(loadReport('alphamod')).primary_mod_id, 'alphamod');
  const two = raw(loadReport('alphamod', 'betamod'));
  assert.equal(two.primary_mod_id ?? null, null);
  assert.equal(two.owner_unclear, true);
  assert.deepEqual(two.failed_mods, ['alphamod', 'betamod']);
  assert.equal(raw(loadReport('neoforge')).primary_mod_id ?? null, null);
});

test('the steps of client-only mods stay above the list step', () => {
  const client = 'java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER';
  const text = loadReport('alphamod', 'betamod').replaceAll(NPE, client);
  const row = raw(text);
  const d = makeCrashDecider({ bundle: BOOK, staging: { optional: { mods: IDS.map((id) => ({ id })) } } })(row, text);
  const n = narrateCrash(row, d.classification, BOOK.text, IDS.map((id) => ({ id })), false);
  assert.equal(d.classification.failure_kind, 'mod_client_on_server');
  assert.equal(n.plain_english, '2 mods failed to load: alphamod, betamod.');
  const hints = n.fix_hints.join(' ');
  assert.ok(hints.includes('alphamod loads client code') && hints.includes('betamod loads client code') && hints.includes('one at a time'), hints);
});

test('a very long line is read in time', () => {
  const a = 'A '.repeat(50000);
  for (const line of [`\tat ${a}`, `"${a}`, `#1 "${a}`, `-- Mod loading issue for: ${a}`, `[10${a}`, `"W" ${'p'.repeat(100000)}`]) {
    const t = performance.now();
    frameOfLine(line);
    threadOfLine(line);
    raw(`${HEAD}${L(NPE, line)}`);
    assert.ok(performance.now() - t < 600, `${line.slice(0, 20)} took ${performance.now() - t}`);
  }
});

test('the mixin config scan of a 100,000 letter line is linear', () => {
  for (const line of ['a'.repeat(100000), 'a.'.repeat(50000), 'a-'.repeat(50000)]) {
    const text = `conflict mixin ${line}`;
    const t = performance.now();
    extractMixinConfigs(text);
    assert.ok(performance.now() - t < 200, `took ${performance.now() - t}`);
  }
});
