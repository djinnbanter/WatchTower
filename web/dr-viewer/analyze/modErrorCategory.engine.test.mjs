import test from 'node:test';
import assert from 'node:assert/strict';
import { classifyModErrorLine, ModErrorCategory } from './modErrorCategory.js';

// Java moved ReportEngine to core.report.engine; logs from either build must classify the same.
for (const fqn of [
  'dev.mcstatus.watchtower.core.report.engine.ReportEngine',
  'dev.mcstatus.watchtower.core.report.ReportEngine',
]) {
  test(`engine packaging error matches ${fqn}`, () => {
    const hit = classifyModErrorLine(`java.lang.NoClassDefFoundError: ${fqn}`);
    assert.ok(hit, 'line should classify');
    assert.equal(hit.category, ModErrorCategory.ENGINE_PACKAGING);
    assert.equal(hit.primaryMod, 'watchtower');
  });
}

// LL3 task 7: a client-class load line is a known issue, not a string check. The client_noise entry comes from the
// known-issue row, as it did before LL3.
test('clientNoiseFromKnownRow', async () => {
  const { useKnownIssues, KNOWN_ISSUES_LIST } = await import('./logKnownIssues.js');
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const { aggregateModLogErrors } = await import('./modErrorCategory.js');
  useKnownIssues((await loadBuiltinBundle()).lists);
  const msg = '[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER';
  const frame = '\tat TRANSFORMER/smithingtemplateviewer@1.0/com.example.smithingtemplateviewer.client.Viewer.<clinit>(Viewer.java:12)';
  // The line alone no longer classifies: the known list takes it.
  assert.equal(classifyModErrorLine(msg), null);
  const rows = aggregateModLogErrors([msg, '\tat net.neoforged.fml.loading.Something.load(Something.java:1)', frame]);
  assert.equal(rows.length, 1);
  assert.equal(rows[0].mod_id, 'client_noise');
  assert.equal(rows[0].total, 1);
  assert.deepEqual(rows[0].by_category, { client_on_server: 1 });
  assert.equal(rows[0].sample_line, msg);
  // One count per line the item takes: three lines of one mod give 3, and a line with no mod frame still gives 1.
  assert.equal(aggregateModLogErrors([msg, frame, msg, frame, msg, frame])[0].total, 3);
  const bare = aggregateModLogErrors([msg]);
  assert.equal(bare.length, 1);
  assert.equal(bare[0].total, 1);
  assert.equal(bare[0].sample_line, msg);
  useKnownIssues({});
  assert.ok(KNOWN_ISSUES_LIST);
});

// LL3 task 11 fix round 1: the lists drive the viewer.
import { useModErrors } from './modErrorCategory.js';
import { loadBuiltinBundle as loadBundleForLists } from './rulebook/bundleSource.js';
const LIST = 'list.log.mod_errors';

// A copy of the built-in book's lists with some items replaced. `edits` maps an item to its new text.
async function bookWith(edits) {
  const base = (await loadBundleForLists()).lists;
  const items = base[LIST].map((item) => (item in edits ? edits[item] : item));
  for (const from of Object.keys(edits)) assert.ok(base[LIST].includes(from), `built-in list has no item: ${from}`);
  return { ...base, [LIST]: items };
}

async function withBook(book, fn) {
  const builtin = (await loadBundleForLists()).lists;
  useModErrors(book);
  try {
    return fn();
  } finally {
    useModErrors(builtin);
  }
}

// LL3 task 11 fix: the namespace shape is case-sensitive, as before the move.
test('an upper-case namespace does not name a mod', () => {
  const hit = classifyModErrorLine('FOO:BAR is not found from registry');
  assert.ok(hit);
  assert.equal(hit.category, ModErrorCategory.REGISTRY_MISSING);
  assert.equal(hit.primaryMod, 'unknown');
  assert.equal(classifyModErrorLine('mymod:thing is not found from registry').primaryMod, 'mymod');
});

test('editing the KubeJS item changes the answer', async () => {
  const line = '[12:00:00] [ERROR]: KubeJS script failed: zzkube';
  assert.equal(classifyModErrorLine(line).category, ModErrorCategory.KUBEJS_SCRIPT);
  const book = await bookWith({ 'kubejs_script regex \\[KubeJS|kubejs': 'kubejs_script regex nothingmatchesthis' });
  await withBook(book, () => assert.notEqual(classifyModErrorLine(line)?.category, ModErrorCategory.KUBEJS_SCRIPT));
});

test('editing the Create items changes the answer', async () => {
  const line = '[12:00:00] [ERROR]: create contraption collision at <x>';
  assert.equal(classifyModErrorLine(line).category, ModErrorCategory.CREATE_CONTRAPTION);
  const book = await bookWith({ 'create_contraption regex contraption|mf\\.axis|collision': 'create_contraption regex nothingmatchesthis' });
  await withBook(book, () => assert.notEqual(classifyModErrorLine(line)?.category, ModErrorCategory.CREATE_CONTRAPTION));
});

test('editing the AE2 items changes the answer', async () => {
  const line = '[12:00:00] [ERROR]: appeng grid overload';
  assert.equal(classifyModErrorLine(line).category, ModErrorCategory.AE2_GRID);
  const book = await bookWith({ 'ae2_grid regex \\b(?:grid|channels?|overload\\w*)\\b': 'ae2_grid regex nothingmatchesthis' });
  await withBook(book, () => assert.notEqual(classifyModErrorLine(line)?.category, ModErrorCategory.AE2_GRID));
});

test('editing the error line item switches the tech categories off', async () => {
  const line = '[12:00:00] [ERROR]: KubeJS script failed';
  assert.equal(classifyModErrorLine(line).category, ModErrorCategory.KUBEJS_SCRIPT);
  const book = await bookWith({ 'logger_error regex-exact \\[ERROR\\]|\\[FATAL\\]|Exception|/ERROR/|/ERROR\\]|/FATAL\\]':'logger_error regex nothingmatchesthis' });
  await withBook(book, () => assert.notEqual(classifyModErrorLine(line)?.category, ModErrorCategory.KUBEJS_SCRIPT));
});

// LL4 task 11 round 1: the mod on a migration line is the one that is not installed any more, so no mod is named (it was:
// somemod in the viewer, none in Java). Only a namespace names one, in both.
test('a migration line names no mod, only a namespace', () => {
  for (const line of ['Mod somemod (1.0) -> MISSING', 'somemod -> MISSING', '\tsomemod (version 0.1.1 -> MISSING)']) {
    const hit = classifyModErrorLine(line);
    assert.equal(hit.category, ModErrorCategory.MOD_MISSING_MIGRATION, line);
    assert.equal(hit.primaryMod, 'unknown', line);
  }
  assert.equal(classifyModErrorLine('somemod:old_block -> MISSING').primaryMod, 'somemod');
});

test('editing the requires item changes the answer', async () => {
  const line = 'Mod abc requires def 1.0 or above. Currently, def is not installed';
  const hit = classifyModErrorLine(line);
  assert.equal(hit.primaryMod, 'abc');
  assert.equal(hit.dependency.mod_id, 'def');
  assert.equal(hit.dependency.installed, null);
  const book = await bookWith({ 'mod_load_failed regex requires ': 'mod_load_failed regex nothingmatchesthis' });
  await withBook(book, () => assert.equal(classifyModErrorLine(line)?.dependency, undefined));
});

test('a regex-error item only counts on an error line', async () => {
  const quiet = 'somemod -> MISSING';
  const loud = '[12:00:00] [Server thread/ERROR]: somemod -> MISSING';
  assert.equal(classifyModErrorLine(quiet).category, ModErrorCategory.MOD_MISSING_MIGRATION);
  const book = await bookWith({ 'mod_missing_migration regex ->\\s*MISSING\\b': 'mod_missing_migration regex-error ->\\s*MISSING\\b' });
  await withBook(book, () => {
    assert.notEqual(classifyModErrorLine(quiet)?.category, ModErrorCategory.MOD_MISSING_MIGRATION);
    assert.equal(classifyModErrorLine(loud).category, ModErrorCategory.MOD_MISSING_MIGRATION);
  });
});

// LL3 task 12: the "Currently, X is not installed" line on its own is read from places 5 and 6 of the list, not typed here.
test('a Currently line on its own sets the installed state from the list words', async () => {
  const { aggregateModLogErrors } = await import('./modErrorCategory.js');
  const need = '[12:00:00] [main/ERROR] [FMLLoader/]: Mod abc requires def 1.0 or above';
  const installed = (text) => {
    const row = aggregateModLogErrors([need, text]).find((r) => r.mod_id === 'abc');
    const dep = row?.missing_dependencies?.find((d) => d.mod_id === 'def');
    return dep && 'installed' in dep ? dep.installed : undefined;
  };
  assert.equal(installed('\tCurrently, def is not installed'), null);
  assert.equal(installed('\tCurrently, def is 0.5.0'), '0.5.0');
  // Edited words: the line now reads "Present, X is ..." and the missing words are "absent".
  const book = await bookWith({
    'mod_load_failed regex Currently,\\s+\\{mod\\}\\s+is\\s+(.+?)\\s*$': 'mod_load_failed regex Present,\\s+\\{mod\\}\\s+is\\s+(.+?)\\s*$',
    'mod_load_failed regex not installed': 'mod_load_failed regex absent',
  });
  await withBook(book, () => {
    assert.equal(installed('\tCurrently, def is not installed'), undefined);
    assert.equal(installed('\tPresent, def is absent'), null);
    assert.equal(installed('\tPresent, def is 0.5.0'), '0.5.0');
  });
});

// MN1 task 6: mod-log rows name an installed mod only; a client-class line gets its mod from the next frame.
const MN1_CLIENT = '[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER';
const MN1_FRAMEWORK = '\tat net.neoforged.fml.loading.Something.load(Something.java:1)';

async function mn1Setup() {
  const { useKnownIssues } = await import('./logKnownIssues.js');
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const { aggregateModLogErrors } = await import('./modErrorCategory.js');
  useKnownIssues((await loadBuiltinBundle()).lists);
  return aggregateModLogErrors;
}

const rowOf = (rows, id) => rows.find((r) => r.mod_id === id);

test('loggerSegmentNotAModGoesUnderNoMod', async () => {
  const agg = await mn1Setup();
  const rows = agg([
    '[12:00:01] [Server thread/ERROR] [com.github.someone.Thing/]: boom',
    '[12:00:02] [Server thread/ERROR] [github/]: boom',
  ], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'thing'), undefined);
  assert.equal(rowOf(rows, 'github'), undefined);
  assert.equal(rows.length, 0);
});

test('installedLoggerStillNamed', async () => {
  const agg = await mn1Setup();
  const rows = agg([
    '[12:00:01] [Server thread/ERROR] [examplemod/]: boom',
    '[12:00:02] [Server thread/ERROR] [com.examplemod.Thing/]: boom',
  ], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod').total, 2);
});

test('noInstalledSetKeepsTheLoggerWord', async () => {
  const agg = await mn1Setup();
  const rows = agg(['[12:00:01] [Server thread/ERROR] [someweirdmod/]: boom'], new Set());
  assert.ok(rowOf(rows, 'someweirdmod'));
});

test('loggerNamespaceHintMapsToMod', async () => {
  const { useNamespaces } = await import('./modResolver.js');
  const agg = await mn1Setup();
  useNamespaces({ 'list.frames.namespaces': ['examplevendor examplemod'] });
  try {
    const rows = agg(['[12:00:01] [Server thread/ERROR] [examplevendor/]: boom'], new Set(['examplemod']));
    assert.equal(rowOf(rows, 'examplemod').total, 1);
    assert.equal(rowOf(rows, 'examplevendor'), undefined);
  } finally {
    useNamespaces({});
  }
});

test('clientLineNamesModFromNextFrameWhenInstalled', async () => {
  const agg = await mn1Setup();
  const rows = agg([MN1_CLIENT, MN1_FRAMEWORK, '\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)'], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod').total, 1);
  assert.deepEqual(rowOf(rows, 'examplemod').by_category, { client_on_server: 1 });
  assert.equal(rowOf(rows, 'client_noise'), undefined);
});

test('clientLineWhoseFrameModIsNotInstalledStaysUnknown', async () => {
  const agg = await mn1Setup();
  const rows = agg([MN1_CLIENT, '\tat com.othermod.client.Hud.<clinit>(Hud.java:3)'], new Set(['examplemod']));
  assert.equal(rows.length, 1);
  assert.equal(rowOf(rows, 'client_noise').total, 1);
});

test('clientLineWithNoFrameIsStillCounted', async () => {
  const agg = await mn1Setup();
  const rows = agg([MN1_CLIENT], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'client_noise').total, 1);
});

test('clientLineWithNoInstalledSetStaysUnknownAsBefore', async () => {
  const agg = await mn1Setup();
  const rows = agg([MN1_CLIENT, '\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)']);
  assert.equal(rows.length, 1);
  assert.equal(rowOf(rows, 'client_noise').total, 1);
});

// Fix round 1 item 5: the older [ERROR] [logger/ line style still works.
test('oldStyleLoggerLineStillWorks', async () => {
  const agg = await mn1Setup();
  const rows = agg(['[12:00:01] [ERROR] [examplemod/]: boom', '[12:00:02] [ERROR] [github/]: boom'], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod').total, 1);
  assert.equal(rowOf(rows, 'github'), undefined);
});

test('neoForgeStyleLoggerNamesInstalledModAndNeverMinecraft', async () => {
  const agg = await mn1Setup();
  const rows = agg([
    '[12:00:01] [Server thread/ERROR] [examplemod/]: boom',
    '[12:00:02] [Server thread/ERROR] [minecraft/]: boom',
  ], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod').total, 1);
  assert.equal(rowOf(rows, 'minecraft'), undefined);
});

// Final fix M2 replaces ruling 10: a dotted logger whose first segment is an installed non-library id now names it.
test('dottedLoggerWithModIdAsFirstSegmentNamesIt', async () => {
  const agg = await mn1Setup();
  const rows = agg(['[12:00:01] [Server thread/ERROR] [examplemod.Foo/]: boom'], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod').total, 1);
});

const MN1_DATED = '[29Nov2026 12:00:00.000] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER';
const MN1_MOD_FRAME = '\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)';

// Fix round 1 item 2: the wait for a frame ends at the next timestamped record.
test('frameOfALaterRecordNamesNoMod', async () => {
  const agg = await mn1Setup();
  const rows = agg([MN1_DATED, '[29Nov2026 12:00:01.000] [Server thread/ERROR]: something else broke',
    '\tat com.othermod.client.Hud.<clinit>(Hud.java:3)'], new Set(['othermod']));
  assert.equal(rowOf(rows, 'othermod'), undefined);
  assert.equal(rowOf(rows, 'client_noise').total, 1);
});

test('frameInTheSameRecordNamesTheMod', async () => {
  const agg = await mn1Setup();
  const rows = agg([MN1_DATED, MN1_MOD_FRAME], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod').total, 1);
});

// Fix round 1 item 4: a frame that names nothing keeps the wait open for a transformer id of the same record.
test('unresolvedFrameDoesNotBeatALaterTransformerId', async () => {
  const agg = await mn1Setup();
  const rows = agg([MN1_DATED, '\tat com.unknownvendor.client.Hud.<clinit>(Hud.java:3)',
    '\tat TRANSFORMER/examplemod@1.0/com.examplemod.client.Hud.<clinit>(Hud.java:3)'], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod').total, 1);
  assert.equal(rowOf(rows, 'client_noise'), undefined);
});

// Fix round 1 item 6: a frame after the 40-line window is too late.
test('waitTimesOutAfterFortyLines', async () => {
  const agg = await mn1Setup();
  const filler = [];
  for (let i = 0; i < 40; i++) filler.push('\tat java.base/java.lang.Thread.run(Thread.java:' + i + ')');
  const rows = agg([MN1_CLIENT, ...filler, MN1_MOD_FRAME], new Set(['examplemod']));
  assert.equal(rowOf(rows, 'examplemod'), undefined);
  assert.equal(rowOf(rows, 'client_noise').total, 1);
});

// Fix round 1 item 3: a named client-class row reads as client-only, like client_noise.
test('isClientOnlyRowSeesNoiseAndNamedRowsOnly', async () => {
  const { isClientOnlyRow } = await import('./modErrorCategory.js');
  assert.equal(isClientOnlyRow({ mod_id: 'client_noise', total: 2 }), true);
  assert.equal(isClientOnlyRow({ mod_id: 'examplemod', by_category: { client_on_server: 4 } }), true);
  assert.equal(isClientOnlyRow({ mod_id: 'examplemod', by_category: { client_on_server: 3, mod_load_failed: 1 } }), false);
  assert.equal(isClientOnlyRow({ mod_id: 'create' }), false);
  assert.equal(isClientOnlyRow(null), false);
});

// Fix round 2: "Currently, X is ..." is the second line of the requires message, not an error of its own.
const REQ_LINE = '[17Jun2026 09:15:08.500] [modloading-worker-0/ERROR] [create/]: Mod create requires flywheel 1.0.0 or above';
const NOW_LINE = '[17Jun2026 09:15:08.501] [modloading-worker-0/ERROR] [create/]: Currently, flywheel is 0.11.3';

test('requiresAndCurrentlyPairGivesOneRowWithCountOne', async () => {
  const agg = await mn1Setup();
  const rows = agg([REQ_LINE, NOW_LINE], new Set(['create', 'flywheel']));
  assert.equal(rows.length, 1);
  assert.equal(rowOf(rows, 'create').total, 1);
  assert.deepEqual(rowOf(rows, 'create').by_category, { mod_load_failed: 1 });
  assert.equal(rowOf(rows, 'create').missing_dependencies[0].installed, '0.11.3');
});

// A Currently line with no requires line above it counts as nothing: it is a continuation by its words alone.
test('currentlyLineOnItsOwnIsNotACountedError', async () => {
  const agg = await mn1Setup();
  assert.equal(agg([NOW_LINE], new Set(['create'])).length, 0);
  assert.equal(agg([NOW_LINE]).length, 0);
});

test('missingDependencyAdviceStillReadsTheInstalledVersion', async () => {
  const { classifyMissingDependency } = await import('./crashClassifier.js');
  const c = classifyMissingDependency('Mod create requires flywheel 1.0.0 or above\nCurrently, flywheel is 0.11.3\nmore text', null);
  assert.equal(c.details.installed_version, '0.11.3');
  const none = classifyMissingDependency('Mod create requires flywheel 1.0.0 or above\nCurrently, flywheel is not installed', null);
  assert.equal(none.details.installed_version, null);
});

// Fix round 3 N5: a line holding a whole requires message that the requires item cannot read (a hyphen in the first id)
// is still a counted error. Java and JS skip a continuation only when the requires and "or above" parts are not both
// on the line.
test('wholeMessageTheRequiresItemCannotReadStillCounts', async () => {
  const agg = await mn1Setup();
  const line = '[17Jun2026 09:15:08.500] [modloading-worker-0/ERROR] [create/]: Mod my-mod requires flywheel 1.0.0 or above. Currently, flywheel is 0.11.3';
  const rows = agg([line], new Set(['create', 'flywheel']));
  assert.equal(rowOf(rows, 'create').total, 1);
});

test('wholeMessageOnOneLineStillCounts', async () => {
  const agg = await mn1Setup();
  const rows = agg([REQ_LINE + '. Currently, flywheel is 0.11.3'], new Set(['create', 'flywheel']));
  assert.equal(rowOf(rows, 'create').total, 1);
});

// MN1 B1 item 6: the NeoForge thread/ERROR] form is an error line for the tech categories, as in Java's isErrorLine.
test('the thread/ERROR] form counts as an error line for the tech categories', () => {
  const line = '[12:00:00] [Server thread/ERROR] [minecraft/ServerLevel]: ae2 grid network overload';
  assert.equal(classifyModErrorLine(line)?.category, ModErrorCategory.AE2_GRID);
  const fatal = '[12:00:00] [Server thread/FATAL] [minecraft/ServerLevel]: KubeJS script failed';
  assert.equal(classifyModErrorLine(fatal)?.category, ModErrorCategory.KUBEJS_SCRIPT);
});

// MN1 B1 item 6: a pack book that lacks the places only the viewer reads keeps the built-in places for them.
test('a pack book without the viewer-only places falls back to the built-in ones', async () => {
  const base = (await loadBundleForLists()).lists;
  const line = '[12:00:00] [ERROR]: appeng grid overload';
  const noAe2 = { ...base, [LIST]: base[LIST].filter((i) => !i.startsWith('ae2_grid ')) };
  await withBook(noAe2, () => assert.equal(classifyModErrorLine(line)?.category, ModErrorCategory.AE2_GRID));
  const loggerItems = base[LIST].filter((i) => i.startsWith('logger_error '));
  // Places are by position, so a pack list that stops early drops the gate and every place after it (LL4 task 7 added two places after the gate).
  const dropped = new Set(loggerItems.slice(2));
  const noGate = { ...base, [LIST]: base[LIST].filter((i) => !dropped.has(i)) };
  const kube = '[12:00:00] [ERROR]: KubeJS script failed: zzkube';
  await withBook(noGate, () => assert.equal(classifyModErrorLine(kube)?.category, ModErrorCategory.KUBEJS_SCRIPT));
});

// A category the pack does list is the pack's own: a place it changed is not overwritten by the built-in one.
test('a place the pack lists wins over the built-in place', async () => {
  const line = '[12:00:00] [ERROR]: appeng grid overload';
  const book = await bookWith({ 'ae2_grid regex \\b(?:grid|channels?|overload\\w*)\\b': 'ae2_grid regex nothingmatchesthis' });
  await withBook(book, () => assert.notEqual(classifyModErrorLine(line)?.category, ModErrorCategory.AE2_GRID));
});

// MN1 B1 fix round 1: the error-line gate is case-sensitive, as Java's isErrorLine is.
test('a lower-case error word does not make an error line for the tech categories', () => {
  const line = '[12:00:00] [Server thread/error] [minecraft/ServerLevel]: ae2 grid network overload';
  assert.notEqual(classifyModErrorLine(line)?.category, ModErrorCategory.AE2_GRID);
  const lowerBracket = '[12:00:00] [error]: ae2 grid network overload';
  assert.notEqual(classifyModErrorLine(lowerBracket)?.category, ModErrorCategory.AE2_GRID);
});

// LL4 task 12 (audit #18): the word create inside a class path or method name is not the Create mod.
test('create in a class path is not a contraption line', () => {
  const near = '[12:00:00] [ERROR]: Collision check failed in net.example.world.create.Collision.run(Collision.java:9)';
  assert.notEqual(classifyModErrorLine(near)?.category, ModErrorCategory.CREATE_CONTRAPTION);
  const near2 = '[12:00:00] [ERROR]: contraption path built by Registry.create(Registry.java:4)';
  assert.notEqual(classifyModErrorLine(near2)?.category, ModErrorCategory.CREATE_CONTRAPTION);
  // Round 1 (review M6): a hyphenated mod id that holds "create" is not Create.
  const near3 = '[12:00:00] [ERROR]: ae2-create-compat contraption collision failed';
  assert.notEqual(classifyModErrorLine(near3)?.category, ModErrorCategory.CREATE_CONTRAPTION);
  const hit = '[12:00:00] [ERROR]: Create contraption collision at <x>';
  assert.equal(classifyModErrorLine(hit).category, ModErrorCategory.CREATE_CONTRAPTION);
});

// LL4 task 12 (audit #18): neoforge, forge and c are loader namespaces, never the mod behind a recipe format error.
test('recipe format names a mod, not a loader namespace', () => {
  for (const ns of ['neoforge', 'forge', 'c']) {
    const hit = classifyModErrorLine(`[12:00:00] [ERROR]: Parsing failed at ingredient_serializer]: ${ns}`);
    assert.equal(hit.category, ModErrorCategory.RECIPE_FORMAT);
    assert.equal(hit.primaryMod, 'unknown', ns);
  }
  const mod = classifyModErrorLine('[12:00:00] [ERROR]: Parsing failed at ingredient_serializer]: examplemod');
  assert.equal(mod.primaryMod, 'examplemod');
});

// Rulebook fact-check B8: the AE2 problem word (place 3) is grid, channel(s) or overload*, not any network word.
test('AE2 line needs a grid word; network alone is not enough', () => {
  assert.equal(classifyModErrorLine('[12:00:00] [Server thread/ERROR] [appeng/]: channel limit reached')?.category, ModErrorCategory.AE2_GRID);
  assert.equal(classifyModErrorLine('[12:00:00] [Server thread/ERROR] [appeng/]: overloaded controller')?.category, ModErrorCategory.AE2_GRID);
  assert.notEqual(classifyModErrorLine('[12:00:00] [Server thread/ERROR] [appeng/]: failed to send network packet')?.category, ModErrorCategory.AE2_GRID);
});

// B8: [Commands] is the game's own logger; [com.mymod.Commands] is a mod's; [minecraft/Main] stays vanilla (tail main kept).
test('the Commands logger is vanilla only as a bare class name', async () => {
  const { resolveLoggerModId } = await import('./modErrorCategory.js');
  assert.equal(resolveLoggerModId('Commands'), null);
  // With the installed set the package decides: a mod's own Commands class names the mod.
  assert.equal(resolveLoggerModId('com.mymod.Commands', new Set(['mymod'])), 'mymod');
  assert.equal(resolveLoggerModId('net.minecraft.server.Main'), null);
});

// LL4 task 12 round 4: the verb "create" is not the Create mod.
test('failed to create world is not a Create contraption error', () => {
  for (const line of [
    '[12:00:00] [Server thread/ERROR] [minecraft/]: Failed to create world: collision with existing save',
    '[12:00:00] [Server thread/ERROR] [minecraft/]: Could not create directory for contraption cache',
  ]) {
    assert.notEqual(classifyModErrorLine(line)?.category, ModErrorCategory.CREATE_CONTRAPTION, line);
  }
});
