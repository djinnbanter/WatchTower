import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireSparkProfile, WireSparkProfiles, WireSparkTree } from '../src/api/wire.gen';
import {
  CHUNK_LEGEND,
  CHUNK_OVER,
  SPARK_TL_PLOT_PX,
  chunkAria,
  chunkFill,
  chunkHeading,
  timelineStrip,
  windowPhrase,
  windowSeconds,
} from '../src/pages/spark/boardView';
import { buildSparkView } from '../src/pages/spark/view';

const read = (name: string) =>
  JSON.parse(readFileSync(new URL(`../mock/routes/${name}`, import.meta.url), 'utf8'));

const profilesIndex = read('spark-profiles.json') as WireSparkProfiles;
const profileDoc = read('spark-profile.json') as WireSparkProfile;
const treeDoc = read('spark-tree.json') as WireSparkTree;
const LATEST = 'watchtower/spark-upload/spark-homestead-latest.json';

const build = (view: 'findings' | 'mods' | 'timeline' | 'world' | 'technical', extra: Record<string, unknown> = {}) =>
  buildSparkView({
    index: profilesIndex,
    profile: profileDoc,
    tree: treeDoc,
    selectedPath: LATEST,
    view,
    sourceMetric: 'own',
    timeZone: 'UTC',
    ...extra,
  });

// ---------- chunk legend and cells (DeskSpark "fewer / more / over 500") ----------

test('chunk legend uses the board words and three swatches', () => {
  assert.deepEqual(
    CHUNK_LEGEND.map((k) => k.label),
    ['fewer', 'more', 'over 500'],
  );
  assert.equal(CHUNK_LEGEND[0]!.background, 'rgb(var(--ink-rgb) / 0.2)');
  assert.equal(CHUNK_LEGEND[1]!.background, 'rgb(var(--ink-rgb) / 0.76)');
  assert.equal(CHUNK_LEGEND[2]!.background, 'var(--needs-fill)');
  assert.equal(CHUNK_OVER, 500);
});

test('chunk fill follows the board: 0.06 plus up to 0.7 by count over 80, yellow past 500, faint when unlisted', () => {
  assert.equal(chunkFill(null), 'rgb(var(--ink-rgb) / 0.06)');
  assert.equal(chunkFill(0), 'rgb(var(--ink-rgb) / 0.06)');
  assert.equal(chunkFill(40), 'rgb(var(--ink-rgb) / 0.41)');
  assert.equal(chunkFill(80), 'rgb(var(--ink-rgb) / 0.76)');
  assert.equal(chunkFill(500), 'rgb(var(--ink-rgb) / 0.76)');
  assert.equal(chunkFill(501), 'var(--needs-fill)');
  assert.equal(chunkFill(2214), 'var(--needs-fill)');
});

test('chunk aria and heading write coordinates without a space, as the board does', () => {
  assert.equal(chunkAria(-22, 73, 2214), 'Chunk -22,73, 2,214 entities');
  assert.equal(chunkAria(-22, 74, null), 'Chunk -22,74, no hotspot recorded');
  assert.equal(chunkHeading(-22, 73, 2214), 'Chunk -22,73: 2,214 entities');
  assert.equal(chunkHeading(-21, 73, null), 'Chunk -21,73: no hotspot recorded');
});

test('the world grid is 9 by 9 around the busiest chunk and only listed chunks carry a number', () => {
  const v = build('world');
  assert.equal(v.world.cells.length, 81);
  const withData = v.world.cells.filter((c) => c.hasData);
  assert.equal(withData.length, (profileDoc.spark_profile.context?.entity_hotspots ?? []).filter((h) => Math.abs((h.chunk_x ?? 0) + 22) <= 4 && Math.abs((h.chunk_z ?? 0) - 73) <= 4).length);
  assert.equal(v.world.cells[40]!.chunkX, -22);
  assert.equal(v.world.cells[40]!.chunkZ, 73);
  assert.equal(v.world.cells[40]!.totalEntities, 2214);
  assert.equal(v.world.cells[40]!.ariaLabel, 'Chunk -22,73, 2,214 entities');
  assert.equal(v.world.selectedChunk?.key, '-22,73');
});

// ---------- timeline strip (DeskSpark "Tick time while profiling") ----------

const tl = (vals: number[], startSec = 0, step = 10) =>
  vals.map((v, i) => ({
    msptMedian: v,
    startAt: new Date(Date.UTC(2026, 9, 31, 21, 31, 10 + startSec + i * step)).toISOString(),
    endAt: new Date(Date.UTC(2026, 9, 31, 21, 31, 10 + startSec + (i + 1) * step)).toISOString(),
  }));

test('window length is read from the first window and phrased in plain words', () => {
  assert.equal(windowSeconds(tl([50, 52])), 10);
  assert.equal(windowSeconds(tl([50, 52], 0, 60)), 60);
  assert.equal(windowSeconds([]), null);
  assert.equal(windowSeconds([{ msptMedian: 1, startAt: 'x', endAt: '' }]), null);
  assert.equal(windowPhrase(10), '10 seconds');
  assert.equal(windowPhrase(60), 'minute');
  assert.equal(windowPhrase(120), '2 minutes');
  assert.equal(windowPhrase(null), 'capture window');
});

test('strip bars scale to 70 ms like the board, with the 50 ms line and orange over it', () => {
  const s = timelineStrip(tl([49, 51, 70]), 'UTC');
  assert.equal(SPARK_TL_PLOT_PX, 116);
  assert.deepEqual(
    s.bars.map((b) => b.heightPx),
    [81, 85, 116],
  );
  assert.deepEqual(
    s.bars.map((b) => b.over),
    [false, true, true],
  );
  assert.equal(s.budgetBottomPx, 83);
  assert.equal(s.scaleMax, 70);
});

test('strip scale grows in steps of 10 when a window is taller than 70 ms', () => {
  const s = timelineStrip(tl([30, 88]), 'UTC');
  assert.equal(s.scaleMax, 90);
  assert.equal(s.bars[1]!.heightPx, Math.round((88 / 90) * 116));
  assert.equal(s.budgetBottomPx, Math.round((50 / 90) * 116));
});

test('strip labels, caption and aria read the same as the board', () => {
  const s = timelineStrip(tl([49, 51, 50, 53]), 'UTC');
  assert.equal(s.startLabel, '21:31:10');
  assert.equal(s.endLabel, '21:31:50');
  assert.equal(s.caption, 'Median tick time every 10 seconds. The dashed line is 50 ms.');
  assert.equal(s.aria, 'Tick time every 10 seconds from 21:31:10 to 21:31:50, between 49 and 53 ms.');
});

test('strip stays calm with no windows', () => {
  const s = timelineStrip([], 'UTC');
  assert.equal(s.bars.length, 0);
  assert.equal(s.aria, 'No timeline windows recorded in this profile.');
});

test('the mock timeline is 25 windows of ten seconds ending at 21:35:24, matching the board', () => {
  const v = build('timeline');
  assert.equal(v.timeline.rows.length, 25);
  const s = timelineStrip(
    v.timeline.rows.map((r) => ({ msptMedian: r.msptMedian, startAt: r.startAt, endAt: r.endAt })),
    'UTC',
  );
  assert.equal(s.startLabel, '21:31:10');
  assert.equal(s.endLabel, '21:35:24');
  assert.equal(s.aria, 'Tick time every 10 seconds from 21:31:10 to 21:35:24, between 49 and 57 ms.');
});

// ---------- summary, findings, mods, world, technical ----------

test('the summary is the board story for the latest profile', () => {
  const v = build('findings');
  assert.equal(v.headline, 'Dropped items take 38% of every tick.');
  assert.equal(v.subline, '4 min 14 s sampled. Tick time averaged 52 ms, with 27 players on.');
  assert.deepEqual(
    v.findings.facts.map((f) => [f.label, f.value]),
    [
      ['Length', '4 min 14 s'],
      ['Tick time', '52 ms avg'],
      ['TPS', '18.9'],
      ['Players', '27'],
      ['Heap', '12.1 of 14 GB'],
      ['Entities', '10,716'],
    ],
  );
});

test('the sixth tile reads the running mod count when the server sends one', () => {
  const v = build('findings', { modCount: 146 });
  assert.deepEqual(v.findings.facts[5], { label: 'Mods', value: '146' });
  assert.equal(build('findings', { modCount: null }).findings.facts[5]!.label, 'Entities');
});

test('percent text drops a trailing .0 and keeps real decimals', () => {
  const v = build('findings');
  assert.deepEqual(
    v.findings.biggestCosts.map((c) => c.pctText),
    ['62%', '14%', '9%'],
  );
  assert.ok(build('world').world.dimensions.some((d) => d.shareText === '0.9%'));
});

test('finding tags use the board words: Big for warnings and worse, Some for the rest', () => {
  const v = build('findings');
  assert.deepEqual(
    v.findings.items.map((f) => [f.tag, f.tone]),
    [
      ['Big', 'needs'],
      ['Some', 'neutral'],
    ],
  );
  const doc = structuredClone(profileDoc);
  doc.spark_profile.key_findings![0]!.severity = 'critical';
  const crit = buildSparkView({ index: profilesIndex, profile: doc, tree: treeDoc, selectedPath: LATEST, view: 'findings', sourceMetric: 'own' });
  assert.deepEqual([crit.findings.items[0]!.tag, crit.findings.items[0]!.tone], ['Big', 'serious']);
});

test('the profile list says Today for the same day and the weekday and month otherwise', () => {
  const same = build('findings', { now: new Date('2026-10-31T21:40:00Z') });
  assert.deepEqual(
    same.profiles.map((p) => p.when),
    ['Today 21:31', 'Thu 29 Oct 20:14', 'Sun 25 Oct 19:50'],
  );
  const later = build('findings', { now: new Date('2026-11-02T10:00:00Z') });
  assert.equal(later.profiles[0]!.when, 'Sat 31 Oct 21:31');
});

test('the auto captured profile says it started on its own, the others keep their saved wording', () => {
  const v = build('findings');
  assert.equal(v.profiles[0]!.how, 'Started on its own when tick time went over budget');
  assert.equal(v.profiles[1]!.how, 'Uploaded or saved profile');
});

test('technical rows follow the board order and wording, with the extra rows after', () => {
  const rows = build('technical').technical.rows;
  const labels = rows.map((r) => r.label);
  assert.deepEqual(labels.slice(0, 9), [
    'Minecraft',
    'NeoForge',
    'Java',
    'Heap',
    'Garbage collector',
    'GC pause',
    'CPU',
    'Sampler',
    'Threads sampled',
  ]);
  const get = (l: string) => rows.find((r) => r.label === l)!.value;
  assert.equal(get('Minecraft'), '1.21.1');
  assert.equal(get('NeoForge'), '21.1.233');
  assert.equal(get('Java'), '21.0.5, Eclipse Adoptium');
  assert.equal(get('Heap'), '12.1 GB used of 14 GB');
  assert.equal(get('Garbage collector'), 'G1, 212 young pauses, 0 full');
  assert.equal(get('GC pause'), '18 ms avg');
  assert.equal(get('CPU'), 'process 61%, whole host 68%');
  assert.equal(get('Sampler'), 'async, every 4 ms');
  assert.equal(get('Threads sampled'), 'Server thread');
  assert.ok(labels.includes('Host memory'));
  assert.equal(get('Host memory'), '14.2 of 24 GB');
});

test('the mods view mock lists the board shares and the call tree opens along the hot path', () => {
  const v = build('mods', { sourceMetric: 'own' });
  assert.equal(v.mods.sources[0]!.name, 'Minecraft');
  assert.equal(v.mods.sources[0]!.pctText, '62%');
  const open = v.mods.treeRows.map((r) => `${r.depth}:${r.label}:${r.pctText}`);
  assert.ok(open.includes('0:Server thread:100%'));
  assert.ok(open.includes('1:MinecraftServer.tickServer:88%'));
  assert.ok(open.includes('4:ItemEntity.tick:38%'));
  assert.ok(!open.some((r) => r.includes('mergeWithNeighbours')), 'the item node starts closed, as on the board');
});

test('no Spark board text carries an em or en dash', () => {
  const dash = /[–—]/;
  const all = JSON.stringify([build('findings'), build('mods'), build('timeline'), build('world'), build('technical')]);
  assert.ok(!dash.test(all));
  assert.ok(!all.includes('NaN'));
});

// ---------- the other two board profiles are the same document with their own numbers ----------

test('the Thu and Sun variants keep every field the latest profile has, and read through the view', async () => {
  const { applySparkVariant } = await import('../scripts/mock-spark');
  const base = profileDoc.spark_profile as unknown as Record<string, unknown>;
  const shapeOf = (o: unknown): unknown =>
    Array.isArray(o) ? (o.length ? [shapeOf(o[0])] : []) : o && typeof o === 'object' ? Object.fromEntries(Object.keys(o).sort().map((k) => [k, shapeOf((o as Record<string, unknown>)[k])])) : typeof o;
  for (const [file, label, end] of [
    ['spark-homestead-baseline.json', '20:14:00', '20:24:00'],
    ['spark-homestead-weekend.json', '19:50:00', '20:00:00'],
  ] as const) {
    const v = applySparkVariant(file, structuredClone(base));
    const noGc = (o: unknown) => ({ ...(o as Record<string, unknown>), gc: 0 });
    for (const key of ['window', 'verdict', 'platform']) {
      assert.deepEqual(shapeOf(v[key]), shapeOf(base[key]), `${file} ${key}`);
    }
    assert.deepEqual(shapeOf(noGc(v.system)), shapeOf(noGc(base.system)), `${file} system`);
    const ctx = v.context as Record<string, unknown>;
    const baseCtx = base.context as Record<string, unknown>;
    for (const key of Object.keys(baseCtx)) assert.ok(key in ctx, `${file} context.${key}`);
    assert.deepEqual(shapeOf((v.timeline as unknown[])[0]), shapeOf((base.timeline as unknown[])[0]));
    assert.deepEqual(shapeOf((v.mod_rollups as unknown[])[0]), shapeOf((base.mod_rollups as unknown[])[0]));
    assert.deepEqual(shapeOf((v.source_rollups as unknown[])[0]), shapeOf((base.source_rollups as unknown[])[0]));
    assert.deepEqual(Object.keys((v.key_findings as object[])[0]!).sort(), Object.keys((base.key_findings as object[])[0]!).sort());
    const view = buildSparkView({
      index: profilesIndex,
      profile: { spark_profile: v } as unknown as WireSparkProfile,
      tree: treeDoc,
      selectedPath: `watchtower/spark-upload/${file}`,
      view: 'timeline',
      sourceMetric: 'own',
      timeZone: 'UTC',
    });
    const strip = timelineStrip(view.timeline.rows, 'UTC');
    assert.equal(view.timeline.rows.length, 25);
    assert.equal(strip.startLabel, label);
    assert.equal(strip.endLabel, end);
  }
});
