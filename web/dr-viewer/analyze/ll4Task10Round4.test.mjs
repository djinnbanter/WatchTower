import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseCrashReport } from './crashScanner.js';
import { MAX_LINES } from './crashStack.js';
import { fatalCrashRow, useFatalLines } from './logFatalCrash.js';
import { narrateCrash } from './crashNarrator.js';
import { makeCrashDecider } from './crashKindRules.js';
import { installHintText } from './hintText.js';
import { useNamespaces } from './modResolver.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 10 round 4, twin of Ll4Task10Round4Test.java. Each input is one in which a mod that is not the cause could be
// named. Names are made up.
const BOOK = await loadBuiltinBundle();
useNamespaces(BOOK.lists);
useFatalLines(BOOK.lists);
installHintText(BOOK.text);

const FATAL = '[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed';
const STOP = '[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server';
const HEADER = '---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: ';
const HEAD = `${HEADER}Exception in server tick loop\n\n`;
const SECTION = '\n\nA detailed walkthrough of the error, its code path and all known details is as follows:\n-----\n\n-- Head --\nThread: Server thread\n';
const DETAILS = '\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n';
const TAIL = `${SECTION}${DETAILS}`;
const NPE = 'java.lang.NullPointerException: x';
const SOE = 'java.lang.StackOverflowError: null';
const INJECT = 'org.spongepowered.asm.mixin.injection.throwables.InjectionError: Critical injection failure: ';
const IDS = ['alphamod', 'betamod', 'gammamod', 'squaremap', 'chunky'];
const L = (...lines) => lines.join('\n') + '\n';
const xf = (id, cls) => `\tat TRANSFORMER/${id}@1.0/${cls}.run(A.java:1)`;
const mc = (cls, method = 'tick') => `\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.${cls}.${method}(A.java:1)`;
const ALPHA = xf('alphamod', 'com.ex.alphamod.A');
const BETA = xf('betamod', 'com.ex.betamod.B');
const GAMMA = xf('gammamod', 'com.ex.gammamod.C');
const repeat = (n, ...lines) => Array.from({ length: n }, () => lines.join('\n')).join('\n');
const MODS = IDS.map((id) => ({ id }));

function answer(row, text = '') {
  const d = makeCrashDecider({ bundle: BOOK, staging: { optional: { mods: MODS } } })(row, text);
  const n = narrateCrash(row, d.classification, BOOK.text, MODS, false);
  const c = d.classification;
  return { row, kind: c.failure_kind, primary: c.primary_mod_id ?? null, suspect: c.suspect_mod_id ?? null,
    stall: c.stall_mod_id ?? null, plain: n.plain_english, hints: n.fix_hints, said: `${n.plain_english} ${n.fix_hints.join(' ')}` };
}
const raw = (text) => parseCrashReport(text, 'crash-x.txt', '2026-11-30T10:00:00.000Z', undefined, new Set(IDS));
const whole = (text) => answer(raw(text), text);
const report = (body) => whole(HEAD + body + TAIL);
const log = (...lines) => answer(fatalCrashRow(lines.join('\n').split('\n'), false, { installed: new Set(IDS) }));

function none(r, ...ids) {
  assert.equal(r.primary, null, r.said);
  assert.equal(r.suspect, null, r.said);
  for (const id of ids) assert.ok(!r.said.includes(id), r.said);
}

function only(r, id, ...others) {
  assert.equal(r.primary, id, r.said);
  assert.ok(r.suspect == null || r.suspect === id, r.said);
  for (const o of others) assert.ok(!r.said.includes(o), r.said);
}

const WRAP = mc('Level', 'wrapOperation$zza000$alphamod$wrapSet');

test('R3-1: a handler that wraps a call is no part of the loop', () => {
  none(report(L(SOE, repeat(60, WRAP, mc('Level', 'setBlock'), mc('Block', 'neighborChanged')))), 'alphamod');
  for (const kind of ['wrapMethod', 'redirect', 'wrapWithCondition']) {
    none(report(L(SOE, repeat(60, mc('Level', `${kind}$zza000$alphamod$x`), mc('Level', 'setBlock')))), 'alphamod');
  }
  // The code the handler ran, up to the call it wraps.
  none(report(L(SOE, repeat(60, mc('Level', 'setBlock'), '\tat com.llamalad7.mixinextras.injector.wrapoperation.A.call(A.java:1)',
    xf('alphamod', 'com.ex.alphamod.Hooks'), WRAP))), 'alphamod');
  none(log(FATAL, SOE, repeat(60, WRAP, mc('Level', 'setBlock')), STOP), 'alphamod');
  // Near miss: a mod that calls itself below a wrapper of its own, and an inject handler that makes a call.
  only(report(L(SOE, repeat(60, ALPHA, mc('Level', 'setBlock')))), 'alphamod');
  only(report(L(SOE, repeat(60, mc('Level', 'handler$zza000$alphamod$onSet'), mc('Level', 'setBlock')))), 'alphamod');
});

test('R3-1: a place must repeat about as often as the loop', () => {
  const cfg = xf('alphamod', 'com.ex.alphamod.Cfg');
  none(report(L(SOE, cfg, cfg, repeat(200, mc('A'), mc('B')))), 'alphamod');
  only(report(L(SOE, cfg, cfg, repeat(200, BETA, mc('B')))), 'betamod', 'alphamod');
  // A second mod that is in every third place of the loop is in the loop.
  none(report(L(SOE, repeat(60, ALPHA, ALPHA, ALPHA, BETA))), 'alphamod', 'betamod');
  none(report(L(SOE, repeat(60, ALPHA, mc('Level', 'redirect$zza000$betamod$x')))), 'alphamod', 'betamod');
});

test('R3-2: a word of a package names no mod', () => {
  for (const p of ['knot//', '']) {
    for (const w of ['plugin', 'addon', 'support', 'mixin', 'shadow', 'hooks', 'module']) {
      none(report(L(NPE, `\tat ${p}org.other.${w}.betamod.H.run(A.java:1)`)), 'betamod');
    }
    none(report(L(NPE, `\tat ${p}dev.vendor.mods.alphamod.addition.Plugin.run(A.java:1)`)), 'alphamod');
    none(report(L(NPE, `\tat ${p}me.stranger.lib.Core.run(A.java:1)`, `\tat ${p}com.ex.alphamod.A.run(A.java:1)`)), 'alphamod');
    none(report(L('java.lang.RuntimeException: o', `\tat ${p}com.ex.alphamod.A.run(A.java:1)`, `Caused by: ${NPE}`,
      `\tat ${p}me.stranger.lib.Core.run(A.java:1)`)), 'alphamod');
    none(log(FATAL, NPE, `\tat ${p}com.ex.alphamod.A.run(A.java:1)`, STOP), 'alphamod');
  }
  // Nor for a client class on the server.
  const client = 'java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/Gui for invalid dist DEDICATED_SERVER';
  const r = report(L(client, '\tat org.other.plugin.betamod.H.run(A.java:1)'));
  assert.equal(r.kind, 'mod_client_on_server');
  none(r, 'betamod');
});

test('a frame of a later section is not asked when a stranger threw', () => {
  none(whole(`${HEAD}${L(NPE, '\tat me.stranger.lib.Core.run(A.java:1)')}${SECTION}Stacktrace:\n${ALPHA}\n${DETAILS}`), 'alphamod');
  only(whole(`${HEAD}${L(NPE, mc('A'))}${SECTION}Stacktrace:\n${ALPHA}\n${DETAILS}`), 'alphamod');
});

test('a suppressed stack is not the failure', () => {
  const closed = L(NPE, mc('A'), '\tSuppressed: java.lang.IllegalStateException: close', `\t${ALPHA}`);
  none(report(closed), 'alphamod');
  none(log(FATAL, ...closed.trim().split('\n'), STOP), 'alphamod');
  none(whole(`${HEAD}${L(NPE, mc('A'))}${SECTION}Stacktrace:\n\tSuppressed: java.lang.IllegalStateException: close\n${ALPHA}\n${DETAILS}`), 'alphamod');
  // The loader's own way: the failures of its workers hang on one exception.
  const hung = (...fs) => L('java.util.concurrent.CompletionException: x', mc('A'), ...fs.flatMap((f) => [`\tSuppressed: ${NPE}`, `\t${f}`]));
  only(report(hung(ALPHA, ALPHA)), 'alphamod');
  none(report(hung(ALPHA, BETA)), 'alphamod', 'betamod');
});

test('a report that lost its line ends names a mod only when it is the only one', () => {
  const flat = (...lines) => (HEAD + lines.join('\n')).replace(/\s*\n\s*/g, ' ');
  only(whole(flat(NPE, ALPHA, mc('A'))), 'alphamod');
  // An unknown crash quotes the text, so only the named mods are asked.
  none(whole(flat('java.lang.RuntimeException: o', ALPHA, `Caused by: ${NPE}`, BETA)));
  none(whole(flat(SOE, ALPHA, mc('A'), mc('A'))));
  none(whole(flat(NPE, mc('A'), `Suppressed: ${NPE}`, ALPHA)));
});

test('R3-4: what is pasted below a report is not read, and one row names one mod', () => {
  const own = `${HEAD}${L(NPE, GAMMA)}${TAIL}\n`;
  const r = whole(`${own}[10:00:01] [main/ERROR]: x\n\tMod File: /srv/mods/alphamod-1.0.jar\n`);
  only(r, 'gammamod', 'alphamod');
  assert.equal(r.row.mod_file, undefined);
  only(whole(`${own}[10:00:01] [main/ERROR]: ${INJECT}x in betamod.mixins.json:M from mod betamod\nCaused by: ${INJECT}x in betamod.mixins.json:M from mod betamod\n`), 'gammamod', 'betamod');
  none(whole(`${HEAD}${L(NPE, mc('A'))}${TAIL}\n${HEAD}${L(NPE, ALPHA)}\tMod File: /srv/mods/alphamod-1.0.jar\n\tFailure message: A (alphamod) has failed to load correctly\n`), 'alphamod');
  // A decided owner stays the suspect, whatever a Mod File line or the words of the report say.
  only(whole(`${HEAD}${L(NPE, GAMMA)}${SECTION}\tMod File: /srv/mods/alphamod-1.0.jar\n${DETAILS}`), 'gammamod', 'alphamod');
  only(whole(`${HEADER}Ticking alphamod:thing\n\n${L(NPE, GAMMA)}${TAIL}`), 'gammamod');
  // An owner that nothing proves is not replaced by a Mod File line.
  none(whole(`${HEAD}${L(SOE, repeat(20, ALPHA, BETA))}${SECTION}\tMod File: /srv/mods/alphamod-1.0.jar\n${DETAILS}`));
});

function loadReport(details) {
  let s = `${HEADER}Mod loading failures have occurred; consult the issue messages for more details\n\n`
    + 'net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed\n\n\n'
    + 'A detailed walkthrough of the error, its code path and all known details is as follows:\n-----\n\n-- Head --\nThread: main\n\n';
  for (const [id, why] of Object.entries(details)) {
    s += `-- Mod loading issue for: ${id} --\nDetails:\n\tMod file: /srv/mods/${id}-1.0.jar\n`
      + `\tFailure message: The Mod (${id}) has failed to load correctly\n\t\t${why}\n\tException message: ${why}\n\n`;
  }
  return s + DETAILS;
}

test('R3-5: with two failed mods every mod is in the sentence', () => {
  const r = whole(loadReport({ alphamod: `${INJECT}x in alphamod.mixins.json:M from mod alphamod`, betamod: NPE }));
  assert.equal(r.kind, 'mod_load_mixin');
  assert.equal(r.primary, null);
  assert.equal(r.suspect, null);
  assert.equal(r.plain, '2 mods failed to load: alphamod, betamod.');
  assert.ok(r.said.includes('one at a time'), r.said);
  for (const why of ['MixinInitialisationError: Error initialising mixin config alphamod.mixins.json',
    'net.minecraft.ResourceLocationException: Non [a-z0-9/._-] character in path of location: alphamod:Bad']) {
    const x = whole(loadReport({ alphamod: why, betamod: NPE }));
    assert.equal(x.primary, null, x.said);
    assert.ok(x.plain.includes('alphamod') === x.plain.includes('betamod'), x.said);
  }
});

test('R3-m1 and m2: a part that was not read leaves the owner open', () => {
  const game = Array.from({ length: MAX_LINES + 10 }, (_, i) => mc(`G${i}`)).join('\n');
  none(report(L('java.lang.RuntimeException: o', ALPHA, game, `Caused by: ${NPE}`, BETA)), 'alphamod', 'betamod');
  const row = raw(`${HEAD}${L('java.lang.RuntimeException: o', ALPHA, `Caused by: ${INJECT}x in betamod.mixins.json:M from mod betamod`, game, `Caused by: ${NPE}`, GAMMA)}${TAIL}`);
  assert.equal(row.owner_cut, true);
  assert.equal(answer(row).primary, null);
});

test('R3-m3: the mixin error of a deeper cause is read', () => {
  const r = report(L('java.lang.RuntimeException: Mixin transformation failed', ALPHA,
    'Caused by: org.spongepowered.asm.mixin.transformer.throwables.MixinTransformerError: An unexpected critical error was encountered',
    'Caused by: org.spongepowered.asm.mixin.throwables.MixinApplyError: Mixin [betamod.mixins.json:M from mod betamod] from phase [DEFAULT] in config [betamod.mixins.json] FAILED during APPLY',
    `Caused by: ${INJECT}Callback method onTick in betamod.mixins.json:M from mod betamod failed injection check`));
  assert.equal(r.kind, 'mod_load_mixin');
  only(r, 'betamod', 'alphamod');
});

test('R3-m4: a mixin config is not said to be of the mod of a frame', () => {
  const r = report(L('java.lang.RuntimeException: o', mc('A'), 'Caused by: org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config alphamod.mixins.json', GAMMA));
  assert.equal(r.kind, 'mod_load_mixin');
  assert.equal(r.suspect, 'alphamod');
  assert.ok(r.plain.includes('alphamod') && !r.plain.includes('gammamod'), r.plain);
  const unknown = report(L('java.lang.RuntimeException: o', mc('A'), 'Caused by: org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config other.mixins.json', GAMMA));
  assert.ok(!unknown.plain.includes('gammamod'), unknown.plain);
});

test('a mixin that a frame lists is no cause', () => {
  const listed = '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.A.tick(A.java:1) ~[server.jar%1!/:?] {re:mixin,re:classloading,pl:mixin:APP:alphamod.mixins.json:M,pl:mixin:A}';
  none(log(FATAL, NPE, listed, STOP), 'alphamod');
  only(log(FATAL, NPE, listed, GAMMA, STOP), 'gammamod', 'alphamod');
});

test('a mod is not blamed for a caller that is above it in the text', () => {
  const r = report(L('java.lang.RuntimeException: o', xf('alphamod', 'com.ex.alphamod.ThingProvider'), BETA,
    'Caused by: java.lang.IllegalStateException: Config is not ready', GAMMA));
  only(r, 'gammamod', 'alphamod', 'betamod');
});

test('the name of a thing is no mod', () => {
  none(whole(`${HEADER}Ticking alphamod:thing\n\n${L(NPE, mc('A'))}${TAIL}`));
  only(whole(`${HEADER}Ticking alphamod:thing\n\n${L(NPE, GAMMA)}${TAIL}`), 'gammamod');
});

// Round 5, R4-1. The loader lists alphamod; the mixin of betamod failed.
const APPLY = 'org.spongepowered.asm.mixin.throwables.MixinApplyError: Mixin [betamod.mixins.json:M from mod betamod] from phase [DEFAULT] in config [betamod.mixins.json] FAILED during APPLY';
const INJECTION = `${INJECT}Callback method onTick in betamod.mixins.json:M from mod betamod failed injection check`;
const MLE = ['net.neoforged.fml.ModLoadingException: Loading errors encountered:', '\t- Alpha (alphamod) has failed to load correctly'];
const TRANSFORM = 'java.lang.RuntimeException: Mixin transformation of net.minecraft.A failed';
const LOADER = '\tat MC-BOOTSTRAP/fml_loader@4.0.1/net.neoforged.fml.ModLoader.waitForTask(A.java:1)';
const HUNG = [`\tSuppressed: ${TRANSFORM}`, `\t${ALPHA}`, `\tCaused by: ${APPLY}`, `\tCaused by: ${INJECTION}`];

function plainLoad(r) {
  only(r, 'alphamod', 'betamod');
  assert.equal(r.kind, 'mod_load_failed');
  assert.match(r.plain, /^alphamod failed to load/);
  assert.ok(r.hints.length > 0, r.said);
}

function mixinOf(r) {
  only(r, 'betamod');
  assert.equal(r.kind, 'mod_load_mixin');
  assert.match(r.plain, /betamod/);
  assert.ok(r.hints.join(' ').includes('betamod'), r.said);
}

test('R4-1: a dropped mixin answer does not win the kind', () => {
  plainLoad(log(FATAL, ...MLE, `\t§7${TRANSFORM}`, LOADER, ...HUNG, STOP));
  plainLoad(log(FATAL, ...MLE, LOADER, ...HUNG, STOP));
  plainLoad(log(FATAL, ...MLE, LOADER, `Caused by: ${TRANSFORM}`, ALPHA, `Caused by: ${APPLY}`, `Caused by: ${INJECTION}`, LOADER, STOP));
  // Another entry, two owners, and a bullet inside a suppressed block.
  plainLoad(log(FATAL, ...MLE, LOADER, `[30Nov2026 10:00:05.000] [main/ERROR] [mixin/]: ${INJECTION}`, STOP));
  const two = log(FATAL, ...MLE, `\t§7${INJECT}x in betamod.mixins.json:M from mod betamod and gammamod.mixins.json:N from mod gammamod`, LOADER, STOP);
  plainLoad(two);
  assert.ok(!two.said.includes('gammamod'), two.said);
  // A report: an NPE of gammamod below a mixin error of betamod is a crash of gammamod, with its steps.
  const r = report(L('java.lang.RuntimeException: o', mc('A'), `Caused by: ${INJECTION}`, mc('B'), `Caused by: ${NPE}`, GAMMA));
  only(r, 'gammamod', 'betamod');
  assert.equal(r.kind, 'mod_runtime');
  assert.ok(r.hints.length > 0, r.said);
  const s = report(L('java.lang.RuntimeException: o', mc('A'), 'Caused by: org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config alphamod.mixins.json', mc('B'), `Caused by: ${NPE}`, GAMMA));
  only(s, 'gammamod', 'alphamod');
  assert.ok(s.kind === 'mod_runtime' && s.hints.length > 0, s.said);
});

test('R4-1: the exception the loader reports for the bullet names the mod of the mixin', () => {
  mixinOf(log(FATAL, ...MLE, `\t§7${INJECTION}`, LOADER, STOP));
  mixinOf(log(FATAL, MLE[0], `${MLE[1]}: ${INJECTION}`, LOADER, STOP));
  mixinOf(whole(loadReport({ alphamod: INJECTION })));
  // The loader's own mod stays when the mixin is its own.
  only(log(FATAL, ...MLE, `\t§7${INJECT}x in alphamod.mixins.json:M from mod alphamod`, LOADER, STOP), 'alphamod', 'betamod');
});

test('a missing method is not pinned on a mod that shares a parent package', () => {
  none(report(L("java.lang.AbstractMethodError: Receiver class com.ex.sub.Impl does not define or inherit an implementation of the resolved method 'void run()' of interface net.api.Api.",
    mc('A'), xf('alphamod', 'com.ex.Core'))), 'alphamod');
});

test('a word inside a name is not a stalled map mod', () => {
  const hang = 'java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)';
  const r = whole(`${HEADER}Watching Server\n\n${L(hang, mc('A'), '\tat com.ex.chunkyborder.B.run(A.java:1)')}${TAIL}`);
  assert.equal(r.stall, null, r.said);
  const real = whole(`${HEADER}Watching Server\n\n${L(hang, mc('A'), xf('chunky', 'org.popcraft.chunky.T'))}${TAIL}`);
  assert.equal(real.stall, 'chunky', real.said);
});

test('a later line of the log is not the mixin that failed', () => {
  const warn = '[30Nov2026 10:00:05.000] [main/WARN] [mixin/]: Critical injection failure: x in betamod.mixins.json:M from mod betamod';
  only(log(FATAL, NPE, GAMMA, warn, STOP), 'gammamod', 'betamod');
  none(log(FATAL, NPE, mc('A'), warn, 'x in betamod.mixins.json:M from mod betamod', STOP), 'betamod');
  // An error line of another mod after the failure of the first.
  only(log(FATAL, NPE, GAMMA, warn.replace('WARN', 'ERROR'), STOP), 'gammamod', 'betamod');
  // Near miss: Mixin threw.
  only(log(FATAL, 'java.lang.RuntimeException: o', ALPHA, `Caused by: ${INJECT}x in betamod.mixins.json:M from mod betamod`, STOP), 'betamod', 'alphamod');
});
