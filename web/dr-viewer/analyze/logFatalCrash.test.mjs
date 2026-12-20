import { test } from 'node:test';
import assert from 'node:assert/strict';
import { useFatalLines, fatalCrashRow } from './logFatalCrash.js';
import { useModListLines } from './logModList.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';
import { readFileSync } from 'node:fs';

const START = '[28Nov2026 10:00:00.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21';
const DEP = '[28Nov2026 10:00:01.100] [main/ERROR] [FMLLoader/]: Mod examplemod requires azurelib 2.3.0 or above';
const DEP2 = '[28Nov2026 10:00:01.101] [main/ERROR] [FMLLoader/]: Currently, azurelib is 2.0.1';
const STOP = '[28Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server';
const DONE = '[28Nov2026 10:00:20.000] [Server thread/INFO] [minecraft/DedicatedServer]: Done (12.3s)! For help, type "help"';

// The list comes from the built-in rulebook, never from this file.
const book = await loadBuiltinBundle();
useFatalLines(book.lists);
useModListLines(book.lists);

test('a fatal line and no crash report raises the row', () => {
  const row = fatalCrashRow([START, DEP, DEP2, STOP], false);
  assert.ok(row);
  assert.equal(row.source, 'latest_log');
  assert.match(row.log_excerpt, /azurelib is 2\.0\.1/);
  assert.equal(row.primary_mod_id, 'examplemod');
});

test('a crash report already present means no second row', () => {
  assert.equal(fatalCrashRow([START, DEP, STOP], true), null);
  // Control (MN1 B2): the same lines with no report present are a crash, so the null above comes from the flag.
  assert.ok(fatalCrashRow([START, DEP, STOP], false));
});

test('no fatal line raises nothing', () => {
  assert.equal(fatalCrashRow([START, STOP], false), null);
});

const ANNOUNCE = '[28Nov2026 10:00:03.000] [main/FATAL] [net.minecraft.server.Main/]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000';

test('the crash report announcement alone is not a fatal line', () => {
  const err = '[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: Failed to start the server';
  assert.equal(fatalCrashRow([START, err, ANNOUNCE, STOP], false), null);
});

test('another FATAL line still raises the row', () => {
  const fatal = '[28Nov2026 10:00:03.000] [main/FATAL] [net.minecraft.server.Main/]: Failed to start the server';
  assert.ok(fatalCrashRow([START, fatal, ANNOUNCE, STOP], false));
});

test('a boot that reached Done raises nothing', () => {
  assert.equal(fatalCrashRow([START, DEP, DONE, STOP], false), null);
});

test('a fatal line from an older boot does not raise', () => {
  const second = START.replace('10:00:00', '11:00:00');
  assert.equal(fatalCrashRow([START, DEP, STOP, second, STOP], false), null);
});

test('only the latest boot window supplies the fatal line', () => {
  const second = START.replace('10:00:00', '11:00:00');
  const row = fatalCrashRow([START, STOP, second, DEP, STOP], false);
  assert.ok(row);
  assert.match(row.file, /^latest-\d{8}-\d{6}\.log$/);
});

test('without a list the check is off', () => {
  useFatalLines(null);
  assert.equal(fatalCrashRow([START, DEP, STOP], false), null);
  useFatalLines(book.lists);
});

// I5: the row ends up in facts.json, so no raw address, user folder or UUID may stay in it.
test('row fields are redacted like the Java twin', () => {
  const line = '[28Nov2026 10:00:01.100] [main/ERROR] [FMLLoader/]: Mod examplemod requires azurelib 2.3.0 or above'
    + ' at 203.0.113.7 in C:\\Users\\someone\\mods';
  const user = '[28Nov2026 10:00:01.200] [main/INFO] [minecraft/Minecraft]: Setting user: Someone';
  const row = fatalCrashRow([START, line, user, STOP], false);
  assert.ok(row);
  for (const k of ['quote', 'summary', 'description', 'exception', 'log_excerpt']) {
    assert.ok(!row[k].includes('203.0.113.7'), `${k}: ${row[k]}`);
    assert.ok(!/someone/i.test(row[k].split('\n')[0]), `${k}: ${row[k]}`);
  }
  assert.match(row.log_excerpt, /\[IP_REDACTED\]/);
  assert.match(row.log_excerpt, /C:\\Users\\\[USER\]\\mods/);
  assert.equal(row.primary_mod_id, 'examplemod');
});

// I7: only a report written during this boot hides the row.
const BOOT_START_SEC = Date.parse(new Date(2026, 10, 28, 10, 0, 0).toISOString()) / 1000;

test('an older report does not hide a later failed boot', () => {
  const row = fatalCrashRow([START, DEP, DEP2, STOP], true, { reportMtimes: [BOOT_START_SEC - 7200] });
  assert.ok(row);
});

test('a report from this boot hides the row', () => {
  assert.equal(fatalCrashRow([START, DEP, DEP2, STOP], true, { reportMtimes: [BOOT_START_SEC + 5] }), null);
});

test('without report times the old yes/no answer stands', () => {
  assert.equal(fatalCrashRow([START, DEP, DEP2, STOP], true), null);
});

// LL3 Task 2: log-only crash mod naming. The cases are shared with the Java LogFatalCrashTest.
const modCases = JSON.parse(readFileSync(new URL('../../../samples/rulebook-conformance/log-only-crash-mods.json', import.meta.url), 'utf8')).cases;

for (const c of modCases) {
  test(`log-only crash mod naming: ${c.id}`, () => {
    const row = fatalCrashRow(c.lines, false);
    assert.ok(row);
    assert.equal(row.primary_mod_id ?? null, c.expect);
  });
}

test('an installed set given by the caller wins over the log list', () => {
  const c = modCases.find((x) => x.id === 'frameModNamedWhenInstalled');
  const row = fatalCrashRow(c.lines, false, { installed: new Set(['alpha']) });
  assert.equal(row.primary_mod_id, undefined);
});

// LL3 Task 3: the announcement line takes the exception text from the boot window above it.
const withAnnounce = { 'list.log.fatal_lines': ['announce regex /FATAL\].*Preparing crash report', 'regex ModLoadingException'] };
const EXC = '[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: java.lang.IllegalStateException: Bad thing';
const AT = '\tat java.base/java.lang.Thread.run(Thread.java:1)';

test('announceLineTakesExceptionAbove', () => {
  useFatalLines(withAnnounce);
  const row = fatalCrashRow([START, EXC, AT, AT, ANNOUNCE, STOP], false);
  useFatalLines(book.lists);
  assert.equal(row.exception, 'java.lang.IllegalStateException: Bad thing');
  assert.equal(row.description, 'java.lang.IllegalStateException: Bad thing');
  assert.match(row.quote, /\[main\/FATAL\].*Preparing crash report/);
});

test('announceWithNoExceptionKeepsToday', () => {
  useFatalLines(withAnnounce);
  const info = '[28Nov2026 10:00:02.900] [main/INFO] [net.minecraft.server.Main/]: Loading things';
  const row = fatalCrashRow([START, info, ANNOUNCE, STOP], false);
  // Control (MN1 B2): the same window with an exception in it uses that exception. With the scan off this fails.
  const withExc = fatalCrashRow([START, EXC, info, ANNOUNCE, STOP], false);
  useFatalLines(book.lists);
  assert.match(row.exception, /^Preparing crash report/);
  assert.equal(withExc.exception, 'java.lang.IllegalStateException: Bad thing');
});

// In JS the live guard here is the window cut: fatalCrashRow starts the boot at the last "ModLauncher starting"
// line, so an exception before it is never in the window. The stop inside exceptionAbove cannot be reached through
// fatalCrashRow with an exception above it. The Java twin tests that stop directly (fromBootWindow takes the
// whole list), and the window cut has its own test: 'a fatal line from an older boot does not raise'.
test('exceptionInEarlierBootNotUsed', () => {
  useFatalLines(withAnnounce);
  const row = fatalCrashRow([EXC, AT, START, ANNOUNCE, STOP], false);
  // Control (MN1 B2): with no boot start between, the same exception is used, so the boot start is what kept it out.
  const sameBoot = fatalCrashRow([EXC, AT, ANNOUNCE, STOP], false);
  useFatalLines(book.lists);
  assert.match(row.exception, /^Preparing crash report/);
  assert.equal(sameBoot.exception, 'java.lang.IllegalStateException: Bad thing');
});

// M9: a log-only crash row carries the time of the last log line (the Java twin uses the file's mtime), not the
// time the viewer happened to run or the bundle was made.
test('fatalRowTimeIsLastLogTime', () => {
  const last = new Date('2026-11-28T10:00:30.000Z').toISOString();
  const now = '2026-11-29T00:00:00.000Z';
  // A fatal line with no time of its own takes the time of the last log line, never the bundle time.
  const bare = '[main/ERROR] [FMLLoader/]: Mod examplemod requires azurelib 2.3.0 or above';
  const row = fatalCrashRow([START, bare, STOP], false, { lastLogTime: last, now });
  assert.ok(row);
  assert.equal(row.time, last);
  // A fatal line that has its own time keeps it.
  const timed = fatalCrashRow([START, DEP, STOP], false, { lastLogTime: last, now });
  assert.equal(timed.time, new Date('2026-11-28T10:00:01.100').toISOString());
});

test('fatalRowTimeFallsBackToNow', () => {
  const now = '2026-11-29T00:00:00.000Z';
  const bare = '[main/ERROR] [FMLLoader/]: Mod examplemod requires azurelib 2.3.0 or above';
  const row = fatalCrashRow([START, bare, STOP], false, { now });
  assert.equal(row.time, now);
});

// LL3 task 12: the mod a fatal line names is a 'mod=' item of the same list, not a pattern in this file.
test('the named mod comes from the mod= item', () => {
  const lists = book.lists;
  const edited = { ...lists, [FATAL_LIST_NAME]: lists[FATAL_LIST_NAME].map((x) => (x.startsWith('mod=') ? 'mod=unrelated ([a-z]+)' : x)) };
  try {
    useFatalLines(edited);
    const row = fatalCrashRow([START, DEP, DEP2, STOP], false);
    assert.ok(row);
    assert.equal(row.primary_mod_id, undefined);
    // A mod= item with no group, or a bad pattern, is skipped; with none left the built-in item is kept.
    useFatalLines({ ...lists, [FATAL_LIST_NAME]: [...lists[FATAL_LIST_NAME].filter((x) => !x.startsWith('mod=')), 'mod=no group here', 'mod=a(b'] });
    assert.equal(fatalCrashRow([START, DEP, DEP2, STOP], false).primary_mod_id, 'examplemod');
  } finally {
    useFatalLines(lists);
  }
  assert.equal(fatalCrashRow([START, DEP, DEP2, STOP], false).primary_mod_id, 'examplemod');
});
const FATAL_LIST_NAME = 'list.log.fatal_lines';

// LL3 task 12 fix round 1: a list with no mod= item keeps the built-in ones, as the Java twin does.
test('a list with no mod= item still names the mod through the built-in item', () => {
  const lists = book.lists;
  try {
    useFatalLines({ ...lists, [FATAL_LIST_NAME]: lists[FATAL_LIST_NAME].filter((x) => !x.startsWith('mod=')) });
    assert.equal(fatalCrashRow([START, DEP, DEP2, STOP], false).primary_mod_id, 'examplemod');
    useFatalLines({ [FATAL_LIST_NAME]: ['regex Mod loading has failed', 'regex requires'] });
    assert.equal(fatalCrashRow([START, DEP, DEP2, STOP], false).primary_mod_id, 'examplemod');
  } finally {
    useFatalLines(lists);
  }
});

// LL3 Task 16a: the built-in list has an announce item that needs an exception above it.
test('builtinAnnounceTakesExceptionAbove', () => {
  const err = '[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: java.lang.IllegalStateException: test';
  const row = fatalCrashRow([START, err, AT, ANNOUNCE, STOP], false);
  assert.ok(row);
  assert.ok(row.exception.startsWith('java.lang.IllegalStateException'), row.exception);
});

test('builtinAnnounceWithNoExceptionGivesNoRow', () => {
  const info = '[28Nov2026 10:00:02.900] [main/INFO] [net.minecraft.server.Main/]: Loading things';
  assert.equal(fatalCrashRow([START, info, ANNOUNCE, STOP], false), null);
  assert.equal(fatalCrashRow([START, ANNOUNCE, STOP], false), null);
});

test('builtinAnnounceWithReportPresentGivesNoRow', () => {
  const err = '[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: java.lang.IllegalStateException: test';
  assert.equal(fatalCrashRow([START, err, ANNOUNCE, STOP], true), null);
  // Control (MN1 B2): the same window with no report present is a crash.
  assert.ok(fatalCrashRow([START, err, ANNOUNCE, STOP], false));
});

// LL3 Task 16a fix round 1: only an ERROR or FATAL entry counts, and only within the scan size.
const WARN_EXC = '[28Nov2026 10:00:01.000] [main/WARN] [net.minecraft.server.Main/]: java.lang.RuntimeException: old';
const REAL_EXC = '[28Nov2026 10:00:02.900] [main/ERROR] [net.minecraft.server.Main/]: java.lang.IllegalStateException: real';
const FILLER = '[28Nov2026 10:00:02.000] [main/INFO] [net.minecraft.server.Main/]: Loading';

test('builtinAnnounceIgnoresWarnException', () => {
  assert.equal(fatalCrashRow([START, WARN_EXC, AT, FILLER, ANNOUNCE, STOP], false), null);
});

test('builtinAnnouncePrefersErrorOverEarlierWarn', () => {
  const row = fatalCrashRow([START, WARN_EXC, AT, FILLER, REAL_EXC, AT, ANNOUNCE, STOP], false);
  assert.ok(row);
  assert.ok(row.exception.startsWith('java.lang.IllegalStateException'), row.exception);
});

test('builtinAnnounceIgnoresExceptionBeyondScanSize', () => {
  const lines = [START, REAL_EXC, ...Array(250).fill(FILLER), ANNOUNCE, STOP];
  assert.equal(fatalCrashRow(lines, false), null);
});

// LL3 final review I1: an exception line with no leveled line above it gives no row, the same as Java.
test('builtinAnnounceWithUnleveledExceptionDoesNotThrow', () => {
  assert.equal(fatalCrashRow([START, 'java.lang.IllegalStateException: bare', ANNOUNCE, STOP], false), null);
});

// LL4 task 10 round 4: a frame with no TRANSFORMER id names none, whatever hint its package has.
test('a namespace hint names no mod of a plain frame', async () => {
  const { useNamespaces } = await import('./modResolver.js');
  useFatalLines(book.lists);
  useNamespaces({ 'list.frames.namespaces': ['examplevendor examplemod'], 'list.mods.library': [] });
  try {
    const lines = [START, '[28Nov2026 10:00:02.000] [main/ERROR] [FMLLoader/]: ModLoadingException: failed during setup',
      '\tat dev.examplevendor.core.X.run(X.java:5)'];
    const row = fatalCrashRow(lines, false, { installed: new Set(['examplemod']) });
    assert.equal(row.primary_mod_id ?? null, null);
  } finally {
    useNamespaces(book.lists);
  }
});

// LL5 Task 8 (Patch 12): twin of LogFatalCrashTest panel and RuntimeDistCleaner cases.
test('a host panel [Error]/[Fatal] boot with a crash announcement raises the row', () => {
  const lines = [START,
    '13:15:19  [Error] [net.neoforged.fml.ModContainer/LOADING]: Caught exception during event net.neoforged.neoforge.registries.RegisterEvent@7b267d24 dispatch for modid examplemod',
    'java.lang.RuntimeException: Attempted to load class net/minecraft/client/particle/Particle for invalid dist DEDICATED_SERVER',
    'at MC-BOOTSTRAP/fml_loader@4.0.18/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)',
    '13:15:20  [Fatal] [net.neoforged.neoforge.server.loading.ServerModLoader/]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000'];
  const row = fatalCrashRow(lines, false);
  assert.ok(row);
  assert.match(row.exception, /invalid dist DEDICATED_SERVER/);
});

test('a loader event entry then Stopping server with no Done is a stop row; reaching Done is not', () => {
  const caught = '[28Nov2026 10:00:05.000] [main/ERROR] [net.neoforged.fml.ModContainer/LOADING]: Caught exception during event net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent@1a2b3c dispatch for modid examplemod';
  const stack = ['java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER',
    '\tat MC-BOOTSTRAP/fml_loader@4.0.24/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)',
    '\tat TRANSFORMER/examplemod@1.0/com.example.examplemod.ExampleMod.setup(ExampleMod.java:20)'];
  const row = fatalCrashRow([START, caught, ...stack, STOP], false);
  assert.ok(row);
  assert.match(row.exception, /invalid dist DEDICATED_SERVER/);
  assert.equal(fatalCrashRow([START, caught, ...stack, DONE], false), null);
});
