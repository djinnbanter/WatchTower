import { test } from 'node:test';
import assert from 'node:assert/strict';
import { runAnalysis } from './run.js';
import { narrateCrash } from './crashNarrator.js';
import { classifyMixinInjection, classifyMissingDependency } from './crashClassifier.js';
import { makeCrashDecider } from './crashKindRules.js';
import { parseCrashReport } from './crashScanner.js';
import { installHintText } from './hintText.js';
import { useFatalLines } from './logFatalCrash.js';
import { useNamespaces } from './modResolver.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 10 round 2, twin of Ll4Task10Round2Test.java: the inputs of the review, read on the final row. Names are made up.
const BOOK = await loadBuiltinBundle();
useNamespaces(BOOK.lists);
useFatalLines(BOOK.lists);
installHintText(BOOK.text);

const FATAL = '[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed';
const STOP = '[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server';
const HEAD = '---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: Exception in server tick loop\n\n';

async function final(bundle) {
  const r = await runAnalysis({ logs: [], crashes: [], mods: [], priorFacts: null, ...bundle }, { loader: 'neoforge', lookbackHours: 1e7 });
  const rows = r.facts.optional.crash_summaries || [];
  assert.equal(rows.length, 1);
  return rows[0];
}
const log = (...lines) => final({ logs: [{ name: 'latest.log', content: lines.join('\n'), mtime: 1796032800 }] });
const modList = (ids) => ['[30Nov2026 10:00:00.000] [main/INFO] [FabricLoader/]: Loading 3 mods:', ...ids.map((id) => `\t- ${id} 1.0.0`)];
const list = (ids, ...lines) => log(...modList(ids), ...lines);

/** The final row of a report on a server with the given mods, decided by the kind rules and told by the narrator. */
function report(body, ids = []) {
  const row = parseCrashReport(HEAD + body, 'crash-x.txt', '2026-11-30T10:00:00.000Z', undefined, new Set(ids));
  const mods = ids.map((id) => ({ id }));
  const decide = makeCrashDecider({ bundle: BOOK, staging: { optional: { mods } } });
  const d = decide(row, HEAD + body);
  const n = narrateCrash(row, d.classification, BOOK.text, mods, false);
  return { row, rule: d.ruleId, c: d.classification, primary: d.classification.primary_mod_id ?? null, suspect: d.classification.suspect_mod_id ?? null, plain: n.plain_english, hints: n.fix_hints };
}

const bullet = (name, id) => `\t- ${name} (${id}) has failed to load correctly`;
const xf = (id, cls, method = 'run') => `\tat TRANSFORMER/${id}@1.0/${cls}.${method}(A.java:1)`;
const mc = (cls, method = 'tick') => `\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.${cls}.${method}(A.java:1)`;
const npe = 'java.lang.NullPointerException: x';
const L = (...lines) => lines.join('\n') + '\n';
const says = (row, id) => new RegExp(`\\b${id}\\b`).test([row.plain_english ?? row.plain, ...(row.fix_hints ?? row.hints ?? [])].join(' '));

// B1: the final row keeps the decision of the log reader

test('B1 L1: two failed mods name none in the final row and both are listed', async () => {
  const row = await log(FATAL, bullet('A', 'alphamod'), xf('alphamod', 'com.ex.alphamod.A'), bullet('B', 'betamod'), xf('betamod', 'com.ex.betamod.B'), STOP);
  assert.ok(!row.primary_mod_id && !row.suspect_mod_id, JSON.stringify([row.primary_mod_id, row.suspect_mod_id]));
  assert.equal(row.plain_english, '2 mods failed to load: alphamod, betamod.');
  assert.match(row.fix_hints[0], /^Back up the server first\./);
});

test('B1 L2: a library frame alone names none in the final row', async () => {
  const row = await log(FATAL, npe, xf('sodium', 'net.caffeinemc.A'), STOP);
  assert.ok(!row.primary_mod_id && !row.suspect_mod_id);
  assert.ok(!says(row, 'sodium'), row.plain_english);
});

test('B1 near miss: one failed mod is named in the final row', async () => {
  assert.equal((await log(FATAL, bullet('A', 'alphamod'), STOP)).primary_mod_id, 'alphamod');
  assert.equal((await log(FATAL, npe, xf('alphamod', 'com.ex.alphamod.A'), STOP)).primary_mod_id, 'alphamod');
});

// B2: only the fatal entries are read

test('B2 L3: the next log entry never names a mod', async () => {
  const row = await log(FATAL, '[30Nov2026 10:00:03.000] [Server thread/WARN] [betamod/]: Could not read skin cache', 'java.io.IOException: x', xf('betamod', 'com.ex.betamod.Skin'), STOP);
  assert.ok(!row.primary_mod_id && !row.suspect_mod_id);
  assert.ok(!says(row, 'betamod'), row.plain_english);
});

test('B2: a bullet in an INFO or WARN entry is not read', async () => {
  for (const level of ['INFO', 'WARN']) {
    const row = await log(FATAL, `[30Nov2026 10:00:03.000] [main/${level}] [x/]: note`, '[30Nov2026 10:00:04.000] [main/WARN] [x/]: - B (betamod) has failed to load correctly', STOP);
    assert.ok(!row.primary_mod_id, level);
  }
});

test('B2 near miss: a later fatal entry and a report printed under INFO still name the mod', async () => {
  const again = '[30Nov2026 10:00:03.000] [main/FATAL] [x/]: Failed to start';
  assert.equal((await log(FATAL, again, npe, xf('alphamod', 'com.ex.alphamod.A'), STOP)).primary_mod_id, 'alphamod');
  const printed = '[30Nov2026 10:00:03.000] [main/INFO] [STDOUT/]: ---- Minecraft Crash Report ----';
  assert.equal((await log(FATAL, printed, 'Description: Mod loading failures have occurred', npe, xf('alphamod', 'com.ex.alphamod.A'), STOP)).primary_mod_id, 'alphamod');
});

test('B2: suppressed stacks name a mod only when it is the only one', async () => {
  const hung = (...ids) => [FATAL, 'java.util.concurrent.CompletionException: x', '\tat java.base/java.util.concurrent.A.run(A.java:1)', ...ids.flatMap((id) => ['\tSuppressed: ' + npe, `\t\tat TRANSFORMER/${id}@1.0/com.ex.${id}.A.run(A.java:1)`]), STOP];
  assert.equal((await log(...hung('alphamod', 'alphamod'))).primary_mod_id, 'alphamod');
  assert.ok(!(await log(...hung('alphamod', 'betamod'))).primary_mod_id);
});

// B3: a thread dump in the log

const dump = (server, other) => ['[30Nov2026 10:00:02.000] [Server Watchdog/FATAL] [x/]: A single server tick took 60.00 seconds (should be max 0.05)',
  '[30Nov2026 10:00:02.100] [Server Watchdog/FATAL] [x/]: Considering it to be crashed, server will forcibly shutdown.',
  '"Server thread" prio=8 Id=1 RUNNABLE', server, '"Worker-1" daemon prio=5 Id=40 WAITING', other, STOP];

test('B3 L6: a mod seen only on another thread is not named', async () => {
  const row = await log(...dump(mc('world.level.Level'), xf('betamod', 'com.ex.betamod.Worker')));
  assert.ok(!row.primary_mod_id && !row.suspect_mod_id);
  assert.ok(!says(row, 'betamod'), row.plain_english);
});

test('B3: a handler name on another thread or on the watchdog stack is not a name', async () => {
  const handler = mc('world.level.Level', 'handler$abc000$betamod$x');
  assert.ok(!(await log(...dump(mc('world.level.Level'), handler))).primary_mod_id);
  assert.ok(!(await log(...dump(handler, mc('A')))).primary_mod_id);
});

test('B3 near miss: a mod frame on the Server thread is named', async () => {
  const row = await log(...dump(xf('alphamod', 'com.ex.alphamod.Tick'), xf('betamod', 'com.ex.betamod.Worker')));
  assert.equal(row.primary_mod_id, 'alphamod');
});

// B4 and B5: who a mixin text names

const CTX = { mixinIndex: { resolve: () => null } };
const mixin = (text, ids, primary = null) => classifyMixinInjection(text, CTX, ids ? new Set(ids) : new Set(), primary);
const ownerOf = (text, ids) => mixin(text, ids).details.mixin_owner ?? null;
const INJECT = 'org.spongepowered.asm.mixin.injection.throwables.InjectionError: Critical injection failure: ';

test('B4 M1: the sentence names the owner the text gives, not the mod of an outer frame', () => {
  const r = report(L('java.lang.RuntimeException: wrap', xf('alphamod', 'com.ex.alphamod.Init'),
    `Caused by: ${INJECT}Callback method onTick in betamod.mixins.json:LevelMixin from mod betamod failed injection check`,
    '\tat org.spongepowered.asm.mixin.injection.struct.InjectionInfo.postInject(A.java:1)'), ['alphamod', 'betamod']);
  assert.equal(r.rule, 'crash.mod.mixin-injection-failed');
  assert.equal(r.suspect, 'betamod');
  // Mixin threw it, so the row and the sentence name one mod (round 4).
  assert.equal(r.primary, 'betamod');
  assert.match(r.plain, /^Mixin from mod betamod could not attach/);
  assert.ok(!says(r, 'alphamod'), r.plain);
  assert.match(r.hints[0], /^Back up the server first\./);
});

test('B4: with no owner in the text the words are generic', () => {
  const r = report(L('java.lang.RuntimeException: wrap', xf('alphamod', 'com.ex.alphamod.Init'), `Caused by: ${INJECT}something`), ['alphamod', 'betamod']);
  assert.match(r.plain, /^A mixin could not attach/);
  assert.ok(!says(r, 'alphamod'), r.plain);
});

test('B5: the Sponge arrow and a full stop are not part of the id', () => {
  for (const ids of [null, ['betamod', 'alphamod']]) {
    assert.equal(ownerOf('Critical injection failure in betamod.mixins.json:LevelMixin from mod betamod->@Inject::onTick(V) bad', ids), 'betamod');
    assert.equal(ownerOf('Critical injection failure in betamod.mixins.json:LevelMixin from mod betamod.', ids), 'betamod');
    assert.equal(ownerOf('Critical injection failure in beta-mod.mixins.json:LevelMixin from mod beta-mod failed', ids ? ['beta-mod'] : null), 'beta-mod');
  }
});

test('B5: a word after "from mod" that no config stands before is not an id', () => {
  for (const ids of [null, ['the', 'alphamod']]) {
    assert.equal(ownerOf('Critical injection failure while loading a class from mod the server has', ids), null);
  }
});

test('B5: a wrapper or the loader is never the owner', () => {
  for (const id of ['connector', 'architectury', 'neoforge', 'mixinextras']) {
    for (const ids of [null, [id]]) assert.equal(ownerOf(`Critical injection failure in ${id}.mixins.json:LevelMixin from mod ${id} failed`, ids), null, id);
    assert.equal(ownerOf(`Mixin application of x.mixins.json:M from Some Name (${id}) has failed`, [id]), null, id);
  }
});

test('B5: a config that is only mentioned names none', () => {
  assert.equal(ownerOf('Critical injection failure: com.x.LevelMixin. Loaded configs alphamod.mixins.json', ['alphamod']), null);
  assert.equal(ownerOf('Critical injection failure in lib.alphamod.mixins.json:LevelMixin', ['alphamod']), null);
  assert.equal(ownerOf('Critical injection failure in alphamod.mixins.json:LevelMixin', ['alphamod']), 'alphamod');
});

test('B5: the mixin list of a frame names none', () => {
  assert.equal(ownerOf('Critical injection failure\n\tat net.minecraft.A.b(A.java:1) {re:mixin,pl:mixin:APP:alphamod.mixins.json:LevelMixin from mod alphamod,pl:mixin:A}', ['alphamod']), null);
});

test('B5: half an id of a cut line is not taken', () => {
  assert.equal(ownerOf('Critical injection failure in betamod.mixins.json:LevelMixin from mod beta', null), null);
  assert.equal(ownerOf('Critical injection failure in alphamod-common.mixins.json:LevelMixin from mod alphamod ', null), 'alphamod');
});

test('B5: a fatal log line keeps the id and drops the arrow', async () => {
  const line = (t) => `[30Nov2026 10:00:02.000] [main/ERROR] [mixin/]: Mixin apply failed ${t}`;
  assert.equal((await log(line('betamod.mixins.json:LevelMixin from mod betamod->@Inject::x'), STOP)).primary_mod_id, 'betamod');
  assert.ok(!(await log(line('while reading a class from mod the server has'), STOP)).primary_mod_id);
  assert.ok(!(await log(line('connector.mixins.json:LevelMixin from mod connector -> x'), STOP)).primary_mod_id);
});

// B6: which handler name proves a mod

const H = (injector, id, n = 'a') => mc('world.level.Level', `${injector}$abc000$${id}$${n}`);
const handlerRow = (ids, ...lines) => report(L(npe, ...lines), ids);

test('B6 H1, H2: a redirect or a wrap below the top names none', () => {
  for (const [inj, id] of [['redirect', 'lithium'], ['wrapOperation', 'modernfix'], ['redirect', 'alphamod'], ['wrapOperation', 'alphamod'], ['wrapMethod', 'alphamod'], ['wrapWithCondition', 'alphamod']]) {
    const r = handlerRow([id], mc('A'), mc('B'), H(inj, id));
    assert.equal(r.primary, null, inj + id);
    assert.ok(!says(r, id), r.plain);
  }
});

test('B6 H3: the loader parts, optimisers, libraries and wrappers are never named by a handler', () => {
  for (const id of ['fabric', 'fabric_events_interaction_v0', 'mixinextras', 'lithium', 'modernfix', 'c2me_base', 'architectury', 'minecraft', 'balm']) {
    for (const ids of [[], [id]]) assert.equal(handlerRow(ids, H('handler', id)).primary, null, id);
  }
});

test('B6 H6, M6: a disk, network or memory error is not pinned on a handler', () => {
  for (const head of ['java.io.IOException: disk full', 'java.nio.file.FileSystemException: x: No space left on device', 'java.net.BindException: in use', 'java.lang.OutOfMemoryError: Java heap space']) {
    assert.equal(report(L(head, H('handler', 'alphamod')), ['alphamod']).primary, null, head);
    assert.equal(report(L(npe, mc('A'), `Caused by: ${head}`, H('handler', 'alphamod')), ['alphamod']).primary, null, head);
  }
});

test('B6: only the innermost exception is read, not a later section', () => {
  assert.equal(report(L(npe, mc('A'), '', 'A detailed walkthrough of the error, its code path and all known details is as follows:', '', '-- Head --', 'Stacktrace:', H('handler', 'alphamod')), ['alphamod']).primary, null);
  assert.equal(report(L('java.lang.RuntimeException: wrap', H('handler', 'alphamod'), 'Caused by: ' + npe, mc('A')), ['alphamod']).primary, null);
});

test('B6: code that is neither the JDK nor the game above the handler names none', () => {
  assert.equal(handlerRow(['alphamod'], '\tat com.other.lib.Thing.run(A.java:1)', H('handler', 'alphamod')).primary, null);
  assert.equal(handlerRow(['alphamod'], mc('A'), mc('B'), mc('C'), mc('D'), mc('E'), H('handler', 'alphamod')).primary, null);
  assert.equal(handlerRow(['alphamod'], mc('A', 'othermod$merged'), H('handler', 'alphamod')).primary, null);
});

test('B6 near miss: the handler that threw is named', () => {
  assert.equal(handlerRow(['alphamod'], H('handler', 'alphamod')).primary, 'alphamod');
  assert.equal(handlerRow([], H('handler', 'alphamod')).primary, 'alphamod');
  assert.equal(handlerRow(['alphamod'], '\tat java.base/java.util.Objects.requireNonNull(A.java:1)', mc('A'), mc('B', 'lambda$x$0'), H('handler', 'alphamod')).primary, 'alphamod');
  assert.equal(handlerRow(['alphamod'], H('wrapMethod', 'alphamod')).primary, 'alphamod');
  assert.equal(handlerRow(['alphamod'], H('redirect', 'alphamod')).primary, 'alphamod');
});

test('I4 A12: a handler id that is not installed is not named', async () => {
  const text = HEAD + L(npe, H('handler', 'notmod'));
  const row = await final({ logs: [{ name: 'latest.log', content: modList(['alphamod']).join('\n') + '\n', mtime: 1796032800 }], crashes: [{ name: 'crash-2026-11-30_10.00.00-server.txt', content: text, mtime: 1796032800 }] });
  assert.ok(!row.primary_mod_id && !row.suspect_mod_id);
  const good = await final({ logs: [{ name: 'latest.log', content: modList(['notmod']).join('\n') + '\n', mtime: 1796032800 }], crashes: [{ name: 'crash-2026-11-30_10.00.00-server.txt', content: text, mtime: 1796032800 }] });
  assert.equal(good.primary_mod_id, 'notmod');
});

// B7: who calls what

const NSME = "java.lang.NoSuchMethodError: 'void com.ex.libmod.api.Thing.run(int)'";
const LIB = xf('libmod', 'com.ex.libmod.api.Other');
const ALPHA = xf('alphamod', 'org.alpha.mod.Widget');
const hasApi = (r) => r.c.details?.api_called != null || r.c.details?.api_lacks != null;

test('B7 near miss: the frame that made the call is the caller, and the class is in a package of the other mod', () => {
  const r = report(L(NSME, ALPHA, LIB), ['alphamod', 'libmod']);
  assert.deepEqual([r.primary, r.suspect, r.c.details.api_caller, r.c.details.api_called], ['alphamod', 'alphamod', 'alphamod', 'libmod']);
  assert.match(r.plain, /alphamod calls code that the installed libmod does not have/);
  assert.match(r.hints[0], /^Back up the server first\./);
});

test('B7 A1: a handler at the top made the call', () => {
  const r = report(L(NSME, mc('Level', 'handler$abc000$hookmod$onTick'), ALPHA, LIB), ['alphamod', 'libmod', 'hookmod']);
  assert.deepEqual([r.primary, r.c.details.api_caller, r.c.details.api_called], ['hookmod', 'hookmod', 'libmod']);
  assert.ok(!says(r, 'alphamod'), r.plain);
});

test('B7 A2: a wrapper or the game at the top leaves the caller unknown', () => {
  for (const top of [xf('architectury', 'dev.arch.Hook'), mc('Level'), mc('Level', 'handler$abc000$notmod$x')]) {
    const r = report(L(NSME, top, ALPHA, LIB), ['alphamod', 'libmod']);
    assert.equal(hasApi(r), false);
    assert.equal(r.primary, null);
    assert.ok(!says(r, 'alphamod'), r.plain);
  }
});

test('B7 A3: the innermost exception decides the caller', () => {
  const r = report(L('java.lang.RuntimeException: wrap', ALPHA, `Caused by: ${NSME}`, xf('gammamod', 'net.gamma.Caller'), LIB), ['alphamod', 'gammamod', 'libmod']);
  assert.deepEqual([r.primary, r.c.details.api_caller, r.c.details.api_called], ['gammamod', 'gammamod', 'libmod']);
  assert.ok(!says(r, 'alphamod'), r.plain);
});

const AME = "java.lang.AbstractMethodError: Receiver class com.im.implmod.Impl does not define or inherit an implementation of the resolved method 'abstract void run()' of interface com.ex.libmod.api.Thing.";

test('B7 A4: an abstract method error blames the class that lacks the method, when its mod is proven', () => {
  const r = report(L(AME, ALPHA, xf('implmod', 'com.im.implmod.Start'), LIB), ['alphamod', 'implmod', 'libmod']);
  assert.deepEqual([r.primary, r.suspect, r.c.details.api_lacks, r.c.details.api_expects], ['implmod', 'implmod', 'implmod', 'libmod']);
  assert.match(r.plain, /^implmod does not have a method that the installed libmod asks it for\./);
  assert.ok(!says(r, 'alphamod'), r.plain);
});

test('B7 A4: an unproven receiver names no mod', () => {
  const r = report(L(AME, ALPHA, LIB), ['alphamod', 'implmod', 'libmod']);
  assert.equal(r.primary, null);
  assert.equal(hasApi(r), false);
  assert.ok(!says(r, 'alphamod') && !says(r, 'implmod') && !says(r, 'libmod'), r.plain);
});

test('B7 A5: a word of a package is not an owner', () => {
  for (const [cls, ids] of [['net.somevendor.unlisted.create.Bridge', ['alphamod', 'create']], ['com.vendor.mymod.api.Thing', ['alphamod', 'api']], ['org.alpha.curios.Helper', ['alphamod', 'curios']]]) {
    const r = report(L(`java.lang.NoSuchMethodError: 'void ${cls}.run(int)'`, ALPHA), ids);
    assert.equal(hasApi(r), false, cls);
    assert.equal(r.primary, 'alphamod');
  }
});

test('B7: the caller\'s own first two package words make no claim', () => {
  const r = report(L("java.lang.NoSuchMethodError: 'void org.alpha.addon.Helper.run(int)'", ALPHA, xf('addonmod', 'org.alpha.addon.Start')), ['alphamod', 'addonmod']);
  assert.equal(hasApi(r), false);
});

test('B7 A11: with a Mod File line the suspect is the caller the text names', () => {
  const r = report(L(NSME, ALPHA, LIB, '', '-- Mod --', 'Mod File: betamod.jar'), ['alphamod', 'betamod', 'libmod']);
  assert.deepEqual([r.primary, r.suspect], ['alphamod', 'alphamod']);
});

test('B7: an endless class name is read in time', () => {
  for (const head of ['java.lang.NoSuchMethodError: ' + 'a.'.repeat(50000), 'java.lang.AbstractMethodError: Receiver class ' + 'a.'.repeat(50000) + ' of interface ' + 'b.'.repeat(50000)]) {
    const t = Date.now();
    const row = parseCrashReport(HEAD + L(head, ALPHA), 'c.txt', null);
    assert.ok(Date.now() - t < 200, String(Date.now() - t));
    assert.equal(row.link_error?.target, undefined);
  }
});

// I1: thrown inside a library

const FABRIC = '\tat TRANSFORMER/fabric_events_interaction_v0@1.0/net.fabricmc.fabric.api.event.A.run(A.java:1)';

test('I1: only the first frame says the error was thrown inside a library', () => {
  for (const body of [L(npe, mc('A'), mc('B'), mc('C'), FABRIC), L(npe, '\tat com.vendorx.somemod.Widget.tick(A.java:1)', FABRIC), L(npe, mc('A'), '', '-- Entity being ticked --', 'Stacktrace:', FABRIC)]) {
    assert.doesNotMatch(report(body).plain, /thrown inside/);
  }
  assert.match(report(L(npe, FABRIC, mc('A'))).plain, /thrown inside fabric_events_interaction_v0, caller not known/);
});

// I2: library frames and cause blocks in a log

test('I2 L5: a well-known library above the mod does not name the library', async () => {
  for (const id of ['geckolib', 'mixinextras', 'forgeconfigapiport', 'kotlinforforge', 'balm', 'cloth_config']) {
    assert.equal((await log(FATAL, npe, xf(id, 'com.lib.Core'), xf('alphamod', 'com.ex.alphamod.A'), STOP)).primary_mod_id, 'alphamod', id);
    assert.ok(!(await log(FATAL, npe, xf(id, 'com.lib.Core'), STOP)).primary_mod_id, id);
  }
});

test('I2: two mods in the same block keep sole proven thrownOwner', async () => {
  const row = await log(FATAL, npe, xf('alphamod', 'com.ex.alphamod.A'), xf('betamod', 'com.ex.betamod.B'), STOP);
  assert.equal(row.primary_mod_id, 'alphamod');
});

test('I2 L4: the last cause block comes first', async () => {
  const row = await log(FATAL, 'java.lang.RuntimeException: wrap', xf('alphamod', 'com.ex.alphamod.A'), 'Caused by: ' + npe, xf('betamod', 'com.ex.betamod.B'), STOP);
  assert.equal(row.primary_mod_id, 'betamod');
  const outer = await log(FATAL, 'java.lang.RuntimeException: wrap', xf('alphamod', 'com.ex.alphamod.A'), 'Caused by: ' + npe, mc('A'), STOP);
  assert.equal(outer.primary_mod_id, 'alphamod');
});

// I3: the Kotlin rule says one thing

const KLL = '\tat thedarkcolour.kotlinforforge.neoforge.KotlinLanguageLoader.loadMod(A.java:20)';

test('I3 K0: a missing base Kotlin class tells one story', async () => {
  const row = await final({ crashes: [{ name: 'crash-2026-11-30_10.00.00-server.txt', content: HEAD + L('java.lang.NoClassDefFoundError: kotlin/jvm/internal/Intrinsics', KLL), mtime: 1796032800 }] });
  assert.equal(row.rule_id, 'crash.mod.kotlin-missing-library');
  assert.equal(row.primary_mod_id, 'kotlinforforge');
  assert.equal(row.plain_english, 'Kotlin for Forge started but could not find its own Kotlin library.');
  assert.deepEqual(row.fix_hints, ['Back up the server first.', 'Reinstall the full Kotlin for Forge jar in `mods/`.']);
});

test('I3 K1: a class of a newer Kotlin is the fault of the mod that wants it', () => {
  const r = report(L('java.lang.NoClassDefFoundError: kotlin/uuid/Uuid', xf('alphamod', 'com.ex.alphamod.A'), KLL), ['alphamod', 'kotlinforforge']);
  assert.notEqual(r.rule, 'crash.mod.kotlin-missing-library');
  assert.equal(r.primary, 'alphamod');
  const unit = report(L('java.lang.NoClassDefFoundError: kotlin/Unit', KLL), ['kotlinforforge']);
  assert.equal(unit.rule, 'crash.mod.kotlin-missing-library');
});

// I5: time

test('I5: a frame line of 100,000 letters is read in time', () => {
  for (const line of ['\tat ' + 'a'.repeat(100000) + '(A.java:1)', '\tat net.minecraft.A.' + 'a$abc000$'.repeat(11000) + '(A.java:1)', '\tat ' + 'a.'.repeat(50000) + 'b(A.java:1)', 'x.'.repeat(50000), 'Critical injection failure ' + ' from mod '.repeat(10000), 'Critical injection failure ' + 'a.json:'.repeat(14000), 'Mixin application of ' + 'x'.repeat(100000)]) {
    const t = Date.now();
    parseCrashReport(HEAD + L(npe, line), 'c.txt', null);
    classifyMixinInjection('Critical injection failure ' + line, CTX, new Set(['alphamod']), null);
    assert.ok(Date.now() - t < 200, `${line.slice(0, 30)} ${Date.now() - t}`);
  }
});

// I6: a bullet id must be a mod of this server

test('I6 L8: a bullet id that is not installed is not taken', async () => {
  const the = '\t- Something in (the) has failed to load correctly';
  assert.ok(!(await list(['alphamod'], FATAL, the, STOP)).primary_mod_id);
  assert.equal((await list(['alphamod'], FATAL, the, bullet('A', 'alphamod'), STOP)).primary_mod_id, 'alphamod');
  assert.equal((await list(['alphamod'], FATAL, bullet('B', 'betamod'), xf('betamod', 'com.ex.betamod.B'), STOP)).primary_mod_id, 'betamod');
});

// The nine rows

test('a dispatch bullet names the failing mod, in a log and in a report', async () => {
  const b = '\t- Alpha Mod (alphamod) encountered an error while dispatching the net.neoforged.neoforge.registries.RegisterEvent event';
  assert.equal((await log(FATAL, b, xf('callermod', 'com.ex.caller.A'), STOP)).primary_mod_id, 'alphamod');
  const head = 'net.neoforged.fml.ModLoadingException: Loading errors encountered:';
  assert.equal(report(L(head, b, xf('callermod', 'com.ex.caller.A')), ['alphamod', 'callermod']).primary, 'alphamod');
  const two = report(L(head, b, b.replace('Alpha Mod (alphamod)', 'Beta Mod (betamod)'), xf('callermod', 'com.ex.caller.A')), ['alphamod', 'betamod', 'callermod']);
  assert.equal(two.primary, null);
  assert.equal(two.plain, '2 mods failed to load: alphamod, betamod.');
});

test('a report names the first mod of the deepest cause block', () => {
  const r = report(L('java.lang.ExceptionInInitializerError: null', xf('callermod', 'com.ex.caller.A'), 'Caused by: java.lang.RuntimeException: Attempted to load class x', mc('A'), xf('alphamod', 'com.ex.alphamod.A')), ['alphamod', 'callermod']);
  assert.equal(r.primary, 'alphamod');
});

const soe = (...frames) => report(L('java.lang.StackOverflowError: Exception in server tick loop', ...frames), ['alphamod', 'betamod', 'lithium']);

test('a stack overflow names a mod only when it owns the repeating part', () => {
  const a = xf('alphamod', 'com.ex.alphamod.A');
  const b = xf('betamod', 'com.ex.betamod.B');
  assert.equal(soe(a, mc('A'), a, mc('A'), b).primary, 'alphamod');
  assert.equal(soe(a, b, a, b, a, b).primary, null);
  assert.equal(soe(a, mc('A'), b).primary, null);
  // Nothing repeats, so nothing proves who called itself (LL4 task 10 round 3).
  assert.equal(soe(mc('A'), a).primary, null);
  assert.equal(soe(a, mc('Level', 'wrapOperation$abc000$betamod$x'), a, mc('Level', 'wrapOperation$abc000$betamod$x')).primary, null);
});

test('a class cast with two mods below the game names none', () => {
  const cast = 'java.lang.ClassCastException: class a.B cannot be cast to class c.D';
  const none = report(L(cast, mc('A'), xf('alphamod', 'com.ex.alphamod.A'), xf('betamod', 'com.ex.betamod.B')), ['alphamod', 'betamod']);
  assert.equal(none.primary, null);
  assert.ok(!says(none, 'alphamod') && !says(none, 'betamod'), none.plain);
  assert.equal(report(L(cast, xf('alphamod', 'com.ex.alphamod.A'), xf('betamod', 'com.ex.betamod.B')), ['alphamod', 'betamod']).primary, 'alphamod');
  assert.equal(report(L(cast, mc('A'), xf('alphamod', 'com.ex.alphamod.A')), ['alphamod']).primary, 'alphamod');
});

test('a frame library alone is can\'t tell on the report path', () => {
  assert.equal(report(L(npe, xf('c2me_base', 'com.ishland.c2me.base.A'))).primary, null);
  assert.equal(report(L(npe, xf('creativecore', 'team.creative.A'))).primary, 'creativecore');
});

test('a pregen mod needs a frame on the stalled stack', () => {
  const hang = 'java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)';
  const text = (frames) => '[30Nov2026 10:00:00.000] [DH/WARN] [x/]: note\njava.lang.IllegalStateException: y\n' + xf('distanthorizons', 'com.seibel.A') + '\n'
    + HEAD.replace('Exception in server tick loop', 'Watching Server') + L(hang, ...frames, '', '-- System Details --', 'Details:', xf('distanthorizons', 'com.seibel.A'));
  const decide = makeCrashDecider({ bundle: BOOK, staging: { optional: {} } });
  const run = (frames) => decide(parseCrashReport(text(frames), 'crash-x.txt', null), text(frames));
  const off = run([xf('alphamod', 'com.ex.alphamod.A')]);
  assert.deepEqual([off.ruleId, off.classification.primary_mod_id, off.classification.suspect_mod_id], ['crash.watchdog.fired', 'alphamod', 'alphamod']);
  assert.equal(run([xf('distanthorizons', 'com.seibel.A')]).ruleId, 'crash.watchdog.pregen');
});

// Minors

test('M4: a version range is not a minimum version', () => {
  installHintText(BOOK.text);
  for (const v of ['[2.0,3.0)', '(,3.0)']) assert.equal(classifyMissingDependency(`Mod alphamod requires libshared ${v} or above`, null), null, v);
  assert.equal(classifyMissingDependency('Mod alphamod requires libshared 2.0 or above', null).details.min_version, '2.0');
});

test('the load-mixin sentences hold no dash', () => {
  for (const [id, text] of Object.entries(BOOK.text)) if (id.startsWith('text.crash.narrator.mixin_load')) assert.doesNotMatch(text, /—/, id);
});
