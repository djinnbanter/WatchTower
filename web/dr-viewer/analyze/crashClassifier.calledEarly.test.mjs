import { test } from 'node:test';
import assert from 'node:assert/strict';
import { runAnalysis } from './run.js';
import { senseCrash } from './crashClassifier.js';

// Trimmed copy of the real AMP crash (25 Nov 2026): Chunky threw "not loaded" because Distant Horizons called it
// before it was ready. The Java twin is AmpEvidenceTest.defect8_*. The long lookback keeps the 25 Nov crash in the
// window whatever day the test runs.
const CRASH = `---- Minecraft Crash Report ----

Time: 2026-11-25 13:28:06
Description: Exception chunk generation/loading

java.lang.IllegalStateException: Chunky is not loaded.
\tat TRANSFORMER/chunky@1.4.23/org.popcraft.chunky.ChunkyProvider.get(ChunkyProvider.java:12) {re:classloading}
\tat TRANSFORMER/distanthorizons@3.3.3/com.seibel.distanthorizons.neoforge.wrappers.modAccessor.ChunkyAccessor.bindOnGenerationProgressEvent(ChunkyAccessor.java:55) {re:classloading}
\tat TRANSFORMER/distanthorizons@3.3.3/com.seibel.distanthorizons.core.api.internal.ServerApi.serverChunkLoadEvent(ServerApi.java:107) {re:classloading}
`;

const MODS = [
  { id: 'chunky', version: '1.4.23' },
  { id: 'distanthorizons', version: '3.3.3' },
];

test('Chunky not loaded names the mod that called it, as suspect and as primary', async () => {
  const result = await runAnalysis(
    { logs: [], crashes: [{ name: 'crash-2026-11-25_13.28.06-server.txt', content: CRASH, mtime: 1795613286 }], mods: MODS, priorFacts: null },
    { loader: 'neoforge', lookbackHours: 1e7 },
  );
  const row = result.facts.minecraft.new_crash_reports[0];
  const runtime = senseCrash(row, { mods: MODS }).candidates['crash.mod.runtime'];
  assert.equal(runtime.suspect_mod_id, 'distanthorizons');
  assert.equal(runtime.primary_mod_id, 'distanthorizons');
  assert.equal(runtime.details.thrower_mod, 'chunky');
  assert.equal(runtime.details.caller_mod, 'distanthorizons');
});

test('a crash thrown in the mod\'s own code stays with that mod', async () => {
  const own = CRASH.replace('Chunky is not loaded.', 'boom').replace('ChunkyProvider.get', 'Thing.tick');
  const result = await runAnalysis(
    { logs: [], crashes: [{ name: 'crash-x.txt', content: own, mtime: 1795613286 }], mods: MODS, priorFacts: null },
    { loader: 'neoforge', lookbackHours: 1e7 },
  );
  const row = result.facts.minecraft.new_crash_reports[0];
  const runtime = senseCrash(row, { mods: MODS }).candidates['crash.mod.runtime'];
  assert.notEqual(runtime.suspect_mod_id, 'distanthorizons');
});
