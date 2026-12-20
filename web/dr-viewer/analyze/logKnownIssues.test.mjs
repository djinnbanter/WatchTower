import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { NEAR_LINES, useKnownIssues, newKnownScan, nearOfItem, takesLine, takesItemLine, knownIssueProblems, KNOWN_ISSUES_LIST } from './logKnownIssues.js';
import { aggregateModLogErrors } from './modErrorCategory.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

const CLIENT_LINE = '[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER';

// The list comes from the built-in rulebook, never from this file. Cases are shared with the Java LogKnownIssuesTest.
const book = await loadBuiltinBundle();
const builtinItems = book.lists[KNOWN_ISSUES_LIST];
const shared = JSON.parse(readFileSync(new URL('../../../samples/rulebook-conformance/log-known-issues.json', import.meta.url), 'utf8')).cases;

function expandLines(lines) {
  const out = [];
  for (const l of lines) {
    if (typeof l === 'string') out.push(l);
    else for (let i = 1; i <= l.fill; i++) out.push(l.text.replaceAll('{i}', String(i)));
  }
  return out;
}

function itemsOf(c) {
  return c.list === 'builtin' ? builtinItems : c.list;
}

function runScan(lines) {
  const scan = newKnownScan();
  const hits = [];
  for (const l of lines) hits.push(...scan.line(l));
  hits.push(...scan.finish());
  return hits;
}

test('the built-in list is in the bundle and has no problems', () => {
  assert.ok(Array.isArray(builtinItems) && builtinItems.length > 0);
  assert.deepEqual(knownIssueProblems(builtinItems), []);
});

for (const c of shared) {
  test(`shared case ${c.id}`, () => {
    if (c.type === 'client_noise') {
      useKnownIssues(book.lists);
      const row = aggregateModLogErrors(expandLines(c.lines)).find((r) => r.mod_id === 'client_noise');
      assert.equal(row ? row.total : 0, c.expectTotal);
      if ('expectSample' in c) assert.equal(row.sample_line, c.expectSample);
      return;
    }
    if (c.type === 'problems') {
      assert.equal(knownIssueProblems(c.items).length, c.expect);
      return;
    }
    useKnownIssues({ [KNOWN_ISSUES_LIST]: itemsOf(c) });
    if (c.type === 'takes') {
      assert.equal(takesLine(c.line), c.expect);
      return;
    }
    const hits = runScan(expandLines(c.lines));
    assert.deepEqual(
      hits.map((h) => h.id), c.expect.map((e) => e.id), `ids ${JSON.stringify(hits)}`);
    c.expect.forEach((e, i) => {
      assert.equal(hits[i].severity, e.severity);
      assert.equal(hits[i].mod, e.mod);
      if ('group' in e) assert.equal(hits[i].group, e.group);
    });
  });
}

test('group flag is parsed and optional', () => {
  useKnownIssues({ [KNOWN_ISSUES_LIST]: ['grouped info group line=alpha (\\S+)', 'plain info line=beta (\\S+)'] });
  assert.equal(runScan(['alpha x1'])[0].group, true);
  assert.equal(runScan(['beta x1'])[0].group, false);
  assert.deepEqual(knownIssueProblems(['grouped info group line=alpha']), []);
});

test('a hit carries the line that started it, cut at 300 characters', () => {
  useKnownIssues({ [KNOWN_ISSUES_LIST]: ['long info line=boom'] });
  const hits = runScan(['boom ' + 'x'.repeat(400)]);
  assert.equal(hits[0].sampleLine.length, 300);
});

test('a rulebook with no list turns the reader off', () => {
  useKnownIssues({});
  assert.equal(takesLine('Attempted to load class net/minecraft/client/Minecraft for invalid dist DEDICATED_SERVER'), false);
  assert.equal(takesItemLine('client-on-server', 'Attempted to load class net/minecraft/client/Minecraft for invalid dist DEDICATED_SERVER'), false);
});

// Detection strings live only in the rulebook. With no list handed over the reader is off; run.js hands it the
// built-in bundle's list when the chosen copy has none, so client_noise does not drop to zero.
test('no list at all turns the reader off', () => {
  useKnownIssues(null);
  assert.equal(takesItemLine('client-on-server', CLIENT_LINE), false);
});

test('a pack copy with no lists block still reads the built-in known issues', async () => {
  const { runAnalysis } = await import('./run.js');
  const { gzipSync } = await import('../vendor/fflate/fflate.esm.js');
  const copy = gzipSync(new TextEncoder().encode(JSON.stringify({ version: '99.0.0', format: 1, rules: [] })));
  const log = [CLIENT_LINE, CLIENT_LINE].join('\n');
  const result = await runAnalysis(
    { logs: [{ name: 'logs/latest.log', content: log }], crashes: [], mods: [], priorFacts: null },
    { loader: 'neoforge', rulebookCopy: { bytes: copy, version: '99.0.0' } },
  );
  const row = result.facts.optional.mod_log_errors.find((r) => r.mod_id === 'client_noise');
  assert.equal(row.total, 2);
});

test('a bad item is skipped and the rest still read', () => {
  const warn = console.warn;
  console.warn = () => {};
  try {
    useKnownIssues({ [KNOWN_ISSUES_LIST]: ['bad warning line=a(b', 'good info line=zzz'] });
  } finally {
    console.warn = warn;
  }
  assert.equal(takesLine('zzz'), true);
});

test('scanLogs carries the hits and the client_noise entry comes from them', async () => {
  const { scanLogs } = await import('./logScanner.js');
  useKnownIssues(book.lists);
  const content = [
    '[29Nov2026 12:00:00.000] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER',
    '\tat TRANSFORMER/smithingtemplateviewer@1.0/com.example.smithingtemplateviewer.client.Viewer.<clinit>(Viewer.java:12)',
    '[29Nov2026 12:00:05.000] [main/INFO]: Done (3.2s)! For help, type "help"',
  ].join('\n');
  const r = scanLogs([{ name: 'logs/latest.log', content }]);
  assert.deepEqual(r.knownIssues.map((h) => [h.id, h.mod, h.group]), [['client-on-server', 'smithingtemplateviewer', false]]);
  const noise = r.modLogErrors.find((m) => m.mod_id === 'client_noise');
  assert.equal(noise.total, 1);
  assert.deepEqual(noise.by_category, { client_on_server: 1 });
});

// MN1 task 6: a row names a mod only when it is installed; a stack frame names the mod of a client-class line.
const FRAMEWORK_FRAME = '\tat net.neoforged.fml.loading.Something.load(Something.java:1)';
const HUD_FRAME = '\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)';
const TRANSFORMER_FRAME = '\tat TRANSFORMER/examplemod@1.0/com.examplemod.client.Hud.<clinit>(Hud.java:3)';

function runInstalled(installed, lines) {
  useKnownIssues(book.lists);
  const scan = newKnownScan(installed);
  const hits = [];
  for (const l of lines) hits.push(...scan.line(l));
  hits.push(...scan.finish());
  return hits;
}

test('clientOnServerNamesModFromFrame', () => {
  const hits = runInstalled(new Set(['examplemod']), [CLIENT_LINE, FRAMEWORK_FRAME, HUD_FRAME]);
  assert.equal(hits.length, 1);
  assert.equal(hits[0].id, 'client-on-server');
  assert.equal(hits[0].mod, 'examplemod');
});

// Fix round 1 item 4: a frame that points at no installed mod makes no row that did not exist before frames were read.
test('frameModNotInstalledGivesNoRow', () => {
  const hits = runInstalled(new Set(['othermod']), [CLIENT_LINE, FRAMEWORK_FRAME, HUD_FRAME]);
  assert.equal(hits.length, 0);
});

test('unresolvedFrameDoesNotBeatALaterTransformerId', () => {
  const hits = runInstalled(new Set(['examplemod', 'othermod']), [CLIENT_LINE,
    '\tat com.unknownvendor.client.Hud.<clinit>(Hud.java:3)',
    '\tat com.examplemod.othermod.Hud.<clinit>(Hud.java:3)',
    TRANSFORMER_FRAME]);
  assert.equal(hits.length, 1);
  assert.equal(hits[0].mod, 'examplemod');
});

const DATED_CLIENT = '[29Nov2026 12:00:00.000] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER';

test('frameOfALaterRecordNamesNoMod', () => {
  const hits = runInstalled(new Set(['othermod']), [DATED_CLIENT,
    '[29Nov2026 12:00:01.000] [Server thread/ERROR]: something else broke',
    '\tat com.othermod.client.Hud.<clinit>(Hud.java:3)']);
  assert.equal(hits.length, 0);
});

test('frameInTheSameRecordStillNamesTheMod', () => {
  const hits = runInstalled(new Set(['othermod']), [DATED_CLIENT, '\tat com.othermod.client.Hud.<clinit>(Hud.java:3)']);
  assert.equal(hits[0].mod, 'othermod');
});

test('frameAfterTheWindowNamesNoMod', () => {
  const lines = [CLIENT_LINE];
  for (let i = 0; i < NEAR_LINES; i++) lines.push('\tat java.base/java.lang.Thread.run(Thread.java:' + i + ')');
  lines.push(HUD_FRAME);
  assert.equal(runInstalled(new Set(['examplemod']), lines).length, 0);
});

// Fix round 1 item 8: prose that says "at" before a word and a bracket is not a stack frame.
test('proseWithAtIsNotAFrame', () => {
  useKnownIssues(book.lists);
  const prose = '[29Nov2026 12:00:02.000] [main/ERROR]: failed at com.examplemod.Thing.run( for reasons';
  assert.equal(nearOfItem('client-on-server', prose, new Set(['examplemod'])).matched, false);
  assert.equal(nearOfItem('client-on-server', '\tat com.examplemod.Thing.run(Thing.java:1)', new Set(['examplemod'])).matched, true);
});

test('capturedIdNotInstalledIsDropped', () => {
  const hits = runInstalled(new Set(['othermod']), [CLIENT_LINE, TRANSFORMER_FRAME]);
  assert.equal(hits.length, 1);
  assert.equal(hits[0].mod, null);
});

test('capturedIdInstalledIsKept', () => {
  assert.equal(runInstalled(new Set(['examplemod']), [CLIENT_LINE, TRANSFORMER_FRAME])[0].mod, 'examplemod');
});

test('capturedIdKeptWithNoInstalledSet', () => {
  assert.equal(runInstalled(null, [CLIENT_LINE, TRANSFORMER_FRAME])[0].mod, 'examplemod');
  assert.equal(runInstalled(new Set(), [CLIENT_LINE, TRANSFORMER_FRAME])[0].mod, 'examplemod');
});

test('plainFrameIgnoredWithNoInstalledSet', () => {
  const hits = runInstalled(null, [CLIENT_LINE, '\tat com.othermod.client.Hud.<clinit>(Hud.java:3)', TRANSFORMER_FRAME]);
  assert.equal(hits[0].mod, 'examplemod');
});

test('frameWithTwoInstalledModsNamesNone', () => {
  useKnownIssues(book.lists);
  const near = nearOfItem('client-on-server', '\tat com.examplemod.othermod.Hud.<clinit>(Hud.java:3)', new Set(['examplemod', 'othermod']));
  assert.equal(near.matched, false, 'an ambiguous frame ends nothing');
  assert.equal(near.mod, null);
});

// Fix round 3 N1: a [HH:MM:SS] [thread/LEVEL] line starts a record too.
test('timeOnlyRecordEndsTheWait', () => {
  const hits = runInstalled(new Set(['othermod']), [CLIENT_LINE,
    '[12:00:05] [main/ERROR]: other',
    '	at com.othermod.X.y(X.java:1)']);
  assert.equal(hits.length, 0);
});

test('timeOnlyRecordWithMillisEndsTheWait', () => {
  const hits = runInstalled(new Set(['othermod']), [CLIENT_LINE,
    '[12:00:05.123] [Server thread/INFO]: other',
    '	at com.othermod.X.y(X.java:1)']);
  assert.equal(hits.length, 0);
});

test('timeOnlyFrameDirectlyAfterTheClientLineStillNamesTheMod', () => {
  const hits = runInstalled(new Set(['examplemod']), [CLIENT_LINE, HUD_FRAME]);
  assert.equal(hits[0].mod, 'examplemod');
});

test('benign native fallback libflite.so skips missing-system-library while libXrender.so.1 still fires', () => {
  useKnownIssues(book.lists);
  const libfliteHits = runScan([
    '[12:00:11] [Server thread/WARN] [mojang/NarratorLinux]: Exception in thread "Server thread" java.lang.UnsatisfiedLinkError: /usr/lib/libflite.so: libflite.so: cannot open shared object file: No such file or directory',
  ]);
  assert.equal(libfliteHits.some((h) => h.id === 'missing-system-library'), false);

  const realHits = runScan([
    '[12:00:11] [Server thread/ERROR] [net.minecraft.server.Main/]: Exception in thread "Server thread" java.lang.UnsatisfiedLinkError: /usr/lib/jvm/java-21/lib/libawt_xawt.so: libXrender.so.1: cannot open shared object file: No such file or directory',
  ]);
  assert.equal(realHits.some((h) => h.id === 'missing-system-library'), true);
});

test('reflection getDeclaredMethods stops client-on-server before lithium and caughtOwner resolves cable_facades across 3 vanilla frames', () => {
  useKnownIssues(book.lists);
  const reflHits = runInstalled(new Set(['lithium']), [
    '[19:46:42] [Server thread/ERROR] [ne.ne.fm.co.as.RuntimeDistCleaner/DISTXFORM]: Attempted to load class net/minecraft/client/gui/GuiGraphics for invalid dist DEDICATED_SERVER',
    '\tat MC-BOOTSTRAP/fml_loader@4.0.45/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)',
    '\tat java.base/java.lang.Class.getDeclaredMethods(Class.java:2676)',
    '\tat TRANSFORMER/lithium@0.15.4+mc1.21.1/net.caffeinemc.mods.lithium.common.util.ReflectionUtil.hasMethodOverride(ReflectionUtil.java:46)',
  ]);
  assert.equal(reflHits.some((h) => h.mod === 'lithium'), false);

  const cableHits = runInstalled(new Set(['cable_facades', 'malum']), [
    '[21:11:53] [Server thread/ERROR] [minecraft/ServerPacketListener]: Failed to handle packet net.minecraft.network.protocol.game.ServerboundUseItemOnPacket@2f13567a, suppressing error',
    'java.lang.RuntimeException: Attempted to load class com/mojang/blaze3d/vertex/VertexConsumer for invalid dist DEDICATED_SERVER',
    '\tat MC-BOOTSTRAP/fml_loader@4.0.42/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase.getShape(BlockBehaviour.java:600)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.BlockGetter.clip(BlockGetter.java:100)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.item.BlockItem.useOn(BlockItem.java:60)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.handler$bpm000$cable_facades$checkFacadeOcclusion(Level.java:900)',
    '\tat TRANSFORMER/malum@1.6.5/com.sammy.malum.common.block.curiosities.totem.anchor.RiteAnchorBlock.getStateForPlacement(RiteAnchorBlock.java:40)',
    '\tat java.base/java.lang.Thread.run(Thread.java:1583)',
    '[21:11:54] [Server thread/INFO] [minecraft/MinecraftServer]: Done',
  ]);
  assert.equal(cableHits.some((h) => h.id === 'handler-error' && h.mod === 'cable_facades'), true);
});

// Batch B (B11): list rows that used to false-hit. The same lines are checked in Java LogKnownIssuesTest.
function rowOf(list, prefix) {
  const row = (book.lists[list] || []).find((i) => i.startsWith(prefix));
  assert.ok(row, `${list} has no row ${prefix}`);
  return row;
}

test('fatal line needs a mod name before requires', () => {
  const re = new RegExp(rowOf('list.log.fatal_lines', 'regex \\bMod').slice('regex '.length));
  assert.ok(re.test('Mod examplemod requires neoforge 21.1.200 or above'));
  assert.ok(!re.test('This option requires Java 21 or above'));
});

test('registry_missing shape ignores urls', () => {
  const re = new RegExp(rowOf('list.log.mod_errors', 'registry_missing regex-exact').slice('registry_missing regex-exact '.length));
  assert.equal(re.exec('Unknown registry key examplemod:iron_gear in data file')[1], 'examplemod');
  assert.ok(!re.test('See https://example.com/x for details'));
});

test('tech mod rows need their own logger', () => {
  const kube = new RegExp(rowOf('list.log.tech_mod_errors', 'kubejs_script').slice('kubejs_script '.length).replace(' error,exception', ''));
  assert.ok(kube.test('[12:00:01] [Server thread/ERROR] [KubeJS Server/]: Error occurred while handling event'));
  assert.ok(!kube.test('[12:00:01] [Server thread/INFO] [KubeJS Server/]: Loaded 5/5 KubeJS server scripts with 0 errors'));
});
