import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireSupportCatalog } from '../src/api/wire.gen';
import { buildCatalog, MB } from '../src/pages/support/view';
import {
  currentLabel,
  customAnswerLine,
  customFromPreset,
  customPayload,
  customSelection,
  estimateCustom,
  sameSettings,
  sizesKnown,
  TEXT_ZIP_RATIO,
} from '../src/pages/support/custom';

function opts(preset: string, over: Record<string, unknown> = {}) {
  return {
    all_evidence: false, category: 'server', crash_files: [], crash_last_n: 0, hide_player_names: false,
    include_boot_excerpt: false, include_conf: true, include_crashes: false, include_jvm_flags: false,
    include_latest_log_tail: true, include_live_history: false, include_mods_list: true, include_rollups: true,
    include_server_properties: false, include_server_toml: true, include_snapshot: false, include_spark: false,
    include_state: false, live_history_minutes: 60, log_tail_lines: 2000,
    logs: [{ file: 'latest.log', mode: 'TAIL', tail_lines: 2000 }],
    max_crash_bytes_each: 2 * MB, max_crash_files: 5, max_log_bytes_total: 50 * MB, max_spark_bytes: 8 * MB,
    max_zip_evidence_bytes: 100 * MB, note: '', preset, quality_gate_override: false, rollups_hours: 24, spark_paths: [],
    ...over,
  };
}

const RAW = {
  bundle_version: 3, soft_budget_bytes: 25 * MB, hard_budget_bytes: 100 * MB, hangs: [], rulebook: [],
  presets: [
    { id: 'QUICK', options: opts('QUICK') },
    { id: 'SERVER_TRIAGE', options: opts('SERVER_TRIAGE', { include_spark: true, include_crashes: true, crash_last_n: 3, rollups_hours: 168, logs: [{ file: 'latest.log', mode: 'TAIL', tail_lines: 5000 }] }) },
    { id: 'WATCHTOWER_BUG', options: opts('WATCHTOWER_BUG', { include_crashes: true, crash_last_n: 1 }) },
    { id: 'FULL_EVIDENCE', options: opts('FULL_EVIDENCE', { include_live_history: true, live_history_minutes: 0, logs: [{ file: 'latest.log', mode: 'FULL', tail_lines: 0 }] }) },
  ],
  logs: [
    { name: 'latest.log', size: 6 * MB, mtime: 1, gz: false },
    { name: '2026-11-24-1.log.gz', size: 1 * MB, mtime: 1, gz: true },
  ],
  crashes: [
    { file: 'crash-2026-11-25_13.29.05-server.txt', label: 'Crash on 25 Nov', mtime: 3, size: 100000 },
    { file: 'crash-2026-11-25_09.02.41-server.txt', label: 'Crash on 25 Nov', mtime: 2, size: 120000 },
    { file: 'crash-2026-11-25_01.15.00-server.txt', label: 'Crash on 25 Nov', mtime: 1, size: 3 * MB },
  ],
  spark: [{ name: 'tick-2026-11-25.sparkprofile', size: 2 * MB, mtime: 3, source_path: 'config/spark/tick-2026-11-25.sparkprofile' }],
  stores: {
    live_history: { present: true, size: 3 * MB }, ops_cache: { present: true, size: 1 * MB },
    performance_rollups: { present: true, size: 2 * MB }, server_properties: { present: true, size: 1000 },
    server_toml: { present: false }, snapshot: { present: true, size: 500000 }, state: { present: true, size: 60000 },
    watchtower_conf: { present: true, size: 2000 },
  },
} as unknown as WireSupportCatalog;

const cat = buildCatalog(RAW);

test('a preset fills the settings and keeps its own label', () => {
  const c = customFromPreset(cat, 'SERVER_TRIAGE');
  assert.equal(c.logs['latest.log'], 'full', 'logs go in whole now');
  assert.equal(c.logs['2026-11-24-1.log.gz'], 0);
  assert.equal(c.crashN, 3);
  assert.equal(c.spark, true);
  assert.equal(c.rollupsHours, 168);
  assert.equal(c.liveMinutes, -1);
  assert.equal(currentLabel(cat, 'SERVER_TRIAGE', c), 'SERVER_TRIAGE');
  const full = customFromPreset(cat, 'FULL_EVIDENCE');
  assert.equal(full.logs['latest.log'], 'full');
  assert.equal(full.liveMinutes, 0);
});

test('changing any setting switches the label to Custom; changing it back restores the preset', () => {
  const c = customFromPreset(cat, 'QUICK');
  const changed = { ...c, logs: { ...c.logs, '2026-11-24-1.log.gz': 'full' as const } };
  assert.equal(currentLabel(cat, 'QUICK', changed), 'CUSTOM');
  assert.equal(sameSettings(changed, c), false);
  assert.equal(currentLabel(cat, 'QUICK', { ...changed, logs: { ...changed.logs, '2026-11-24-1.log.gz': 0 } }), 'QUICK');
  assert.equal(currentLabel(cat, 'QUICK', { ...c, hidePlayerNames: true }), 'CUSTOM');
  assert.equal(currentLabel(cat, 'QUICK', { ...c, note: 'hi' }), 'CUSTOM');
});

test('a preset sends the same choices the preset holds', () => {
  const p = customPayload(cat, 'SERVER_TRIAGE', customFromPreset(cat, 'SERVER_TRIAGE'));
  assert.equal(p.preset, 'SERVER_TRIAGE');
  assert.deepEqual(p.logs, [{ file: 'latest.log', mode: 'FULL', tail_lines: 0 }]);
  assert.equal(p.include_crashes, true);
  assert.equal(p.crash_last_n, 3);
  assert.deepEqual(p.crash_files, []);
  assert.equal(p.include_spark, true);
  assert.equal(p.rollups_hours, 168);
  assert.equal(p.include_live_history, false);
  assert.equal(p.quality_gate_override, false);
  assert.equal(customPayload(cat, 'QUICK', customFromPreset(cat, 'QUICK'), true).quality_gate_override, true);
});

test('custom choices go out exactly as picked', () => {
  const c = customFromPreset(cat, 'QUICK');
  const mine = {
    ...c,
    logs: { 'latest.log': 20000, '2026-11-24-1.log.gz': 'full' as const },
    crashMode: 'pick' as const,
    crashFiles: ['crash-2026-11-25_09.02.41-server.txt', 'crash-2026-11-25_01.15.00-server.txt'],
    spark: true,
    sparkFiles: ['tick-2026-11-25.sparkprofile'],
    rollupsHours: 336,
    liveMinutes: 180,
    details: { ...c.details, include_jvm_flags: true, include_conf: false },
    hidePlayerNames: true,
    note: '  Lag since 13:00.  ',
  };
  const p = customPayload(cat, 'QUICK', mine);
  assert.equal(p.preset, 'CUSTOM');
  assert.deepEqual(p.logs, [
    { file: 'latest.log', mode: 'TAIL', tail_lines: 20000 },
    { file: '2026-11-24-1.log.gz', mode: 'FULL', tail_lines: 0 },
  ]);
  assert.equal(p.include_latest_log_tail, true);
  assert.equal(p.include_crashes, true);
  assert.deepEqual(p.crash_files, mine.crashFiles);
  assert.equal(p.crash_last_n, 0);
  assert.ok((p.max_crash_files as number) >= 2);
  assert.deepEqual(p.spark_paths, ['config/spark/tick-2026-11-25.sparkprofile']);
  assert.equal(p.rollups_hours, 336);
  assert.equal(p.include_rollups, true);
  assert.equal(p.include_live_history, true);
  assert.equal(p.live_history_minutes, 180);
  assert.equal(p.include_jvm_flags, true);
  assert.equal(p.include_conf, false);
  assert.equal(p.hide_player_names, true);
  assert.equal(p.note, 'Lag since 13:00.');
  assert.equal(p.all_evidence, false);
});

test('everything off sends nothing to collect', () => {
  const c = customFromPreset(cat, 'SERVER_TRIAGE');
  const off = { ...c, logs: { 'latest.log': 0 as const, '2026-11-24-1.log.gz': 0 as const }, crashN: 0, spark: false, rollupsHours: 0, liveMinutes: -1 };
  const p = customPayload(cat, 'SERVER_TRIAGE', off);
  assert.deepEqual(p.logs, []);
  assert.equal(p.include_latest_log_tail, false);
  assert.equal(p.include_crashes, false);
  assert.equal(p.include_spark, false);
  assert.equal(p.include_rollups, false);
  assert.equal(p.include_live_history, false);
  assert.equal('rollups_hours' in p, false);
  assert.deepEqual(customSelection(off), { logs: false, crashes: false, spark: false, records: true });
});

test('size estimate follows the choices', () => {
  const c = customFromPreset(cat, 'QUICK');
  const base = estimateCustom(cat, 'QUICK', c)!;
  // latest.log whole, at the zip ratio, plus fixed files, ops cache, settings, rollups.
  assert.equal(base.logs, Math.ceil(6 * MB * TEXT_ZIP_RATIO));
  assert.equal(base.crashes, 0);
  const more = estimateCustom(cat, 'QUICK', { ...c, logs: { ...c.logs, '2026-11-24-1.log.gz': 'full' } })!;
  assert.equal(more.logs, base.logs + 1 * MB, 'a packed log counts at its packed size');
  assert.ok(more.total > base.total);
  const crashes = estimateCustom(cat, 'QUICK', { ...c, crashN: 3 })!;
  // The third crash is 3 MB but each crash is capped at 2 MB.
  assert.equal(crashes.crashes, Math.ceil(100000 * TEXT_ZIP_RATIO) + Math.ceil(120000 * TEXT_ZIP_RATIO) + Math.ceil(2 * MB * TEXT_ZIP_RATIO));
  const picked = estimateCustom(cat, 'QUICK', { ...c, crashMode: 'pick', crashFiles: ['crash-2026-11-25_13.29.05-server.txt'] })!;
  assert.equal(picked.crashes, Math.ceil(100000 * TEXT_ZIP_RATIO));
  const noHistory = estimateCustom(cat, 'QUICK', { ...c, rollupsHours: 0 })!;
  // WatchTower's own records are text too, so they count at the zip ratio like logs.
  assert.equal(base.history - noHistory.history, Math.ceil(2 * MB * TEXT_ZIP_RATIO));
  assert.equal(base.total - base.logs - base.history - base.details, 20 * 1024 + Math.ceil(1 * MB * TEXT_ZIP_RATIO), 'fixed files plus the zipped ops cache');
});

test('a Quick pack on a busy server fits on Discord', async () => {
  const { supportCatalog } = await import('../scripts/mock-stage7');
  const busy = buildCatalog((supportCatalog() as { body: WireSupportCatalog }).body);
  const q = estimateCustom(busy, 'QUICK', customFromPreset(busy, 'QUICK'))!;
  assert.ok(q.total < 10 * MB, `Quick pack is ${(q.total / MB).toFixed(1)} MB zipped`);
});

test('no sizes from the server means no estimate', () => {
  const bare = buildCatalog({ ...RAW, logs: [], crashes: [], spark: [] } as WireSupportCatalog);
  assert.equal(sizesKnown(bare), false);
  assert.equal(estimateCustom(bare, 'QUICK', customFromPreset(bare, 'QUICK')), null);
  assert.match(customAnswerLine('CUSTOM', null), /can’t tell the size/);
  assert.match(customAnswerLine('CUSTOM', 1.5 * MB), /^Custom pack\. About 1\.5 MB zipped\./);
});

test('no dash characters in the custom copy', async () => {
  const fs = await import('node:fs');
  for (const f of ['src/pages/support/custom.ts']) assert.equal(/[–—]/.test(fs.readFileSync(f, 'utf8')), false, f);
});

test('the Custom card starts with latest.log and the newest crash reports ticked, records as Quick', () => {
  const c = customFromPreset(cat, 'CUSTOM');
  assert.equal(c.logs['latest.log'], 'full');
  assert.equal(c.logs['2026-11-24-1.log.gz'], 0);
  assert.equal(c.crashMode, 'newest');
  assert.equal(c.crashN, 3);
  const quick = customFromPreset(cat, 'QUICK');
  assert.equal(c.rollupsHours, quick.rollupsHours);
  assert.deepEqual(c.details, quick.details);
});

test('Custom sends preset CUSTOM with explicit file lists, even when the ticks equal a preset', () => {
  const c = customFromPreset(cat, 'CUSTOM');
  const body = customPayload(cat, 'QUICK', c, false, true);
  assert.equal(body.preset, 'CUSTOM');
  assert.deepEqual(body.logs, [{ file: 'latest.log', mode: 'FULL', tail_lines: 0 }]);
  assert.equal(body.crash_last_n, 3);
});
