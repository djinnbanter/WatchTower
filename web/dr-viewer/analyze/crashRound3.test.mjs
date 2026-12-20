import { test } from 'node:test';
import assert from 'node:assert/strict';
import { runAnalysis } from './run.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 12 round 3, the DR twin of CrashLl4T12RulesTest: the gzip rule, the heap hint and the rule-id sentences.
async function rowFor(content) {
  const result = await runAnalysis(
    { logs: [], crashes: [{ name: 'crash-x.txt', content, mtime: Math.floor(Date.now() / 1000) }], mods: [], priorFacts: null },
    { loader: 'neoforge', rulebookBundle: await loadBuiltinBundle() },
  );
  return result.facts.optional.crash_summaries[0];
}

const head = (desc, exc, memory) => `---- Minecraft Crash Report ----
Time: 2026-06-18 12:00:00
Description: ${desc}

${exc}
\tat net.minecraft.nbt.NbtIo.readCompressed(NbtIo.java:40)

-- System Details --
Details:
\tMinecraft Version: 1.21.1
${memory ? `\tMemory: ${memory}\n` : ''}`;

test('a gzip error while loading NBT data is a damaged data file, with no region file and no blamed mod', async () => {
  const row = await rowFor(head('Loading NBT data', 'java.util.zip.ZipException: Not in GZIP format'));
  assert.match(row.plain_english, /^A compressed data file/);
  assert.equal(row.suspect_mod_id, undefined);
  assert.deepEqual(row.fix_hints.slice(0, 1), ['Back up the server first.']);
  assert.ok(!JSON.stringify(row.fix_hints).toLowerCase().includes('rebuild'));
});

test('a heap crash with room left does not say raise -Xmx; one near the limit keeps the advice', async () => {
  const low = await rowFor(head('Exception in server tick loop', 'java.lang.OutOfMemoryError: Java heap space', '512 MB / 1024 MB up to 8192 MB'));
  const text = JSON.stringify(low.fix_hints);
  assert.match(text, /about 512 MB of 8192 MB heap in use/);
  assert.match(text, /latest\.log/);
  assert.ok(!text.includes('Increase Java heap'));
  const high = await rowFor(head('Exception in server tick loop', 'java.lang.OutOfMemoryError: Java heap space', '8000 MB / 8192 MB up to 8192 MB'));
  assert.ok(JSON.stringify(high.fix_hints).includes('Increase Java heap'));
  const none = await rowFor(head('Exception in server tick loop', 'java.lang.OutOfMemoryError: Java heap space'));
  assert.ok(JSON.stringify(none.fix_hints).includes('Increase Java heap'));
});

// Round 4: a GZIP error out of an HTTP client while "Saving NBT data" is not a damaged data file.
test('gzip text with Saving NBT data and an HTTP frame stays unknown', async () => {
  const text = head('Saving NBT data', 'java.util.zip.ZipException: Not in GZIP format').replace(
    '\tat net.minecraft.nbt.NbtIo.readCompressed(NbtIo.java:40)',
    '\tat java.net.http/jdk.internal.net.http.HttpClientImpl.send(HttpClientImpl.java:100)');
  const row = await rowFor(text);
  assert.doesNotMatch(row.plain_english, /^A compressed data file/);
  // Ruling: only description "Loading NBT data" with the GZIP text as the report's own exception counts.
  const ticking = await rowFor(head('Ticking player', 'java.util.zip.ZipException: Not in GZIP format'));
  assert.doesNotMatch(ticking.plain_english, /^A compressed data file/);
});
