import { test } from 'node:test';
import assert from 'node:assert/strict';
import { runAnalysis } from './run.js';

const CRASH = `---- Minecraft Crash Report ----
Time: 2026-06-18 12:00:00
Description: Ticking entity

java.lang.NullPointerException: boom
\tat com.example.Thing.tick(Thing.java:1)
`;

test('a built-in rulebook that cannot be loaded is warned about once, not swallowed', async () => {
  const warnings = [];
  const realWarn = console.warn;
  console.warn = (...a) => warnings.push(a.join(' '));
  try {
    const broken = { get facts() { throw new Error('rulebook unreadable'); }, get text() { throw new Error('rulebook unreadable'); } };
    const result = await runAnalysis(
      { logs: [], crashes: [{ name: 'crash-x.txt', content: CRASH, mtime: 1781784000 }], mods: [], priorFacts: null },
      { loader: 'neoforge', rulebookBundle: broken },
    );
    assert.ok(result.facts, 'analysis still returns facts');
  } finally {
    console.warn = realWarn;
  }
  const mine = warnings.filter((w) => w.includes('built-in crash rules'));
  assert.equal(mine.length, 1, JSON.stringify(warnings));
  assert.match(mine[0], /rulebook unreadable/);
});

// The category each kind rule hands a row: the one the kind had before the kinds moved into rules (HEAD 1b80092),
// the same table as the Java CrashKindCategoryTest, and the one the DR check for that rule gives.
const HEAD_CATEGORY = {
  'crash.world.nbt-corrupt': 'host_resource',
  'crash.watchdog.pregen': 'host_resource',
  'crash.watchdog.fired': 'host_resource',
  'crash.host.resource': 'host_resource',
  'crash.mod.load-mixin': 'mod',
  'crash.mod.load-mixin-conflict': 'mod',
  'crash.mod.load-config': 'mod',
  'crash.mod.load-asset': 'mod',
  'crash.mod.load-duplicate': 'mod',
  'crash.mod.load-provider-mismatch': 'mod',
  'crash.mod.load-worldgen': 'mod',
  'crash.mod.load-compat': 'mod',
  'crash.mod.load-ecosystem': 'mod',
  'crash.mod.load-kubejs-datapack': 'mod',
  'crash.platform.mismatch': 'loader',
  'crash.env.lock': 'host_resource',
  'crash.mod.load-dependency': 'mod',
  'crash.mod.load-script': 'mod',
  'crash.mod.runtime': 'mod',
  'crash.loader.failed': 'loader',
  // LL2 crash rules, added on purpose; the Java twin (CrashKindRules, CrashKindWritersTest) has the same eight.
  'crash.mod.client-on-server': 'mod',
  'crash.mod.mekanism-cap-cache': 'mod',
  'crash.mod.carryon-potion': 'mod',
  'crash.mod.intdyn-unbound': 'mod',
  'crash.mod.quark-double-namespace': 'mod',
  'crash.mod.kotlin-missing-library': 'mod',
  'crash.mod.mixin-injection-failed': 'mod',
  'crash.world.nbt-too-big': 'host_resource',
  'crash.host.native-library-sable': 'host_resource',
  'crash.client.manual-debug': 'unknown',
  'crash.mod.duplicate-registry-key': 'mod',
  // LL4 task 12 round 3: a gzip file that would not read, on purpose; the Java twin (CrashKindRules) has it too.
  'crash.world.data-file-corrupt': 'host_resource',
  // LL4 final review B3: errors of the machine, which name no mod.
  'crash.host.disk-full': 'host_resource',
  'crash.host.open-files': 'host_resource',
  'crash.host.file-access': 'host_resource',
  // LL4 task 11: a failed mod load with no proven cause, taken out of crash.mod.load-dependency.
  'crash.mod.load-error': 'mod',
};

test('every kind rule keeps its category from before the move, and nothing else is a kind rule', async () => {
  const { CATEGORY } = await import('./crashKindRules.js');
  assert.deepEqual({ ...CATEGORY }, HEAD_CATEGORY);
});

test('the category table agrees with every DR check it stands in for', async () => {
  const { CATEGORY } = await import('./crashKindRules.js');
  const { senseCrash } = await import('./crashClassifier.js');
  const { readFileSync } = await import('node:fs');
  const recording = JSON.parse(readFileSync(new URL('../../../samples/rulebook-conformance/narrator-expected.json', import.meta.url), 'utf8'));
  const rows = Object.values(recording).map((e) => ({ row: e.row, mods: e.mods, bootFailed: e.boot_failed }));
  rows.push({ row: { file: 'a.txt', exception: 'java.lang.UnsupportedClassVersionError: com/example/Foo has been compiled by a more recent version of the Java Runtime (class file version 65.0), this version of the Java Runtime only recognizes class file versions up to 61.0' }, mods: [], bootFailed: false });
  rows.push({ row: { file: 'b.txt', exception: 'java.nio.file.FileSystemException: C:\srv\world\session.lock: The process cannot access the file because it is being used by another process' }, mods: [], bootFailed: false });
  const seen = new Set();
  for (const r of rows) {
    const sensed = senseCrash(structuredClone(r.row), { mods: r.mods, bootFailed: r.bootFailed });
    for (const [id, c] of Object.entries(sensed.candidates)) {
      if (!Object.hasOwn(CATEGORY, id) || !c) continue;
      seen.add(id);
      assert.equal(CATEGORY[id], c.category, `${id} table category vs the DR check`);
    }
  }
  for (const id of ['crash.platform.mismatch', 'crash.env.lock', 'crash.host.resource', 'crash.watchdog.fired', 'crash.mod.runtime', 'crash.loader.failed']) {
    assert.ok(seen.has(id), `check reached: ${id} (${[...seen].join(', ')})`);
  }
});

test('a decider whose rules throw says so once and reads each crash as unknown', async () => {
  const { makeCrashDecider } = await import('./crashKindRules.js');
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const good = await loadBuiltinBundle();
  // Same bundle, with a rule list that cannot be walked: running the rules throws.
  const broken = { ...good, rules: [new Proxy({}, { get() { throw new Error('rule unreadable'); } })] };
  const warnings = [];
  const realWarn = console.warn;
  console.warn = (...a) => warnings.push(a.join(' '));
  let first;
  try {
    const decide = makeCrashDecider({ bundle: broken, staging: { optional: { mods: [] } } });
    first = decide({ exception: 'java.lang.NullPointerException: boom' }, '');
    decide({ exception: 'java.lang.NullPointerException: again' }, '');
  } finally {
    console.warn = realWarn;
  }
  assert.equal(first.ruleId, null);
  assert.equal(first.classification.failure_kind, 'unknown');
  const mine = warnings.filter((w) => w.includes('Crash rules could not run'));
  assert.equal(mine.length, 1, JSON.stringify(warnings));
});

test('dynamic crash.host.native-library resolves to host_resource with no blame and dynamic narration', async () => {
  const { makeCrashDecider, sanitizeCategory } = await import('./crashKindRules.js');
  const { narrateCrash } = await import('./crashNarrator.js');
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const bundle = await loadBuiltinBundle();
  assert.equal(sanitizeCategory('invented_family_xyz'), 'unknown');
  assert.equal(sanitizeCategory('host_resource'), 'host_resource');
  const decide = makeCrashDecider({ bundle, staging: { optional: { mods: [] } } });
  const row = {
    file: 'crash-native.txt',
    exception: 'java.lang.UnsatisfiedLinkError: /usr/lib/jvm/java-21/lib/libawt_xawt.so: libXrender.so.1: cannot open shared object file',
    log_excerpt: 'java.lang.UnsatisfiedLinkError: /usr/lib/jvm/java-21/lib/libawt_xawt.so: libXrender.so.1: cannot open shared object file\nTrying to access unbound value: ResourceKey[minecraft:item / functionalstorage:oak_drawer]',
  };
  const out = decide(row, row.log_excerpt);
  assert.equal(out.ruleId, 'crash.host.native-library');
  assert.equal(out.classification.category, 'host_resource');
  assert.equal(out.classification.failure_kind, 'host_resource');
  assert.equal(out.classification.primary_mod_id, null);
  assert.ok(out.classification.fix_hints.length > 0);
  const narrative = narrateCrash(row, out.classification, bundle.text, [], false);
  assert.ok(narrative.plain_english.includes('native library'));
  assert.ok(narrative.fix_hints.length > 0);
});

// RFC E9: the Linux text of a locked world folder (session.lock: already locked) is an env_lock check too.
test('a locked session.lock line reaches the DR env_lock check', async () => {
  const { senseCrash } = await import('./crashClassifier.js');
  const path = '/workspaces/asucar/servidor_minecraft/./world_nether/session.lock';
  const row = { file: 'c.txt', exception: `java.lang.RuntimeException: net.minecraft.util.DirectoryLock$LockException: ${path}: already locked (possibly by other Minecraft instance?)` };
  const sensed = senseCrash(structuredClone(row), { mods: [], bootFailed: false });
  const c = sensed.candidates['crash.env.lock'];
  assert.ok(c, 'env_lock candidate present');
  assert.equal(c.category, 'host_resource');
  assert.equal(c.details.locked_path, path);
});

// RFC E1: the namespace form of an invalid resource name, with the location quoted.
test('an invalid namespace location reaches the DR asset check', async () => {
  const { senseCrash } = await import('./crashClassifier.js');
  const row = { file: 'd.txt', exception: "net.minecraft.util.ResourceLocationException: Non [a-z0-9_.-] character in namespace of location: 'thermal:silver_nugget'" };
  const sensed = senseCrash(structuredClone(row), { mods: [], bootFailed: false });
  const c = sensed.candidates['crash.mod.load-asset'];
  assert.ok(c, 'asset candidate present');
  assert.equal(c.details.invalid_location, 'thermal:silver_nugget');
});

test('the Paper SessionLock form reaches the DR env_lock check', async () => {
  const { senseCrash } = await import('./crashClassifier.js');
  const path = '/mnt/server/world/session.lock';
  const row = { file: 'e.txt', exception: `java.lang.IllegalStateException: net.minecraft.util.SessionLock$ExceptionWorldConflict: ${path}: already locked (possibly by other Minecraft instance?)` };
  const sensed = senseCrash(structuredClone(row), { mods: [], bootFailed: false });
  const c = sensed.candidates['crash.env.lock'];
  assert.ok(c, 'env_lock candidate present');
  assert.equal(c.details.locked_path, path);
});
