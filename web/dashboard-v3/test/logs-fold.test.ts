import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireLogsContent } from '../src/api/wire.gen';
import { parseMcLog } from '../src/pages/logs/parseLog';
import {
  buildDisplayItems,
  dayLabel,
  entriesLabel,
  errorItemKeys,
  foldCountLabel,
  foldStack,
  isChattyInfo,
  levelTag,
  serverMarker,
  shortLoggerName,
  stepErrorIndex,
} from '../src/pages/logs/fold';
import { buildLogsView } from '../src/pages/logs/view';

const amp = JSON.parse(
  readFileSync(new URL('../mock/fixtures/logs-content-amp.json', import.meta.url), 'utf8'),
) as WireLogsContent;

function viewOf(content: string, order: 'oldest' | 'newest' = 'oldest') {
  const parsed = parseMcLog(content);
  return buildLogsView({
    entries: parsed.entries,
    level: 'all',
    thread: 'all',
    query: '',
    regex: false,
    order,
    file: 'latest.log',
    matchIndex: 0,
  });
}

test('entriesLabel says entries first and the server line count in brackets', () => {
  assert.equal(entriesLabel(336, 500), '336 entries (500 lines)');
  assert.equal(entriesLabel(1, 3), '1 entry (3 lines)');
  assert.equal(entriesLabel(1, 1), '1 entry (1 line)');
  assert.equal(entriesLabel(0, 0), '0 entries (0 lines)');
});

test('shortLoggerName keeps the last dotted part and the marker', () => {
  assert.equal(shortLoggerName('com.railwayteam.railways.Railways'), 'Railways');
  assert.equal(shortLoggerName('net.neoforged.fml.loading.moddiscovery.ModDiscoverer/SCAN'), 'ModDiscoverer/SCAN');
  assert.equal(shortLoggerName('spark'), 'spark');
  assert.equal(shortLoggerName('Railways'), 'Railways');
  assert.equal(shortLoggerName(undefined), '');
  assert.equal(shortLoggerName('a.b.'), 'b');
});

test('parseMcLog reads the day from dated headers and leaves it empty on clock-only ones', () => {
  const p = parseMcLog(
    [
      '[13Dec2026 23:58:00.402] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: a',
      '[2026-12-14 00:01:02] [Server thread/INFO]: b',
      '[21:30:12] [Server thread/INFO]: c',
    ].join('\n'),
  );
  assert.deepEqual(
    p.entries.map((e) => e.day),
    ['2026-12-13', '2026-12-14', undefined],
  );
  assert.equal(p.entries[0]!.timeShort, '23:58:00');
});

test('dayLabel names the weekday, day and month', () => {
  assert.equal(dayLabel('2026-12-13'), 'Sun 13 Dec');
  assert.equal(dayLabel('2026-12-14'), 'Mon 14 Dec');
});

test('serverMarker finds start and stop lines', () => {
  assert.equal(serverMarker('Starting minecraft server version 1.21.1'), 'start');
  assert.equal(serverMarker('Stopping server'), 'stop');
  assert.equal(serverMarker('Stopping the server'), 'stop');
  assert.equal(serverMarker('Stopping thing 7'), null);
  assert.equal(serverMarker('<Kestrel_> Stopping server soon'), null);
});

test('levelTag tags warn and error only', () => {
  assert.equal(levelTag('ERROR'), 'ERROR');
  assert.equal(levelTag('FATAL'), 'FATAL');
  assert.equal(levelTag('WARN'), 'WARN');
  assert.equal(levelTag('INFO'), '');
  assert.equal(levelTag('DEBUG'), 'DEBUG');
});

test('isChattyInfo quiets startup noise but not chat or warnings', () => {
  const base = { isChat: false, logger: undefined as string | undefined, thread: 'Server thread' };
  assert.equal(isChattyInfo({ ...base, level: 'INFO', logger: 'net.neoforged.fml.loading.moddiscovery.ModDiscoverer/SCAN' }), true);
  assert.equal(isChattyInfo({ ...base, level: 'INFO', thread: 'modloading-worker-0' }), true);
  assert.equal(isChattyInfo({ ...base, level: 'INFO', isChat: true }), false);
  assert.equal(isChattyInfo({ ...base, level: 'WARN', thread: 'modloading-worker-0' }), false);
  assert.equal(isChattyInfo({ ...base, level: 'INFO' }), false);
});

test('buildDisplayItems folds consecutive identical lines into one row with a count', () => {
  const v = viewOf(
    [
      '[10:00:00] [Server thread/WARN] [x.Foo/]: same',
      '[10:00:01] [Server thread/WARN] [x.Foo/]: same',
      '[10:00:02] [Server thread/WARN] [x.Foo/]: same',
      '[10:00:03] [Server thread/INFO]: other',
      '[10:00:04] [Server thread/WARN] [x.Foo/]: same',
    ].join('\n'),
  );
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  const rows = items.filter((i) => i.kind === 'row');
  assert.equal(rows.length, 3);
  assert.equal(rows[0]!.kind === 'row' && rows[0]!.count, 3);
  assert.deepEqual(rows[0]!.kind === 'row' && rows[0]!.times, ['10:00:00', '10:00:01', '10:00:02']);
  assert.equal(rows[2]!.kind === 'row' && rows[2]!.count, 1);

  const unfolded = buildDisplayItems(v.rows, { fold: false, order: 'oldest' });
  assert.equal(unfolded.filter((i) => i.kind === 'row').length, 5);
});

test('identical headers with different stack traces do not fold', () => {
  const v = viewOf(
    [
      '[10:00:00] [Server thread/ERROR]: boom',
      'java.lang.IllegalStateException: a',
      '\tat x.A.run(A.java:1)',
      '[10:00:01] [Server thread/ERROR]: boom',
      'java.lang.IllegalStateException: b',
      '\tat x.A.run(A.java:1)',
    ].join('\n'),
  );
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  assert.equal(items.filter((i) => i.kind === 'row').length, 2);
});

test('buildDisplayItems puts a day divider where the day changes and one at the top', () => {
  const v = viewOf(
    [
      '[13Dec2026 23:59:58.000] [Server thread/INFO]: a',
      '[14Dec2026 00:00:02.000] [Server thread/INFO]: b',
      '[14Dec2026 00:00:03.000] [Server thread/INFO]: c',
    ].join('\n'),
  );
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  const labels = items.filter((i) => i.kind === 'divider').map((d) => d.kind === 'divider' && d.label);
  assert.deepEqual(labels, ['Sun 13 Dec', 'Mon 14 Dec']);
  assert.equal(items[0]!.kind, 'divider');
  assert.equal(items[2]!.kind, 'divider');
});

test('no day divider when the log has only clock times', () => {
  const v = viewOf('[21:30:12] [Server thread/INFO]: a\n[21:30:13] [Server thread/INFO]: b');
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  assert.equal(items.filter((i) => i.kind === 'divider').length, 0);
});

test('buildDisplayItems marks server stop and start', () => {
  const v = viewOf(
    [
      '[10:15:48] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Stopping server',
      '[10:16:31] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Starting minecraft server version 1.21.1',
    ].join('\n'),
  );
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  assert.deepEqual(
    items.filter((i) => i.kind === 'divider').map((d) => d.kind === 'divider' && d.tone),
    ['stop', 'start'],
  );
  assert.equal(items[0]!.kind, 'divider');
});

test('newest-first keeps each divider on the older side of its line', () => {
  const v = viewOf(
    ['[10:15:48] [Server thread/INFO]: Stopping server', '[10:16:31] [Server thread/INFO]: after'].join('\n'),
    'newest',
  );
  const items = buildDisplayItems(v.rows, { fold: true, order: 'newest' });
  assert.deepEqual(items.map((i) => i.kind), ['row', 'row', 'divider']);
});

test('foldStack keeps the exception line and the first mod frame, and counts the rest', () => {
  const lines = [
    'java.lang.UnsatisfiedLinkError: no powergridNative7 in java.library.path',
    '\tat java.base/java.lang.ClassLoader.loadLibrary(ClassLoader.java:2458) ~[?:?]',
    '\tat java.base/java.lang.System.loadLibrary(System.java:2064) ~[?:?]',
    '\tat TRANSFORMER/powergrid@0.6.2/org.patryk3211.powergrid.electricity.sim.solver.NativeMNA.tryLoad(NativeMNA.java:69) ~[powergrid-mc1.21.1-0.6.2.jar%23334!/:?]',
    '\tat TRANSFORMER/powergrid@0.6.2/org.patryk3211.powergrid.PowerGrid.init(PowerGrid.java:87) ~[powergrid-mc1.21.1-0.6.2.jar%23334!/:?]',
    '\tat MC-BOOTSTRAP/fml_loader@4.0.45/net.neoforged.fml.ModLoader.lambda$constructMods$3(ModLoader.java:153) ~[loader-4.0.45.jar%2359!/:4.0]',
  ];
  const f = foldStack(lines);
  assert.equal(f.total, 6);
  assert.equal(f.foldable, true);
  assert.equal(f.shown.length, 2);
  assert.equal(f.shown[0]!.text, lines[0]);
  assert.equal(f.shown[1]!.text, lines[3]);
  assert.equal(f.shown[1]!.kind, 'mod');
  assert.equal(f.mod, 'powergrid');
  assert.equal(f.hidden, 4);
  assert.equal(f.showAllLabel, 'Show all 6 lines');
});

test('foldStack names a mod from a plain package and from the jar name', () => {
  const plain = foldStack([
    'java.lang.IllegalStateException: Contraption controller has no assembled contraption',
    '  at com.simibubi.create.content.contraptions.actors.trainControls.ControlsBlockEntity.tick(ControlsBlockEntity.java:88)',
    '  at net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity.tick(LevelChunk.java:1042)',
    '  ... 12 more',
  ]);
  assert.equal(plain.mod, 'create');
  assert.equal(plain.shown[1]!.kind, 'mod');

  const jar = foldStack([
    'java.lang.NullPointerException',
    '\tat com.example.weird.Thing.go(Thing.java:1) ~[cool-mod-1.2.3.jar%231!/:?]',
    '\tat net.minecraft.Foo.bar(Foo.java:2)',
  ]);
  assert.equal(jar.mod, 'cool-mod');
});

test('foldStack resolves a mod id to a display name when the caller has one', () => {
  const f = foldStack(
    ['x', '\tat TRANSFORMER/powergrid@0.6.2/org.patryk3211.powergrid.PowerGrid.init(PowerGrid.java:87)', '\tat a.b.C.d(C.java:1)'],
    (id) => (id === 'powergrid' ? 'Create: Power Grid' : id),
  );
  assert.equal(f.mod, 'Create: Power Grid');
});

test('foldStack without a mod frame shows the first frame and does not fold short traces', () => {
  const f = foldStack([
    'net.minecraft.commands.CommandRuntimeException: No player was found',
    '  at net.minecraft.commands.arguments.EntityArgument.getPlayer(EntityArgument.java:79)',
    '  ... 8 more',
  ]);
  assert.equal(f.mod, undefined);
  assert.equal(f.shown.length, 2);
  assert.equal(f.shown[1]!.kind, 'frame');
  assert.equal(f.hidden, 1);

  const tiny = foldStack(['java.lang.Error', '\tat a.b.C.d(C.java:1)']);
  assert.equal(tiny.foldable, false);
  assert.equal(tiny.hidden, 0);
});

test('stepErrorIndex walks forward and back and wraps', () => {
  assert.equal(stepErrorIndex(null, 1, 4), 0);
  assert.equal(stepErrorIndex(null, -1, 4), 3);
  assert.equal(stepErrorIndex(3, 1, 4), 0);
  assert.equal(stepErrorIndex(0, -1, 4), 3);
  assert.equal(stepErrorIndex(1, 1, 4), 2);
  assert.equal(stepErrorIndex(2, 1, 0), 0);
});

test('errorItemKeys lists error rows in display order, skipping dividers and warnings', () => {
  const v = viewOf(
    [
      '[10:00:00] [Server thread/INFO]: ok',
      '[10:00:01] [Server thread/ERROR]: bad',
      '[10:00:02] [Server thread/WARN]: meh',
      '[10:00:03] [Server thread/INFO]: Stopping server',
      '[10:00:04] [Server thread/FATAL]: worse',
    ].join('\n'),
  );
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  const keys = errorItemKeys(items);
  assert.equal(keys.length, 2);
  assert.ok(keys.every((k) => typeof k === 'string'));
});

test('the AMP sample folds: repeats, a Powergrid trace, a stop and a start', () => {
  const v = viewOf(amp.content);
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  const tones = items.filter((i) => i.kind === 'divider').map((d) => d.kind === 'divider' && d.tone);
  assert.ok(tones.includes('day'));
  assert.ok(tones.includes('start'));
  assert.ok(tones.includes('stop'));
  const sable = items.find((i) => i.kind === 'row' && i.row.message.startsWith('Saving sub-levels'));
  assert.ok(sable && sable.kind === 'row' && sable.count === 4);
  const power = v.rows.find((r) => r.message.startsWith('Native backend failed'));
  assert.ok(power?.hasStack);
  assert.equal(foldStack(power!.lines.slice(1)).mod, 'powergrid');
  assert.ok(items.filter((i) => i.kind === 'row').length < v.rows.length);
});

test('50,000 lines parse, build and fold in a sensible time', () => {
  const lines: string[] = [];
  let n = 0;
  while (lines.length < 50_000) {
    const t = `[14Dec2026 ${String(8 + Math.floor(n / 3600) % 12).padStart(2, '0')}:${String(Math.floor(n / 60) % 60).padStart(2, '0')}:${String(n % 60).padStart(2, '0')}.000]`;
    if (n % 500 === 0) {
      lines.push(`${t} [Worker-Main-3/ERROR] [org.patryk3211.powergrid.PowerGrid/]: Native backend failed to load.`);
      lines.push('java.lang.UnsatisfiedLinkError: no powergridNative7');
      for (let k = 0; k < 20; k++) {
        lines.push(`\tat TRANSFORMER/powergrid@0.6.2/org.patryk3211.powergrid.Cls${k}.run(Cls.java:${k}) ~[powergrid-0.6.2.jar%23334!/:?]`);
      }
    } else if (n % 7 === 0) {
      lines.push(`${t} [Server thread/INFO] [dev.ryanhcode.sable.Sable/]: Saving sub-levels for level 'x'`);
    } else {
      lines.push(`${t} [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Line number ${n}`);
    }
    n++;
  }
  const content = lines.join('\n');
  const t0 = performance.now();
  const parsed = parseMcLog(content);
  const view = buildLogsView({
    entries: parsed.entries,
    level: 'all',
    thread: 'all',
    query: '',
    regex: false,
    order: 'oldest',
    file: 'latest.log',
    matchIndex: 0,
  });
  const items = buildDisplayItems(view.rows, { fold: true, order: 'oldest' });
  const errs = errorItemKeys(items);
  for (const r of view.rows) if (r.hasStack) foldStack(r.lines.slice(1));
  const ms = performance.now() - t0;
  assert.ok(parsed.lineCount >= 50_000);
  assert.ok(items.length > 0 && errs.length > 0);
  assert.ok(ms < 3000, `took ${Math.round(ms)} ms`);
});

// 15 Dec 2026, maintainer: fold exact repeats only. Similar-folding merged "Loading mod A" with "Loading mod B".
test('foldCountLabel is just the count', () => {
  assert.equal(foldCountLabel(4), '×4');
});

test('the AMP Railways registry-key lines stay separate rows, exact repeats still fold', () => {
  const v = viewOf(amp.content);
  const keyRows = v.rows.filter((r) => r.message.includes('Unknown registry key'));
  assert.ok(keyRows.length >= 30, `fixture has ${keyRows.length} such lines`);
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' });
  const shown = items.filter((i) => i.kind === 'row' && i.row.message.includes('Unknown registry key'));
  const distinct = new Set(keyRows.map((r) => r.level + '|' + r.logger + '|' + r.message)).size;
  assert.equal(shown.length, distinct);
  const sable = items.find((i) => i.kind === 'row' && i.row.message.startsWith('Saving sub-levels'));
  assert.ok(sable && sable.kind === 'row' && sable.count === 4);
});

test('Loading mod A and Loading mod B stay two rows', () => {
  const v = viewOf(
    ['[10:00:00] [main/INFO] [x.Loader/]: Loading mod create', '[10:00:01] [main/INFO] [x.Loader/]: Loading mod ponder'].join('\n'),
  );
  const rows = buildDisplayItems(v.rows, { fold: true, order: 'oldest' }).filter((i) => i.kind === 'row');
  assert.equal(rows.length, 2);
});

test('lines that differ only in numbers stay two rows', () => {
  const v = viewOf(
    [
      "[10:00:00] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 2985ms behind",
      "[10:00:01] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 3120ms behind",
    ].join('\n'),
  );
  const rows = buildDisplayItems(v.rows, { fold: true, order: 'oldest' }).filter((i) => i.kind === 'row');
  assert.equal(rows.length, 2);
});

test('the same message from two threads folds into one row with count 2', () => {
  const v = viewOf(
    ['[10:00:00] [Server thread/WARN] [x.Foo/]: same text', '[10:00:05] [Worker-Main-3/WARN] [x.Foo/]: same text'].join('\n'),
  );
  const rows = buildDisplayItems(v.rows, { fold: true, order: 'oldest' }).filter((i) => i.kind === 'row');
  assert.equal(rows.length, 1);
  assert.equal(rows[0]!.kind === 'row' && rows[0]!.count, 2);
});

// 15 Dec 2026: only exact repeats fold, so different text never merges and equal text does.
test('lines with different messages, loggers or levels do not merge; exact repeats do', () => {
  const v = viewOf(
    [
      '[10:00:00] [Server thread/WARN] [x.Foo/]: Unknown key a:b',
      '[10:00:01] [Server thread/WARN] [x.Foo/]: Could not load a:b',
      '[10:00:02] [Server thread/WARN] [x.Bar/]: Could not load a:b',
      '[10:00:03] [Server thread/ERROR] [x.Bar/]: Could not load a:b',
      '[10:00:04] [Server thread/ERROR] [x.Bar/]: Could not load a:b',
    ].join('\n'),
  );
  const rows = buildDisplayItems(v.rows, { fold: true, order: 'oldest' }).filter((i) => i.kind === 'row');
  assert.deepEqual(rows.map((r) => r.kind === 'row' && r.count), [1, 1, 1, 2]);
});

test('folding is off when folding is off, as it is during a search', () => {
  const v = viewOf(
    ['[10:00:00] [Server thread/WARN] [x.Foo/]: key a:b', '[10:00:01] [Server thread/WARN] [x.Foo/]: key a:b'].join('\n'),
  );
  const items = buildDisplayItems(v.rows, { fold: false, order: 'oldest' });
  assert.equal(items.filter((i) => i.kind === 'row').length, 2);
});

test('a folded run keeps its place with newest first', () => {
  const v = viewOf(
    [
      '[10:00:00] [Server thread/WARN] [x.Foo/]: key a:b',
      '[10:00:01] [Server thread/WARN] [x.Foo/]: key a:b',
      '[10:00:02] [Server thread/INFO]: later',
    ].join('\n'),
    'newest',
  );
  const rows = buildDisplayItems(v.rows, { fold: true, order: 'newest' }).filter((i) => i.kind === 'row');
  assert.equal(rows.length, 2);
  assert.equal(rows[1]!.kind === 'row' && rows[1]!.count, 2);
  assert.equal(rows[1]!.kind === 'row' && rows[1]!.row.timeShort, '10:00:00');
});

test('a 50,000 line run of identical lines folds to one row, fast', () => {
  const lines: string[] = [];
  for (let n = 0; n < 50_000; n++) {
    lines.push(`[14Dec2026 09:00:00.000] [Worker-Main-3/ERROR] [x.Loot/]: Unknown registry key railways:track_a in ResourceKey[minecraft:root / minecraft:item]`);
  }
  const t0 = performance.now();
  const v = viewOf(lines.join('\n'));
  const items = buildDisplayItems(v.rows, { fold: true, order: 'oldest' }).filter((i) => i.kind === 'row');
  const ms = performance.now() - t0;
  assert.equal(items.length, 1);
  assert.equal(items[0]!.kind === 'row' && items[0]!.count, 50_000);
  assert.ok(ms < 3000, `took ${Math.round(ms)} ms`);
});
