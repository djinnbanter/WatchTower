/**
 * Spark preview data for the Spark page. The latest profile (the board's "Today 21:31" capture) lives in
 * `mock/routes/spark-profile.json`; the other two board profiles are the same shape with their own numbers, applied by
 * `applySparkVariant` when the dev server serves them. Every field here is one the Java side already sends
 * (`SparkSummary.java`, `SparkRecommendationBuilder.java`); only the values differ per profile.
 */

type Body = Record<string, unknown>;

const iso = (ms: number): string => new Date(ms).toISOString().replace(/\.\d{3}Z$/, 'Z');

/**
 * One row per window, as `SparkSummary.buildTimeline` writes them (`window`, `ticks`, `tps`, `mspt_median`,
 * `mspt_max`, `players`, `entities`, `chunks`, `cpu_process`, `cpu_unit`, `start_at`, `end_at`).
 */
export function timelineRows(opts: {
  startIso: string;
  stepSec: number;
  values: number[];
  lastEndIso?: string;
  players: number;
  entities: number;
  chunks: number;
  cpu: number;
}): Body[] {
  const start = Date.parse(opts.startIso);
  return opts.values.map((v, i) => {
    const from = start + i * opts.stepSec * 1000;
    const last = i === opts.values.length - 1;
    const to = last && opts.lastEndIso ? Date.parse(opts.lastEndIso) : from + opts.stepSec * 1000;
    const seconds = (to - from) / 1000;
    return {
      window: i + 1,
      ticks: Math.round(seconds * Math.min(20, 1000 / v)),
      tps: Math.min(20, Math.round((1000 / v) * 100) / 100),
      mspt_median: v,
      mspt_max: v + 9 + (i % 5),
      players: opts.players,
      entities: opts.entities + i * 3,
      chunks: opts.chunks + i,
      cpu_process: opts.cpu,
      cpu_unit: '%',
      start_at: iso(from),
      end_at: iso(to),
    };
  });
}

/** Board "Today 21:31 to 21:35": 4 min 14 s of tick time, an item pile pushing it over 50 ms. */
export const LATEST_TICK = [49, 51, 50, 53, 52, 54, 55, 52, 51, 50, 53, 56, 54, 52, 51, 53, 55, 57, 54, 52, 50, 51, 53, 52, 51];
/** Board "Thu 29 Oct 20:14 to 20:24": nothing stands out. */
export const THU_TICK = [30, 31, 29, 32, 31, 30, 33, 31, 30, 29, 31, 32, 30, 31, 33, 32, 30, 29, 31, 30, 32, 31, 30, 31, 30];
/** Board "Sun 25 Oct 19:50 to 20:00": chunk loading was the biggest share. */
export const SUN_TICK = [34, 36, 37, 35, 38, 36, 35, 37, 39, 36, 35, 34, 36, 38, 37, 36, 35, 36, 37, 35, 36, 38, 36, 35, 36];

type Own = { id: string; name: string; attribution: string; own: number; inv: number; label: string; methods: number };

const rollup = (r: Own): Body => ({
  mod_id: r.id,
  display_name: r.name,
  attribution: r.attribution,
  pct: r.inv,
  own_pct: r.own,
  own_weight: r.own * 10,
  involvement_pct: r.inv,
  involvement_weight: r.inv * 10,
  method_count: r.methods,
  platform_or_infrastructure: false,
  top_label: r.label,
});

export const LATEST_ROLLUPS: Body[] = [
  rollup({ id: 'minecraft', name: 'Minecraft', attribution: 'vanilla', own: 62, inv: 88, label: 'minecraft · ItemEntity.tick', methods: 42 }),
  rollup({ id: 'create', name: 'Create', attribution: 'mod', own: 14, inv: 21, label: 'create · AbstractContraptionEntity.tick', methods: 18 }),
  rollup({ id: 'ae2', name: 'Applied Energistics 2', attribution: 'mod', own: 9, inv: 11, label: 'ae2 · GridNode.tick', methods: 11 }),
  rollup({ id: 'farmersdelight', name: "Farmer's Delight", attribution: 'mod', own: 2, inv: 3, label: 'farmersdelight · CookingPotBlockEntity.tick', methods: 7 }),
  rollup({ id: 'supplementaries', name: 'Supplementaries', attribution: 'mod', own: 1, inv: 2, label: 'supplementaries · PulleyBlockTile.tick', methods: 4 }),
];

const catalog = (): Body => ({
  minecraft: { name: 'Minecraft', version: '1.21.1', builtin: true, attribution: 'vanilla' },
  create: { name: 'Create', version: '6.0.6', builtin: false, attribution: 'mod' },
  ae2: { name: 'Applied Energistics 2', version: '19.2.4', builtin: false, attribution: 'mod' },
  farmersdelight: { name: "Farmer's Delight", version: '1.2.6', builtin: false, attribution: 'mod' },
  supplementaries: { name: 'Supplementaries', version: '3.1.10', builtin: false, attribution: 'mod' },
});

export const LATEST_CATALOG = catalog();

type Variant = {
  captured: string;
  startMs: number;
  durationSec: number;
  stepSec: number;
  values: number[];
  headline: string;
  summary: string;
  grade: string;
  players: number;
  tps: number;
  mspt: number;
  heapMb: number;
  entities: { overworld: number; nether: number; end: number };
  hotspot: { x: number; z: number; total: number; type: string; count: number };
  factory: { x: number; z: number; total: number };
  rollups: Own[];
  findings: Body[];
  evidence: { what: string; why: string; cannot: string; next: string };
  gc: { young: number; avg: number };
  cpuProcess: number;
  cpuSystem: number;
  mem: number;
};

const finding = (id: string, severity: string, kind: string, mod: string, title: string, detail: string, limit: string): Body => ({
  id,
  kind,
  rule_id: `spark.${kind}`,
  severity,
  confidence: 'medium',
  mod_id: mod,
  title,
  detail,
  evidence: [],
  limitations: [limit],
});

const THU: Variant = {
  captured: '2026-10-29T20:14:00Z',
  startMs: Date.parse('2026-10-29T20:14:00Z'),
  durationSec: 600,
  stepSec: 24,
  values: THU_TICK,
  headline: 'Nothing stands out.',
  summary: '10 min sampled. Tick time averaged 31 ms, with 24 players on.',
  grade: 'good',
  players: 24,
  tps: 20,
  mspt: 31,
  heapMb: 11059,
  entities: { overworld: 6400, nether: 790, end: 94 },
  hotspot: { x: -22, z: 72, total: 140, type: 'minecraft:cow', count: 118 },
  factory: { x: -20, z: 71, total: 70 },
  rollups: [
    { id: 'minecraft', name: 'Minecraft', attribution: 'vanilla', own: 31, inv: 68, label: 'minecraft · Mob.tick', methods: 36 },
    { id: 'create', name: 'Create', attribution: 'mod', own: 18, inv: 22, label: 'create · AbstractContraptionEntity.tick', methods: 18 },
    { id: 'ae2', name: 'Applied Energistics 2', attribution: 'mod', own: 11, inv: 14, label: 'ae2 · GridNode.tick', methods: 11 },
    { id: 'farmersdelight', name: "Farmer's Delight", attribution: 'mod', own: 5, inv: 6, label: 'farmersdelight · CookingPotBlockEntity.tick', methods: 7 },
    { id: 'supplementaries', name: 'Supplementaries', attribution: 'mod', own: 3, inv: 4, label: 'supplementaries · PulleyBlockTile.tick', methods: 4 },
  ],
  findings: [
    finding('finding-create', 'info', 'mod_cost', 'create', 'Create contraptions: 18%', 'The largest single share, spread over many contraptions. Nothing to act on.', 'Includes normal Create factory ticks.'),
    finding('finding-ae2', 'info', 'mod_cost', 'ae2', 'Applied Energistics 2: 11%', 'Network upkeep is steady since the split on 26 Sep.', 'Shares are of the server thread only.'),
  ],
  evidence: {
    what: 'Create contraptions used 18% of Server thread samples and nothing else stood out.',
    why: 'Tick time averaged 31 ms with 24 players on and stayed under 50 ms for the whole capture.',
    cannot: 'A quiet capture does not show how the server behaves at the evening peak.',
    next: 'Keep this profile as a baseline and compare it with a capture taken while the server is slow.',
  },
  gc: { young: 380, avg: 15 },
  cpuProcess: 44,
  cpuSystem: 50,
  mem: 12.9,
};

const SUN: Variant = {
  captured: '2026-10-25T19:50:00Z',
  startMs: Date.parse('2026-10-25T19:50:00Z'),
  durationSec: 600,
  stepSec: 24,
  values: SUN_TICK,
  headline: 'Chunk loading was the biggest share.',
  summary: '10 min sampled. Tick time averaged 36 ms, with 30 players on and view distance at 16.',
  grade: 'degraded',
  players: 30,
  tps: 19.9,
  mspt: 36,
  heapMb: 11878,
  entities: { overworld: 8100, nether: 900, end: 96 },
  hotspot: { x: -23, z: 74, total: 160, type: 'minecraft:cow', count: 131 },
  factory: { x: -20, z: 71, total: 66 },
  rollups: [
    { id: 'minecraft', name: 'Minecraft', attribution: 'vanilla', own: 46, inv: 81, label: 'minecraft · ChunkMap.tick', methods: 38 },
    { id: 'create', name: 'Create', attribution: 'mod', own: 15, inv: 19, label: 'create · AbstractContraptionEntity.tick', methods: 18 },
    { id: 'ae2', name: 'Applied Energistics 2', attribution: 'mod', own: 10, inv: 13, label: 'ae2 · GridNode.tick', methods: 11 },
    { id: 'farmersdelight', name: "Farmer's Delight", attribution: 'mod', own: 6, inv: 7, label: 'farmersdelight · CookingPotBlockEntity.tick', methods: 7 },
    { id: 'supplementaries', name: 'Supplementaries', attribution: 'mod', own: 4, inv: 5, label: 'supplementaries · PulleyBlockTile.tick', methods: 4 },
  ],
  findings: [
    finding('finding-chunks', 'info', 'chunk_cost', 'minecraft', 'Chunk loading and saving: 21%', 'View distance 16 kept about 14,800 chunks loaded. It was lowered to 10 the next day.', 'Does not show which players loaded the chunks.'),
    finding('finding-create', 'info', 'mod_cost', 'create', 'Create contraptions: 15%', 'Normal share.', 'Includes normal Create factory ticks.'),
  ],
  evidence: {
    what: 'Chunk loading and saving used 21% of Server thread samples.',
    why: 'With view distance 16 and 30 players on, about 14,800 chunks stayed loaded and tick time averaged 36 ms.',
    cannot: 'The sampler shows where time went, not which players or areas caused the loading.',
    next: 'Lower the view distance if the server feels slow with this many players.',
  },
  gc: { young: 402, avg: 17 },
  cpuProcess: 49,
  cpuSystem: 55,
  mem: 13.4,
};

const VARIANTS: Array<[string, Variant]> = [
  ['baseline', THU],
  ['weekend', SUN],
];

/**
 * The latest profile is the file; "baseline" (Thu 29 Oct) and "weekend" (Sun 25 Oct) are the same document with their
 * own capture time, tick series, verdict, findings and shares. Any other file name (an import, an upload) is returned as is.
 */
export function applySparkVariant(sourceFile: string, base: Body): Body {
  const hit = VARIANTS.find(([key]) => sourceFile.includes(key));
  if (!hit) return base;
  const v = hit[1];
  const ctx = base.context as Body;
  const worlds = (base.context as { worlds: Body[] }).worlds;
  const total = v.entities.overworld + v.entities.nether + v.entities.end;
  const share = (n: number) => Math.round((n / total) * 1000) / 10;
  const dims: Array<[number, number]> = [[0, v.entities.overworld], [1, v.entities.nether], [2, v.entities.end]];
  const newWorlds = dims.map(([i, n]) => ({ ...worlds[i], entities: n, share_pct: share(n) }));
  const hs = v.hotspot;
  const hotspots = [
    {
      dimension: 'minecraft:overworld',
      chunk_x: hs.x,
      chunk_z: hs.z,
      block_x_min: hs.x * 16,
      block_x_max: hs.x * 16 + 15,
      block_z_min: hs.z * 16,
      block_z_max: hs.z * 16 + 15,
      total_entities: hs.total,
      top_type: hs.type,
      top_count: hs.count,
      same_dimension_players: v.players - 3,
      nearest_player_chunk_distance: 4,
      entity_counts: [{ id: hs.type, count: hs.count }],
    },
    {
      dimension: 'minecraft:overworld',
      chunk_x: v.factory.x,
      chunk_z: v.factory.z,
      block_x_min: v.factory.x * 16,
      block_x_max: v.factory.x * 16 + 15,
      block_z_min: v.factory.z * 16,
      block_z_max: v.factory.z * 16 + 15,
      total_entities: v.factory.total,
      top_type: 'create:contraption',
      top_count: v.factory.total - 4,
      same_dimension_players: v.players - 3,
      nearest_player_chunk_distance: 6,
      entity_counts: [{ id: 'create:contraption', count: v.factory.total - 4 }],
    },
  ];
  const sys = base.system as Body;
  return {
    ...base,
    captured_at: v.captured,
    fresh: false,
    mod_catalog: LATEST_CATALOG,
    window: {
      ...(base.window as Body),
      duration_sec: v.durationSec,
      start_ms: v.startMs,
      end_ms: v.startMs + v.durationSec * 1000,
      ticks: v.durationSec * 20,
    },
    verdict: { grade: v.grade, headline: v.headline, summary: v.summary },
    evidence_summary: {
      what_happened: v.evidence.what,
      why_watchtower_says_this: v.evidence.why,
      what_this_cannot_prove: v.evidence.cannot,
      do_this_next: v.evidence.next,
    },
    context: {
      ...ctx,
      players: v.players,
      tps_1m: v.tps,
      tps_5m: v.tps,
      tps_15m: v.tps,
      mspt_mean_1m: v.mspt,
      mspt_median_1m: v.mspt,
      mspt_p95_1m: v.mspt + 8,
      mspt_max_1m: v.mspt + 14,
      mspt_mean_5m: v.mspt,
      mspt_median_5m: v.mspt,
      mspt_p95_5m: v.mspt + 8,
      mspt_max_5m: v.mspt + 14,
      world_entities: total,
      jvm_heap: { used_mb: v.heapMb, committed_mb: 14336, init_mb: 14336, max_mb: 14336 },
      worlds: newWorlds,
      entity_hotspots: hotspots,
      entity_composition: { total_entities: total, items: 220, item_share_pct: Math.round((220 / total) * 1000) / 10 },
      entity_concentration: { chunks_with_entities: 380, top_n_share_pct: { '1': Math.round((hs.total / total) * 1000) / 10 } },
    },
    key_findings: v.findings,
    recommendations: [],
    source_rollups: v.rollups.map(rollup),
    mod_rollups: v.rollups.map((r) => {
      const { own_weight: _a, involvement_weight: _b, platform_or_infrastructure: _c, ...rest } = rollup(r);
      return rest;
    }),
    timeline: timelineRows({
      startIso: v.captured,
      stepSec: v.stepSec,
      values: v.values,
      players: v.players,
      entities: total - 40,
      chunks: 7600,
      cpu: v.cpuProcess,
    }),
    system: {
      ...sys,
      cpu: { ...(sys.cpu as Body), process_1m: v.cpuProcess, system_1m: v.cpuSystem },
      memory: { ...(sys.memory as Body), physical_used_gb: v.mem },
      gc: {
        total_collections: v.gc.young,
        collectors: { 'G1 Young Generation': { collections: v.gc.young, avg_time_ms: v.gc.avg, avg_frequency_seconds: 1.6 } },
      },
    },
  };
}
