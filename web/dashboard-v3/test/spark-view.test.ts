import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { ApiError } from '../src/api/client';
import type { WireSparkProfile, WireSparkProfiles, WireSparkTree } from '../src/api/wire.gen';
import type { WireSparkCompare } from '../src/pages/spark/compareTypes';
import {
  SPARK_ALPHA_BANNER,
  SPARK_CAPTURE_COMMAND,
  buildSparkCompareView,
  buildSparkView,
  isProfileMissing,
  pickDefaultSparkPath,
  sparkIngestError,
  sparkInstallStatus,
} from '../src/pages/spark/view';

const read = (name: string) =>
  JSON.parse(readFileSync(new URL(`../mock/routes/${name}`, import.meta.url), 'utf8'));

const profilesIndex = read('spark-profiles.json') as WireSparkProfiles;
const profileDoc = read('spark-profile.json') as WireSparkProfile;
const treeDoc = read('spark-tree.json') as WireSparkTree;

const EM_EN_DASH = /[\u2013\u2014]/;

function assertCleanText(value: unknown, label: string): void {
  const serialized = JSON.stringify(value);
  assert.ok(!EM_EN_DASH.test(serialized), `${label} must not contain em or en dashes`);
  assert.ok(!serialized.includes('NaN'), `${label} must not contain NaN`);
  assert.ok(!serialized.includes('"undefined"'), `${label} must not contain literal undefined`);
}

test('pickDefaultSparkPath returns the first ready profile and skips non-ready profiles', () => {
  assert.equal(pickDefaultSparkPath(profilesIndex), 'watchtower/spark-upload/spark-homestead-latest.json');

  const withStatusIndex = {
    ...profilesIndex,
    profiles: [
      { ...profilesIndex.profiles[0]!, status: 'skipped' },
      { ...profilesIndex.profiles[1]!, status: 'ready' },
    ],
  } as unknown as WireSparkProfiles;
  assert.equal(pickDefaultSparkPath(withStatusIndex), 'watchtower/spark-upload/spark-homestead-baseline.json');

  assert.equal(pickDefaultSparkPath(undefined), '');
  assert.equal(pickDefaultSparkPath({ ...profilesIndex, profiles: [] }), '');
});

test('isProfileMissing flags unknown profile paths while ignoring empty or loading state', () => {
  assert.equal(isProfileMissing('', profilesIndex), false);
  assert.equal(isProfileMissing('watchtower/spark-upload/unknown.json', undefined), false);
  assert.equal(isProfileMissing('watchtower/spark-upload/spark-homestead-latest.json', profilesIndex), false);
  assert.equal(isProfileMissing('watchtower/spark-upload/missing.sparkprofile', profilesIndex), true);
});

test('sparkIngestError maps 403 turned_off to the Internet use link and handles upload/import errors', () => {
  const turnedOff = new ApiError(
    403,
    '/api/spark/import',
    JSON.stringify({ error: 'turned_off', message: 'Internet lookups are turned off in Internet use.' }),
    'turned_off',
  );
  const mappedOff = sparkIngestError(turnedOff);
  assert.equal(mappedOff.isTurnedOff, true);
  assert.equal(mappedOff.sourcesHref, '?tab=settings&panel=internet');
  assert.match(mappedOff.message, /Internet use/i);
  const bare = sparkIngestError(new ApiError(403, '/api/spark/import', '{}', 'turned_off'));
  assert.equal(bare.sourcesHref, '?tab=settings&panel=internet');
  assert.match(bare.message, /Internet use/);

  const tooLarge = new ApiError(413, '/api/spark/upload', JSON.stringify({ error: 'too_large' }), 'too_large');
  const mappedLarge = sparkIngestError(tooLarge);
  assert.equal(mappedLarge.isTurnedOff, false);
  assert.match(mappedLarge.message, /large/i);

  const parseFailed = new ApiError(422, '/api/spark/upload', JSON.stringify({ error: 'parse_failed', message: 'Invalid spark archive' }), 'parse_failed');
  const mappedParse = sparkIngestError(parseFailed);
  assert.equal(mappedParse.isTurnedOff, false);
  assert.equal(mappedParse.message, 'Invalid spark archive');

  const badUrl = new ApiError(400, '/api/spark/import', JSON.stringify({ error: 'invalid_spark_url' }), 'invalid_spark_url');
  assert.equal(sparkIngestError(badUrl).isTurnedOff, false);

  assertCleanText([mappedOff, mappedLarge, mappedParse], 'ingest errors');
});

test('buildSparkView shapes World as Entities by dimension with chunk hotspot grid and never invents tick %', () => {
  const view = buildSparkView({
    index: profilesIndex,
    profile: profileDoc,
    tree: treeDoc,
    selectedPath: 'watchtower/spark-upload/spark-homestead-latest.json',
    view: 'world',
    sourceMetric: 'own',
  });

  assert.equal(view.status, 'ready');
  assert.equal(view.world.dimensionsTitle, 'Entities by dimension');
  assert.equal(view.world.dimensions.length, 3);
  assert.equal(view.world.dimensions[0]!.name, 'Overworld');
  assert.equal(view.world.dimensions[0]!.entities, 9720);
  assert.equal(view.world.dimensions[0]!.shareText, '90.7%');
  assert.equal(view.world.cells.length, 81);
  assert.ok(view.world.selectedChunk);
  assert.equal(view.world.selectedChunk.chunkX, -22);
  assert.equal(view.world.selectedChunk.chunkZ, 73);
  assert.equal(view.world.selectedChunk.totalEntities, 2214);

  const serialized = JSON.stringify(view.world);
  assert.ok(!/tick time by dimension/i.test(serialized));
  assertCleanText(view, 'world spark view');
});

test('buildSparkView shapes Findings, Mods + call tree, Timeline, and Technical cleanly', () => {
  const findingsView = buildSparkView({
    index: profilesIndex,
    profile: profileDoc,
    tree: treeDoc,
    selectedPath: 'watchtower/spark-upload/spark-homestead-latest.json',
    view: 'findings',
    sourceMetric: 'own',
  });
  assert.equal(findingsView.status, 'ready');
  assert.equal(findingsView.findings.facts.length, 6);
  assert.equal(findingsView.findings.biggestCosts.length, 3);
  assert.equal(findingsView.viewerUrl, 'https://spark.lucko.me/wtSample2026');
  assert.equal(findingsView.findings.items.length, 2);
  assert.equal(findingsView.findings.recommendations.length, 1);

  const modsView = buildSparkView({
    index: profilesIndex,
    profile: profileDoc,
    tree: treeDoc,
    selectedPath: 'watchtower/spark-upload/spark-homestead-latest.json',
    view: 'mods',
    sourceMetric: 'involvement',
    expandedTreeIds: new Set(['t-server', 't-server.0', 't-server.0.0', 't-server.0.0.0']),
  });
  assert.equal(modsView.mods.sources[0]!.modId, 'minecraft');
  assert.equal(modsView.mods.sources[0]!.pctText, '88%');
  assert.ok(modsView.mods.treeRows.some((r) => r.label.includes('ItemEntity.tick')));

  const timelineView = buildSparkView({
    index: profilesIndex,
    profile: profileDoc,
    tree: treeDoc,
    selectedPath: 'watchtower/spark-upload/spark-homestead-latest.json',
    view: 'timeline',
    sourceMetric: 'own',
  });
  assert.equal(timelineView.timeline.rows.length, 25);
  assert.equal(timelineView.timeline.rows[0]!.overBudget, false);
  assert.equal(timelineView.timeline.rows[1]!.overBudget, true);

  const techView = buildSparkView({
    index: profilesIndex,
    profile: profileDoc,
    tree: treeDoc,
    selectedPath: 'watchtower/spark-upload/spark-homestead-latest.json',
    view: 'technical',
    sourceMetric: 'own',
  });
  assert.ok(techView.technical.rows.some((r) => r.label === 'Minecraft' && r.value === '1.21.1'));
  assert.ok(techView.technical.rows.some((r) => r.label === 'Java' && r.value.includes('21.0.5')));
  assertCleanText([findingsView, modsView, timelineView, techView], 'all spark views');
});

test('buildSparkCompareView formats compatibility warnings, metric deltas, source deltas, and config deltas', () => {
  const sampleCompare: WireSparkCompare = {
    compatible: false,
    normalization: 'share_and_capture_context',
    warnings: [
      'Sampler modes differ; execution and allocation profiles cannot be compared.',
      'Capture durations differ by at least 2x.',
    ],
    baseline: {
      source_path: 'watchtower/spark-upload/spark-homestead-baseline.json',
      captured_at: '2026-10-29T19:15:00Z',
      mode: 'allocation',
      thread_scope: 'Server thread',
      duration_ms: 120000,
      tps: 19.8,
      mspt_p95_ms: 44.2,
    },
    target: {
      source_path: 'watchtower/spark-upload/spark-homestead-latest.json',
      captured_at: '2026-10-31T21:35:00Z',
      mode: 'execution',
      thread_scope: 'Server thread',
      duration_ms: 300000,
      tps: 18.8,
      mspt_p95_ms: 58.2,
    },
    deltas: {
      tps: { baseline: 19.8, target: 18.8, delta: -1.0 },
      mspt_p95_ms: { baseline: 44.2, target: 58.2, delta: 14.0 },
      players: { baseline: 22, target: 27, delta: 5 },
      entities: { baseline: 3240, target: 5673, delta: 2433 },
    },
    source_deltas: [
      { source_id: 'minecraft', baseline_own_pct: 38.0, target_own_pct: 48.0, delta_own_pct: 10.0 },
      { source_id: 'create', baseline_own_pct: 10.2, target_own_pct: 14.5, delta_own_pct: 4.3 },
    ],
    config_deltas: [
      { key: 'view-distance', baseline: '16', target: '10' },
      { key: 'sync-chunk-writes', target: 'true' },
    ],
  };

  const vm = buildSparkCompareView(sampleCompare);
  assert.equal(vm.ready, true);
  assert.equal(vm.compatible, false);
  assert.equal(vm.compatibilityStatus, 'Not comparable');
  assert.equal(vm.warnings.length, 2);
  assert.equal(vm.metricDeltas.length, 4);
  assert.equal(vm.metricDeltas[0]!.deltaText, '-1.00');
  assert.equal(vm.metricDeltas[1]!.deltaText, '+14.00 ms');
  assert.equal(vm.sourceDeltas[0]!.sourceId, 'minecraft');
  assert.equal(vm.sourceDeltas[0]!.deltaText, '+10.0%');
  assert.equal(vm.configDeltas[0]!.key, 'view-distance');
  assert.equal(vm.configDeltas[1]!.baselineText, 'Not reported');

  const emptyVm = buildSparkCompareView(undefined);
  assert.equal(emptyVm.ready, false);
  assertCleanText([vm, emptyVm], 'compare view');
});

test('disabled, empty, missing, and stripped payloads degrade calmly with zero NaN, undefined, or em/en dashes', () => {
  assert.equal(SPARK_CAPTURE_COMMAND, '/spark profiler start --timeout 60');
  assert.ok(SPARK_ALPHA_BANNER.length > 0);

  const disabled = buildSparkView({
    index: { ...profilesIndex, spark_enabled: false, enabled: false },
    selectedPath: '',
    view: 'findings',
    sourceMetric: 'own',
  });
  assert.equal(disabled.status, 'disabled');

  const empty = buildSparkView({
    index: { ...profilesIndex, profiles: [] },
    selectedPath: '',
    view: 'findings',
    sourceMetric: 'own',
  });
  assert.equal(empty.status, 'empty');

  const missing = buildSparkView({
    index: profilesIndex,
    requestedPath: 'watchtower/spark-upload/nope.sparkprofile',
    selectedPath: '',
    view: 'findings',
    sourceMetric: 'own',
  });
  assert.equal(missing.status, 'missing');

  const strippedProfile = {
    spark_profile: {
      analysis_version: 2,
      captured_at: '',
      engine: '',
      mode: '',
      fresh: true,
      source_file: 'stripped.json',
      source_kind: '',
      source_path: 'stripped.json',
      threads_analyzed: [],
      platform: { engine: '', extra: { datapacks: '' }, loader: '', loader_version: '', minecraft: '', mode: '', spark_version: 0, type: '' },
      window: { duration_sec: 0, end_ms: 0, sample_interval_us: 0, start_ms: 0, ticks: 0 },
      capture: {
        creator: '',
        creator_type: '',
        datapacks: [],
        profiler_settings: { aggregator: '', async_engine: false, engine: '', included_ticks: 0, interval_us: 0, thread_filter: '', thread_grouper: '', thread_id_count: 0, tick_length_threshold: 0 },
        selected_server_properties: {},
        server_configurations: {},
      },
      verdict: { grade: '', headline: '', summary: '' },
      evidence_summary: { do_this_next: '', what_happened: '', what_this_cannot_prove: '', why_watchtower_says_this: '' },
      context: {
        datapacks: [],
        entity_composition: { automation_cluster: 0, automation_share_pct: 0, create_super_glue: 0, dominant_custom_count: 0, dominant_custom_id: '', dominant_custom_share_pct: 0, glue_family: 0, glue_share_pct: 0, item_share_pct: 0, items: 0, marker_share_pct: 0, markers: 0, notable_entities: [], simulated_honey_glue: 0, total_entities: 0, xp_items: 0, xp_items_share_pct: 0, xp_orbs: 0, xp_share_pct: 0 },
        entity_concentration: { chunks_with_entities: 0, top_n_share_pct: {} },
        entity_hotspots: [],
        gc: { collectors: {}, total_collections: 0 },
        jvm_heap: { committed_mb: 0, init_mb: 0, used_mb: 0 },
        mspt_max_1m: NaN,
        mspt_max_5m: NaN,
        mspt_mean_1m: NaN,
        mspt_mean_5m: NaN,
        mspt_median_1m: NaN,
        mspt_median_5m: NaN,
        mspt_p95_1m: NaN,
        mspt_p95_5m: NaN,
        players: NaN,
        top_entities: [],
        tps_15m: NaN,
        tps_1m: NaN,
        tps_5m: NaN,
        uptime_ms: 0,
        world_entities: NaN,
        worlds: [],
      },
      key_findings: [],
      mod_catalog: {},
      mod_hints: [],
      mod_rollups: [],
      recommendations: [],
      settings_advice: [],
      source_rollups: [],
      system: {
        uptime_ms: 0,
        cpu: { model: '', process_15m: 0, process_1m: 0, system_15m: 0, system_1m: 0, threads: 0, usage_unit: '' },
        disk: { total_bytes: 0, total_gb: 0, used_bytes: 0, used_gb: 0, used_pct: 0 },
        gc: { collectors: {}, total_collections: 0 },
        java: { vendor: '', vendor_version: '', version: '', vm_args: '' },
        memory: { physical_total_gb: 0, physical_used_gb: 0, swap_total_gb: 0, swap_used_gb: 0 },
        network: { interface: '', rx_bytes_per_sec: { max: 0, mean: 0, median: 0, min: 0, p95: 0 }, rx_kb_per_sec_mean: 0, tx_bytes_per_sec: { max: 0, mean: 0, median: 0, min: 0, p95: 0 }, tx_mb_per_sec_max: 0, tx_mb_per_sec_mean: 0 },
        os: { arch: '', name: '', version: '' },
      },
      timeline: [],
      top_methods: [],
      deep: { top_methods: [] },
      call_tree: { bounded: false, max_children_per_node: 0, max_depth: 0, max_nodes: 0, nodes_emitted: 0, normalization: '', normalization_value: 0, preview: false, preview_max_nodes: 0, threads: [], time_windows: [], truncated: false, value_unit: 'ms' },
    },
  } as unknown as WireSparkProfile;

  const strippedVm = buildSparkView({
    index: profilesIndex,
    profile: strippedProfile,
    selectedPath: 'watchtower/spark-upload/spark-homestead-latest.json',
    view: 'findings',
    sourceMetric: 'own',
  });
  assertCleanText([disabled, empty, missing, strippedVm], 'degraded spark views');

  const partialTechProfile = {
    spark_profile: {
      ...strippedProfile.spark_profile,
      platform: { ...strippedProfile.spark_profile.platform, engine: 'async-profiler', mode: 'execution' },
      window: { ...strippedProfile.spark_profile.window, sample_interval_us: NaN },
      system: {
        ...strippedProfile.spark_profile.system,
        cpu: { model: 'EPYC 7543', process_15m: NaN, process_1m: NaN, system_15m: NaN, system_1m: NaN, threads: NaN, usage_unit: '' },
        os: { arch: '', name: 'Linux', version: '' },
      },
    },
  } as unknown as WireSparkProfile;
  const partialTechVm = buildSparkView({
    index: profilesIndex,
    profile: partialTechProfile,
    selectedPath: 'watchtower/spark-upload/spark-homestead-latest.json',
    view: 'technical',
    sourceMetric: 'own',
  });
  const cpuRow = partialTechVm.technical.rows.find((r) => r.label === 'Processor')!;
  const osRow = partialTechVm.technical.rows.find((r) => r.label === 'Operating system')!;
  const samplerRow = partialTechVm.technical.rows.find((r) => r.label === 'Sampler')!;
  assert.equal(cpuRow.value, 'EPYC 7543');
  assert.equal(osRow.value, 'Linux');
  assert.equal(samplerRow.value, 'async');
});

test('sparkInstallStatus reports installed version or Modrinth link when absent', () => {
  assert.equal(sparkInstallStatus(undefined), null);
  assert.deepEqual(sparkInstallStatus({ loaded: true, version: '1.10.109' }), {
    installed: true,
    text: 'Spark is installed (version 1.10.109)',
  });
  assert.deepEqual(sparkInstallStatus({ loaded: true }), {
    installed: true,
    text: 'Spark is installed',
  });
  assert.deepEqual(sparkInstallStatus({ loaded: false }), {
    installed: false,
    text: "Spark isn't installed. Install it to record lag profiles",
    modrinthUrl: 'https://modrinth.com/mod/spark',
  });
});
