import { test } from 'node:test';
import assert from 'node:assert/strict';
import { runAnalysis } from './run.js';
import { hasModFrame, classifyMissingDependency, classifyLanguageProviderMismatch } from './crashClassifier.js';
import { narrateCrash } from './crashNarrator.js';
import { useFatalLines, fatalCrashRow } from './logFatalCrash.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 9, twin of Ll4Task9LoaderTest.java and Ll4Task9CannotTellTest.java.
const HEAD = '---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: ';
const LAUNCHER = '\tat cpw.mods.modlauncher.Launcher.run(Launcher.java:108)\n\tat cpw.mods.bootstraplauncher.BootstrapLauncher.main(BootstrapLauncher.java:141)\n';

async function rowFor(body, mods = []) {
  const result = await runAnalysis(
    { logs: [], crashes: [{ name: 'crash-2026-11-30_10.00.00-server.txt', content: HEAD + body, mtime: 1796032800 }], mods, priorFacts: null },
    { loader: 'neoforge', lookbackHours: 1e7 },
  );
  return result.facts.optional.crash_summaries[0];
}

test('hasModFrame: a primary mod or a non-framework frame counts, launcher frames do not', () => {
  assert.equal(hasModFrame('\tat cpw.mods.modlauncher.Launcher.run(Launcher.java:1)', ''), false);
  assert.equal(hasModFrame('\tat com.examplevendor.examplemod.Widget.tick(Widget.java:41)', ''), true);
  assert.equal(hasModFrame('', 'examplemod'), true);
});

test('a real loader failure with no mod frame is a loader failure that does not guess a cause', async () => {
  const row = await rowFor(`Exception in thread "main"\n\ncpw.mods.modlauncher.api.IncompatibleEnvironmentException: Error loading transformer\n${LAUNCHER}`);
  assert.match(row.plain_english, /cannot tell the cause/);
  assert.doesNotMatch(row.plain_english, /corrupt mod jars/);
  const hints = row.fix_hints.join('\n');
  assert.match(hints, /lines just above the crash in latest\.log/);
  assert.match(hints, /Back up the server first\./);
});

test('Connection reset is never called a loader failure', async () => {
  const row = await rowFor(`Exception in server tick loop\n\njava.io.IOException: Connection reset by peer\n${LAUNCHER}`);
  assert.doesNotMatch(row.plain_english ?? '', /mod loader failed/);
});

test('two mods in one bullet list: none named, both listed', async () => {
  const row = await rowFor(
    'Mod loading error\n\nnet.neoforged.fml.ModLoadingException: Mod loading has failed\n\n'
    + '-- Mod loading issue --\nDetails:\n'
    + '\tFailure message: Mod alphamod requires libshared 2.0 or above\n'
    + '\t\tMod betamod requires libshared 2.0 or above\n'
    + '\tMod version: 1\n');
  assert.ok(!row.primary_mod_id, String(row.primary_mod_id));
  assert.ok(!row.suspect_mod_id, String(row.suspect_mod_id));
  assert.match(row.plain_english, /alphamod/);
  assert.match(row.plain_english, /betamod/);
});

// Round 2 (review of task 9): the real parsing path, shared dependencies, log-only lists, wording.
const FRAMES_LAUNCHER = LAUNCHER;
const NO_TARGET = 'cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target\n';

test('C1: a parsed report with an unknown mod frame is not a loader failure', async () => {
  const row = await rowFor(`Exception\n\n${NO_TARGET}\tat com.examplevendor.unknownx.Widget.tick(Widget.java:41)\n${FRAMES_LAUNCHER}`, [{ id: 'unknownx' }]);
  assert.ok(Array.isArray(row.stack_frames) && row.stack_frames.length > 0, JSON.stringify(row.stack_frames));
  assert.notEqual(row.category, 'loader');
});

test('C1: a parsed report with only launcher frames stays a loader failure', async () => {
  const row = await rowFor(`Exception\n\n${NO_TARGET}${FRAMES_LAUNCHER}`);
  assert.equal(row.category, 'loader');
});

test('a LAYER PLUGIN mod frame counts as a mod frame', async () => {
  const row = await rowFor(`Exception\n\n${NO_TARGET}\tat LAYER PLUGIN/unknownx@3.3.0/com.examplevendor.unknownx.Widget.tick(Widget.java:41)\n${FRAMES_LAUNCHER}`, [{ id: 'unknownx' }]);
  assert.notEqual(row.category, 'loader');
});

test('a truncated trace with a mod frame stays a mod crash, one of launcher frames keeps the loader answer', async () => {
  const mod = await rowFor(`Exception\n\n${NO_TARGET}\tat com.examplevendor.unknownx.Widget.tick(Widget.java:41)\n\t... 12 more\n`, [{ id: 'unknownx' }]);
  assert.notEqual(mod.category, 'loader');
  const launcher = await rowFor(`Exception\n\n${NO_TARGET}${FRAMES_LAUNCHER}\t... 12 more\n`);
  assert.equal(launcher.category, 'loader');
});

test('I4: a launcher class named inside an ordinary message is not a loader failure', async () => {
  const row = await rowFor(`Exception\n\njava.lang.LinkageError: loader constraint violation for cpw.mods.modlauncher.TransformingClassLoader\n\tat java.base/java.lang.Thread.run(Thread.java:1583)\n`);
  assert.notEqual(row.category, 'loader');
});

test('I4: a loader failure says starting only when the boot failed', async () => {
  const book = await loadBuiltinBundle();
  const crash = { exception: 'cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target' };
  const cls = { category: 'loader', failure_kind: 'loader', rule_id: 'crash.loader.failed' };
  const live = narrateCrash(crash, cls, book.text, [], false);
  assert.match(live.plain_english, /cannot tell the cause/);
  assert.doesNotMatch(live.plain_english, /was starting/);
  const booting = narrateCrash(crash, cls, book.text, [], true);
  assert.match(booting.plain_english, /was starting/);
});


// Round 3 (design of the coordinator): dependency failures are a list of pairs, never merged.
const hintsOf = (c) => (c.fix_hints || c.fixHints).join('\n');
const BACKUP = 'Back up the server first.';
const BOOT_START = '[30Nov2026 10:00:00.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21';
const BOOT_STOP = '[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server';

test('R3-A: the same dependency and version for two mods is one install step naming it', () => {
  const c = classifyMissingDependency('Mod alphamod requires libshared 2.0 or above\nMod betamod requires libshared 2.0 or above\n', null);
  assert.equal(c.details.dependency_pairs.length, 2);
  assert.equal(c.suspect_mod_id ?? null, null);
  assert.equal(c.primary_mod_id ?? null, null);
  const hints = c.fix_hints;
  assert.equal(hints[0], BACKUP);
  assert.equal(hints.filter((h) => /libshared/.test(h)).length, 1);
  assert.match(hints[1], /libshared to 2\.0 or newer/);
});

test('R3-A: one dependency at different versions keeps each requirer with its own version', () => {
  const c = classifyMissingDependency('Mod alphamod requires libshared 2.0 or above\nMod betamod requires libshared 3.0 or above\n', null);
  assert.match(hintsOf(c), /satisfies every mod listed \(alphamod: 2\.0, betamod: 3\.0\)/);
  assert.equal(c.fix_hints[0], BACKUP);
  assert.deepEqual(c.details.dependency_pairs.map((p) => p.version), ['2.0', '3.0']);
});

test('R3-A: different dependencies list every pair and each gets its own step', () => {
  const c = classifyMissingDependency('Mod alphamod requires libone 2.0 or above\nMod betamod requires libtwo 3.0 or above\n', 'alphamod');
  assert.equal(c.primary_mod_id ?? null, null);
  assert.equal(c.details.dependency_pairs.length, 2);
  const hints = c.fix_hints;
  assert.equal(hints[0], BACKUP);
  assert.ok(hints.some((h) => /libone to 2\.0/.test(h)));
  assert.ok(hints.some((h) => /libtwo to 3\.0/.test(h)));
});

test('R3-A: a client-only pair is removed, its normal neighbour is installed, never the other way round', () => {
  const text = 'Mod irisaddon requires sodium 0.6 or above\nMod betamod requires libtwo 3.0 or above\nother.jar is a Fabric mod and cannot be loaded\n';
  const c = classifyMissingDependency(text, null);
  const hints = c.fix_hints;
  assert.equal(hints[0], BACKUP);
  assert.ok(hints.some((h) => /irisaddon needs sodium, which is a client-only mod/.test(h)));
  assert.ok(hints.some((h) => /Install or update libtwo to 3\.0/.test(h)));
  assert.ok(!hints.some((h) => /Remove betamod/.test(h)));
  assert.ok(!hints.some((h) => /sodium to 0\.6/.test(h)));
  assert.ok(hints.some((h) => /other\.jar/.test(h)));
  assert.equal(c.details.client_only, undefined);
});

test('R3-A: two requirers of one client-only dependency get the many text with the backup line', () => {
  const c = classifyMissingDependency('Mod irisaddon requires sodium 0.6 or above\nMod sodiumextra requires sodium 0.6 or above\n', null);
  const many = c.fix_hints.find((h) => /irisaddon and sodiumextra need sodium/.test(h));
  assert.equal(many, "irisaddon and sodiumextra need sodium, which is a client-only mod. Remove those mods from the server's mods folder, then restart.");
  assert.equal(c.fix_hints[0], BACKUP);
});

test('R3-A: two client-only requirers of one normal dependency are each removed', () => {
  const c = classifyMissingDependency('Mod iris requires libshared 2.0 or above\nMod sodiumextra requires libshared 2.0 or above\nMod betamod requires libshared 2.0 or above\n', null);
  const hints = hintsOf(c);
  assert.match(hints, /iris is a client-only mod/);
  assert.match(hints, /sodiumextra is a client-only mod/);
  assert.match(hints, /Install or update libshared to 2\.0/);
});

test('R3-A: every step that installs or removes follows the backup line', () => {
  const c = classifyMissingDependency('Mod alphamod requires libone 2.0 or above\nMod irisaddon requires sodium 0.6 or above\n', null);
  const hints = c.fix_hints;
  const first = hints.findIndex((h) => /Install|Remove|Update/.test(h));
  assert.ok(first > 0);
  assert.equal(hints[0], BACKUP);
});

test('R3-B: a failed load with no parsed owner says one neutral sentence and guesses nothing', async () => {
  const row = await rowFor('Exception\n\nnet.neoforged.fml.ModLoadingException: loading stopped\n', [{ id: 'examplemod' }]);
  assert.equal(row.plain_english, 'A mod failed to load. WatchTower cannot tell which one, or why, from this log.');
  assert.doesNotMatch(row.plain_english, /often|version mismatch|missing dependency/i);
});

test('R3-B: a word in the log, a jar name or the installed list never names a mod', async () => {
  const row = await rowFor('Exception\n\nnet.neoforged.fml.ModLoadingException: Mod File thirdmod-1.0.jar needs language provider javafml:47 near examplemod\n', [{ id: 'examplemod' }]);
  assert.ok(!row.suspect_mod_id && !row.primary_mod_id, JSON.stringify([row.suspect_mod_id, row.primary_mod_id]));
  assert.match(row.plain_english, /cannot tell which one, or why/);
});

test('R3-B: the text files hold no guess about a cause', async () => {
  const book = await loadBuiltinBundle();
  for (const key of ['mod_load_dependency', 'mod_load_generic', 'mod_load_unnamed']) {
    const v = book.text['text.crash.narrator.' + key] ?? book.text[key];
    assert.ok(v, key);
    assert.doesNotMatch(v, /often|mismatch|missing dependency|missing language/i, key);
  }
});

test('R3-C: a log-only list of two different fatal owners names no primary mod', async () => {
  const book = await loadBuiltinBundle();
  useFatalLines(book.lists);
  const a = '[30Nov2026 10:00:01.100] [main/ERROR] [FMLLoader/]: - Mod alphamod requires libshared 2.0 or above';
  const b = '[30Nov2026 10:00:01.101] [main/ERROR] [FMLLoader/]: - Mod betamod requires libshared 2.0 or above';
  const two = fatalCrashRow([BOOT_START, a, b, BOOT_STOP], false);
  assert.ok(two);
  assert.ok(!two.primary_mod_id, String(two.primary_mod_id));
  assert.equal(fatalCrashRow([BOOT_START, a, BOOT_STOP], false).primary_mod_id, 'alphamod');
});

test('R3-C: a mixin WARN naming another mod never replaces the fatal owner', async () => {
  const book = await loadBuiltinBundle();
  useFatalLines(book.lists);
  const fatal = '[30Nov2026 10:00:01.100] [main/ERROR] [mixin/]: Mixin apply failed alpha.mixins.json from mod alphamod';
  const warn = '[30Nov2026 10:00:01.200] [main/WARN] [mixin/WARN]: Mixin config beta.mixins.json from mod betamod overrides something';
  assert.equal(fatalCrashRow([BOOT_START, fatal, warn, BOOT_STOP], false).primary_mod_id, 'alphamod');
});

test('R3-C: two different fatal mixin owners name none', async () => {
  const book = await loadBuiltinBundle();
  useFatalLines(book.lists);
  const a = '[30Nov2026 10:00:01.100] [main/ERROR] [mixin/]: Mixin apply failed alpha.mixins.json from mod alphamod';
  const b = '[30Nov2026 10:00:01.200] [main/ERROR] [mixin/]: Mixin apply failed beta.mixins.json from mod betamod';
  const row = fatalCrashRow([BOOT_START, a, b, BOOT_STOP], false);
  assert.ok(!row.primary_mod_id, String(row.primary_mod_id));
});

test('R3-F: wording says need, never all need', () => {
  const c = classifyMissingDependency('Mod irisaddon requires sodium 0.6 or above\nMod sodiumextra requires sodium 0.6 or above\n', null);
  assert.doesNotMatch(hintsOf(c), /\ball need\b/);
  assert.match(hintsOf(c), /\bneed sodium\b/);
});

test('R3-F: a LAYER PLUGIN frame is a mod frame, a launcher layer frame is not', () => {
  assert.equal(hasModFrame('\tat LAYER PLUGIN/unknownx@3.3.0/com.examplevendor.unknownx.Widget.tick(Widget.java:41)', ''), true);
  assert.equal(hasModFrame('\tat LAYER SERVICE/cpw.mods.modlauncher.Launcher.run(Launcher.java:1)', ''), false);
});

// Round 4 (blockers B1 to B4 and the minors of the third review). Twin of Ll4Task9Round4Test.java.
const ISSUE = (mod, lines) => `-- Mod loading issue for: ${mod} --\nDetails:\n\tMod file: /srv/mods/${mod}-1.0.jar\n${lines}\tMod version: 1.0\n`;
const REPORT = (body) => `Mod loading error has occurred\n\njava.lang.Exception: Mod Loading has failed\n\n${body}`;
const requires = async (mod, ...lines) => rowFor(REPORT(ISSUE(mod, `\tFailure message: ${lines.join('\n\t\t')}\n`)));

test('R4-B1: the failure message is quoted as the reason', async () => {
  const row = await rowFor(REPORT(ISSUE('examplemod', '\tFailure message: File provided by mod examplemod does not exist!\n')));
  assert.equal(row.plain_english, 'examplemod failed to load. The log says: "File provided by mod examplemod does not exist!"');
});

test('R4-B1: the failure detail is quoted after the message', async () => {
  const row = await rowFor(REPORT(ISSUE('examplemod', '\tFailure message: Example Mod (examplemod) has failed to load correctly\n\t\tjava.lang.IllegalStateException: no sprockets\n')));
  assert.equal(row.plain_english, 'examplemod failed to load. The log says: "Example Mod (examplemod) has failed to load correctly; java.lang.IllegalStateException: no sprockets"');
});

test('R4-B1: an unnamed failure still quotes the reason', async () => {
  const row = await rowFor(REPORT('-- Mod loading issue --\nDetails:\n\tFailure message: the widget list is empty\n'));
  assert.equal(row.plain_english, 'A mod failed to load. The log says: "the widget list is empty"');
});

test('R4-B1: with no reason WatchTower says it cannot tell, never that the log is silent', async () => {
  const row = await rowFor(REPORT('\tMod file: /srv/mods/examplemod-1.0.jar\n'));
  assert.equal(row.plain_english, 'examplemod failed to load. WatchTower cannot tell why from this log.');
});

test('R4-B1: a provider mismatch names the language provider', async () => {
  const book = await loadBuiltinBundle();
  const text = 'Mod File examplemod-1.0.jar needs language provider kotlinforforge:4.0.0 or above to load\nWe have found 0 language providers';
  const c = classifyLanguageProviderMismatch(text, { bootFailed: true, mods: [] }, null);
  const n = narrateCrash({ failure_message: text.split('\n')[0] }, c, book.text, [], true);
  assert.equal(n.plain_english, 'examplemod needs the language provider kotlinforforge:4.0.0, and the server does not have one that fits.');
});

test('R4-B3: a loader language provider is never installed', () => {
  const c = classifyLanguageProviderMismatch(
    'Mod File examplemod-1.0.jar needs language provider javafml:47 or above to load\nWe have found 0 language providers',
    { bootFailed: true, mods: [] }, null);
  assert.equal(c.fix_hints[0], BACKUP);
  assert.doesNotMatch(hintsOf(c), /install/i);
  assert.match(c.fix_hints[1], /version of examplemod/);
});

test('R4-B2: one mod that misses two dependencies keeps its name', async () => {
  const row = await requires('alphamod', 'Mod alphamod requires liba 2.0 or above', 'Mod alphamod requires libb 3.0 or above');
  assert.equal(row.suspect_mod_id, 'alphamod');
  assert.equal(row.primary_mod_id, 'alphamod');
});

test('R4: the same mod and dependency at two versions lists both', async () => {
  const row = await requires('alphamod', 'Mod alphamod requires liba 2.0 or above', 'Mod alphamod requires liba 3.0 or above');
  assert.equal(row.primary_mod_id, 'alphamod');
  assert.match(hintsOf(row), /alphamod: 2\.0 and 3\.0/);
  assert.match(row.plain_english, /liba 2\.0/);
  assert.match(row.plain_english, /liba 3\.0/);
});

test('R4-B3: a platform is never installed as a mod', async () => {
  for (const [id, name] of [['minecraft', 'Minecraft'], ['neoforge', 'NeoForge'], ['forge', 'Forge'], ['java', 'Java'], ['fabricloader', 'Fabric Loader']]) {
    const two = await requires('alphamod', `Mod alphamod requires ${id} 9.1 or above`, `Mod betamod requires ${id} 9.1 or above`);
    assert.equal(two.fix_hints[0], BACKUP);
    assert.ok(hintsOf(two).includes(`alphamod and betamod need ${name} 9.1 or newer.`), hintsOf(two));
    assert.doesNotMatch(hintsOf(two), /Install|mods\//);
    assert.ok(two.plain_english.includes(`alphamod needs ${name} 9.1 or newer`), two.plain_english);
    for (const state of [[], [`Currently, ${id} is not installed`], [`Currently, ${id} is 8.0`]]) {
      const one = await requires('alphamod', `Mod alphamod requires ${id} 9.1 or above`, ...state);
      assert.equal(one.fix_hints[0], BACKUP);
      assert.ok(one.fix_hints[1].startsWith(`alphamod needs ${name} 9.1 or newer.`), hintsOf(one));
      assert.doesNotMatch(hintsOf(one), /Install|mods\//);
      assert.ok(one.plain_english.startsWith(`alphamod needs ${name} 9.1 or newer`), one.plain_english);
    }
  }
});

test('R4-B3: a mod that leaves gets no install step for its other needs', async () => {
  const a = 'Mod irisaddon requires sodium 0.6 or above';
  const b = 'Mod irisaddon requires libb 3.0 or above';
  for (const order of [[a, b], [b, a]]) {
    const row = await requires('irisaddon', ...order);
    assert.match(hintsOf(row), /Remove irisaddon/);
    assert.doesNotMatch(hintsOf(row), /libb|put back/);
  }
  const stays = await requires('irisaddon', a, b, 'Mod betamod requires libb 2.0 or above');
  assert.match(hintsOf(stays), /Install or update libb to 2\.0 or newer/);
  assert.doesNotMatch(hintsOf(stays), /3\.0/);
  const chain = await requires('betamod', 'Mod betamod requires irisaddon 1.0 or above', a, 'Mod betamod requires libb 3.0 or above');
  assert.match(hintsOf(chain), /Install or update libb to 3\.0 or newer/);
  assert.match(hintsOf(chain), /Remove irisaddon/);
  assert.doesNotMatch(hintsOf(chain), /update irisaddon|Remove betamod/);
});

test('R5-1: only the mod that needs the client-only mod leaves', async () => {
  const row = await requires('gammamod', 'Mod gammamod requires alphamod 2.0 or above', 'Currently, alphamod is 1.0',
    'Mod alphamod requires sodium 0.6 or above', 'Currently, sodium is not installed', 'Mod deltamod requires gammamod 5 or above');
  assert.match(hintsOf(row), /Remove alphamod/);
  assert.doesNotMatch(hintsOf(row), /Remove gammamod|Remove deltamod|pdate alphamod/);
  assert.match(hintsOf(row), /Install or update gammamod to 5 or newer/);
});

test('R5-1: a score never removes the mod that needs the scored mod', async () => {
  const row = classifyMissingDependency('Mod servermod requires quirky 2.0 or above\nCurrently, quirky is 1.0\nMod quirky requires libx 1.0 or above',
    null, { mods: [{ id: 'quirky', side_score: 'likely_removable' }] });
  assert.match(hintsOf(row), /quirky/);
  assert.doesNotMatch(hintsOf(row), /servermod/);
});

test('R5: the quoted reason is masked', async () => {
  const row = await rowFor(REPORT(ISSUE('examplemod', '\tFailure message: could not reach 203.0.113.7 while reading C:/Users/SomeOwner/server/options.txt and /home/someowner/server/options.txt today\n')));
  assert.match(row.plain_english, /^examplemod failed to load\. The log says: /);
  assert.doesNotMatch(row.plain_english, /203\.0\.113\.7|someowner/i);
});

test('R5: a provider mismatch in a real report names the provider', async () => {
  for (const [provider, installs] of [['kotlinforforge:4.0.0', true], ['javafml:47', false]]) {
    const row = await rowFor(REPORT(ISSUE('examplemod', `\tFailure message: Mod File examplemod-1.0.jar needs language provider ${provider} or above to load\n\t\tWe have found 0 language providers\n`)));
    assert.equal(row.plain_english, `examplemod needs the language provider ${provider}, and the server does not have one that fits.`);
    assert.equal(row.fix_hints[0], BACKUP);
    assert.doesNotMatch(hintsOf(row), /temporarily remove/);
    assert.equal(/install/i.test(hintsOf(row)), installs, hintsOf(row));
  }
});

test('R5: a bare line under an INFO entry never clears the owner', async () => {
  const book = await loadBuiltinBundle();
  useFatalLines(book.lists);
  const owner = (...lines) => fatalCrashRow([BOOT_START, ...lines, BOOT_STOP], false).primary_mod_id ?? null;
  const info = '[30Nov2026 10:00:01.200] [main/INFO] [mixin/]: Checking the optional mods';
  const a = 'Mixin apply failed alpha.mixins.json from mod alphamod';
  const b = 'Mixin apply failed beta.mixins.json from mod betamod';
  assert.equal(owner(R4_FATAL, info, b), 'alphamod');
  assert.equal(owner(info, a, b), null);
});

test('R4: the pairs list keeps the installed state and the put back step', async () => {
  const row = await requires('alphamod', 'Mod alphamod requires liba 2.0 or above', 'Currently, liba is 1.5',
    'Mod betamod requires libb 3.0 or above', 'Currently, libb is not installed');
  assert.ok(row.fix_hints.includes('Update liba to 2.0 or newer (the server has 1.5), then restart.'), hintsOf(row));
  assert.ok(row.fix_hints.includes('Install libb 3.0 or newer in mods/, then restart.'), hintsOf(row));
  assert.ok(row.fix_hints.includes('Or put back the versions of alphamod and betamod that worked before.'), hintsOf(row));
  assert.equal(row.plain_english, 'These mods are missing what they need: alphamod needs liba 2.0 or newer (the server has 1.5); betamod needs libb 3.0 or newer (not installed).');
});

test('R4: the backup line is there once and first', async () => {
  for (const lines of [
    ['Mod alphamod requires liba 2.0 or above'],
    ['Mod irisaddon requires sodium 0.6 or above'],
    ['Mod iris requires liba 2.0 or above'],
    ['Mod irisaddon requires sodium 0.6 or above', 'Mod sodiumextra requires sodium 0.6 or above'],
    ['Mod alphamod requires liba 2.0 or above', 'Mod betamod requires libb 2.0 or above'],
  ]) {
    const row = await requires('alphamod', ...lines);
    assert.equal(row.fix_hints[0], BACKUP);
    assert.equal(row.fix_hints.filter((h) => h.includes(BACKUP)).length, 1, hintsOf(row));
  }
});

const R4_FATAL = '[30Nov2026 10:00:01.100] [main/ERROR] [mixin/]: Mixin apply failed alpha.mixins.json:FooMixin from mod alphamod -> com.x.Foo';
const R4_B = (level) => `[30Nov2026 10:00:01.200] [main/${level}] [mixin/]: Mixin apply failed beta.mixins.json:BarMixin from mod betamod -> com.x.Bar`;

test('R4-B4: the level of the line decides who owns a fatal failure', async () => {
  const book = await loadBuiltinBundle();
  useFatalLines(book.lists);
  const owner = (...lines) => fatalCrashRow([BOOT_START, ...lines, BOOT_STOP], false).primary_mod_id ?? null;
  for (const level of ['WARN', 'INFO', 'DEBUG', 'TRACE']) assert.equal(owner(R4_FATAL, R4_B(level)), 'alphamod', level);
  assert.equal(owner(R4_FATAL, '[mixin/WARN] Mixin apply failed beta.mixins.json from mod betamod'), 'alphamod');
  assert.equal(owner(R4_FATAL, '[30Nov2026 10:00:01.200] [main/WARN] [mixin/]: Error loading an optional config',
    'org.spongepowered.asm.mixin.transformer.throwables.InvalidMixinException: Mixin apply failed from mod betamod'), 'alphamod');
  assert.equal(owner(R4_FATAL, R4_B('ERROR')), null);
  const later = fatalCrashRow([BOOT_START, R4_B('WARN'), R4_FATAL, BOOT_STOP], false);
  assert.equal(later.primary_mod_id, 'alphamod');
  assert.match(later.exception, /alphamod/);
  assert.equal(owner(R4_B('WARN')), null);
});

async function logRow(...blocks) {
  const lines = [BOOT_START, '[30Nov2026 10:00:01.100] [main/ERROR] [net.neoforged.fml.ModLoader/]: Mod loading has failed',
    ...blocks.join('').split('\n'), '[30Nov2026 10:00:03.000] [main/FATAL] [net.neoforged.fml.ModLoader/]: Aborting server start'];
  const result = await runAnalysis(
    { logs: [{ name: 'latest.log', content: lines.join('\n'), mtime: 1796032800 }], crashes: [], mods: [], priorFacts: null },
    { loader: 'neoforge', lookbackHours: 1e7 },
  );
  return result.facts.optional.crash_summaries[0];
}

test('R4: a log with named failure blocks lists them, one block is named', async () => {
  const one = ISSUE('examplemod', '\tFailure message: the widget list is empty\n');
  const two = ISSUE('thirdmod', '\tFailure message: File provided by mod thirdmod does not exist!\n');
  const many = await logRow(one, two);
  assert.equal(many.plain_english, 'These mods failed to load: examplemod: the widget list is empty; thirdmod: File provided by mod thirdmod does not exist!');
  assert.ok(many.fix_hints[0].startsWith(BACKUP), hintsOf(many));
  assert.doesNotMatch(hintsOf(many), /Once the report names a mod/);
  const single = await logRow(one);
  assert.equal(single.plain_english, 'examplemod failed to load. The log says: "the widget list is empty"');
});
