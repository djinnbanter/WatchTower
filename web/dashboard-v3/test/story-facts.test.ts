import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const meta = JSON.parse(fs.readFileSync(path.join(root, 'mock/routes/overview-meta.json'), 'utf8'));

test('overview mock tells the Degraded Overview story', () => {
  assert.equal(meta.status.status, 'warning');
  assert.equal(meta.status.grade, 'degraded');
  assert.equal(meta.status.grade_word, 'Degraded');
  assert.equal(meta.scorecard.grade, meta.status.grade);
  assert.equal(meta.safe_restart.context.players_online, 27);
  assert.equal(meta.uptime.java_uptime_sec, 136740);
  assert.equal(meta.safe_restart.context.disk_use_pct, 61);
  assert.equal(meta.disk_nudge.disk_free_gb, 387);
});

const read = (name: string) => JSON.parse(fs.readFileSync(path.join(root, 'mock/routes', name), 'utf8'));

test('live mock agrees with the degraded story', () => {
  const live = read('live.json');
  assert.equal(live.latest.players_online, 27);
  assert.equal(live.latest.tps, 18.8);
  assert.equal(live.latest.mspt, 52);
  assert.equal(live.latest.heap_mb.max, 14336);
  assert.equal(Math.round((live.latest.heap_mb.used / live.latest.heap_mb.max) * 100), 74);
  assert.equal(live.latest.disk_use_pct, 61);
  // live sends no pregen field, so the story is pinned through meta.safe_restart.context.pregen_active.
  assert.equal(meta.safe_restart.context.pregen_active, true);
});

test('the open count is the in-queue, unreviewed rows in ops-cache, in meta and in peek', () => {
  const ops = read('ops-cache.json');
  const peek = read('issues-peek.json');
  const acks = read('issues-acks.json').acknowledged_issues as Record<string, unknown>;
  const open = ops.issues_list.filter(
    (r: { in_queue: boolean; ledger: boolean; key: string }) => r.in_queue && (r.ledger || !(r.key in acks)),
  ).length;
  assert.ok(ops.issues_list.length >= 8);
  assert.equal(meta.status.open_issue_count, open);
  assert.equal(ops.status.open_issue_count, open);
  assert.equal(peek.status.open_issue_count, open);
});

test('the issue list tells the 31 Oct rows, two reviewed and seven open', () => {
  const ops = read('ops-cache.json');
  const acks = read('issues-acks.json').acknowledged_issues as Record<string, unknown>;
  const rows = ops.issues_list as { key: string; kind: string; severity: string; ledger: boolean; status: string; steps: string[]; link?: string; metrics?: unknown }[];
  const kinds = new Set(rows.map((r) => r.kind));
  for (const k of ['lag', 'crash', 'mod', 'issue', 'boot_warn', 'log_stale']) assert.ok(kinds.has(k), k);
  assert.equal(rows.find((r) => r.kind === 'lag')?.severity, 'warning');
  assert.equal(rows.find((r) => r.kind === 'crash')?.severity, 'critical');
  assert.equal(rows.filter((r) => r.key in acks && !r.ledger).length, 2, 'two already reviewed rows');
  assert.ok(!rows.some((r) => r.key in acks && r.ledger), 'no reviewed row has a reopened ledger');
  for (const r of rows) {
    assert.ok(r.steps.length > 0, r.key);
    assert.ok(r.link, r.key);
    assert.ok(r.metrics, r.key);
  }
});

test('crashes mock and status blocks agree on 1 unreviewed Create crash and reviewed history', () => {
  const ops = read('ops-cache.json');
  const peek = read('issues-peek.json');
  const crashes = read('crashes.json');
  const acks = read('crashes-acks.json').acknowledged_crashes as Record<string, unknown>;
  assert.equal(crashes.unreviewed, 1);
  assert.equal(crashes.unreviewed_groups, 1);
  assert.equal(meta.status.unreviewed_crashes, 1);
  assert.equal(meta.status.unreviewed_crash_groups, 1);
  assert.equal(ops.status.unreviewed_crashes, 1);
  assert.equal(ops.status.unreviewed_crash_groups, 1);
  assert.equal(peek.status.unreviewed_crashes, 1);
  assert.equal(peek.status.unreviewed_crash_groups, 1);

  const first = crashes.groups[0];
  assert.equal(first.unreviewed, 1);
  assert.match(first.members[0].file, /2026-10-30_07\.44\.12/);
  assert.equal(first.members[0].primary_mod_id, 'create');

  const allFiles = crashes.groups.flatMap((g: { members: { file: string; acknowledged: boolean }[] }) => g.members);
  assert.ok(allFiles.some((m: { file: string; acknowledged: boolean }) => m.file.includes('2026-10-12') && m.acknowledged));
  assert.ok(allFiles.some((m: { file: string; acknowledged: boolean }) => m.file.includes('2026-10-20') && m.acknowledged));
  assert.ok(allFiles.some((m: { file: string; acknowledged: boolean }) => m.file.includes('2026-10-10') && m.acknowledged));
  assert.ok(allFiles.some((m: { file: string; acknowledged: boolean }) => m.file.includes('2026-09-26') && m.acknowledged));
  for (const m of allFiles) {
    if (m.acknowledged) assert.ok(m.file in acks, `acked file missing from crashes-acks: ${m.file}`);
  }
});

test('logs-content mock covers 21:30 to 21:46 with NeoForge, vanilla, chat and stack traces', () => {
  const logs = read('logs-content.json');
  assert.equal(logs.file, 'latest.log');
  assert.match(logs.content, /\[21:30:/);
  assert.match(logs.content, /\[21:46:/);
  assert.match(logs.content, /\[spark\/\]:/);
  assert.match(logs.content, /<Kestrel_>/);
  assert.match(logs.content, /Can't keep up/);
  assert.match(logs.content, /Contraption|ControlsBlockEntity/);
});

test('activity mock holds SAMPLE.md events across windows and incident stories', () => {
  const act = read('activity.json');
  assert.ok(Array.isArray(act.events) && act.events.length >= 15);
  assert.ok(Array.isArray(act.incident_stories) && act.incident_stories.length >= 1);
  const types = new Set(act.events.map((e: { type: string }) => e.type));
  for (const t of ['player_join', 'player_leave', 'command', 'tick_lag', 'lag_incident', 'backup_job', 'server_start']) {
    assert.ok(types.has(t), `missing activity type ${t}`);
  }
  assert.ok(act.events.some((e: { evidence?: unknown[] }) => Array.isArray(e.evidence) && e.evidence.length > 0));
});

test('no mock route file contains em or en dashes', () => {
  const files = fs.readdirSync(path.join(root, 'mock/routes')).filter((f) => f.endsWith('.json'));
  for (const f of files) {
    const raw = fs.readFileSync(path.join(root, 'mock/routes', f), 'utf8');
    assert.ok(!/[–—]/.test(raw), `em/en dash in ${f}`);
  }
});

test('Stage 5 mocks align with SAMPLE.md server story', () => {
  const live = read('live.json');
  const ops = read('ops-cache.json');
  const samples = read('samples.json');
  const dash = read('performance-dashboard.json');
  const rollups = read('performance-rollups.json');
  const audit = read('config-audit.json');
  const spList = read('spark-profiles.json');
  const spDetail = read('spark-profile.json');
  const spTree = read('spark-tree.json');

  assert.equal(live.latest.mem_total_gb, 24);
  assert.equal(live.latest.disk_free_gb, 387);
  assert.equal(live.latest.max_players, 40);
  assert.equal(live.latest.jvm_health_live.xmx_gb, 14);
  assert.equal(live.storage.total_gb, 1000);

  assert.equal(ops.startup_profile.boot_history.length, 12);
  assert.ok(Array.isArray(ops.startup_profile.phases) && ops.startup_profile.phases.length === 5);
  assert.ok(Array.isArray(ops.world_pressure.dimensions) && ops.world_pressure.dimensions.length >= 3);
  assert.ok(ops.world_pressure.classifiers.some((c: { evidence?: { items?: number } }) => c.evidence?.items === 2200));
  assert.ok(ops.backups_live.inventory.length >= 1);
  assert.ok(ops.disk_projection.days_until_full > 0);
  assert.ok(Array.isArray(ops.activity.events) && ops.activity.events.length >= 1);

  assert.ok(Array.isArray(samples.mspt) && samples.mspt.length > 0);
  assert.equal(samples.mspt[samples.mspt.length - 1].v, 52);
  assert.equal(samples.tps[samples.tps.length - 1].v, 18.8);
  assert.equal(samples.players[samples.players.length - 1].v, 27);

  assert.equal(dash.summary_extended.players_peak, 31);
  assert.equal(dash.ram_sizing.xmx_gb, 14);
  assert.equal(dash.ram_sizing.host_mem_gb, 24);
  assert.ok(Array.isArray(rollups.rows) && rollups.rows.length >= 14);
  assert.equal(Math.round(rollups.rows[rollups.rows.length - 1].disk_free_gb_avg), 387);

  assert.ok(Array.isArray(audit.properties) && audit.properties.length >= 3);

  assert.ok(spList.profiles.length >= 2);
  assert.match(spList.profiles[0].source_file, /spark-homestead-latest/);
  assert.equal(spDetail.spark_profile.context.players, 27);
  assert.equal(spDetail.spark_profile.context.jvm_heap.max_mb, 14336);
  assert.ok(Array.isArray(spTree.tree.threads) && spTree.tree.threads.length >= 1);
});

test('Stage 6 mocks align with SAMPLE.md mod inventory, updates, and backups', () => {
  const ops = read('ops-cache.json');
  const rep = read('reports-latest.json');
  const mrStatus = read('modrinth-status.json');
  const backups = read('mods-mutate-backups.json');

  assert.equal(ops.running_mods.count, 146);
  assert.equal(ops.running_mods.mods.length, 146);
  assert.equal(ops.mods_inventory.jar_count, 146);
  assert.equal(rep.facts.minecraft.mod_count, 146);
  assert.equal(rep.facts.optional.mods.length, 147);

  const byId = new Map<string, Record<string, unknown>>(
    rep.facts.optional.mods.map((m: Record<string, unknown>) => [String(m.id), m]),
  );
  assert.equal(byId.get('neoforge')?.version, '21.1.233');
  assert.equal(byId.get('watchtower')?.version, '2.0.0');
  assert.equal(byId.get('farmersdelight')?.version, '1.2.6');
  assert.equal(byId.get('farmersdelight')?.modrinth_outdated, false);
  assert.equal(byId.get('supplementaries')?.version, '3.1.10');
  assert.equal(byId.get('moonlight')?.version, '2.13.4');

  const updates = rep.facts.optional.modrinth_updates as Array<{ mod_id: string }>;
  assert.ok(!updates.some((u) => u.mod_id === 'farmersdelight'), 'farmersdelight already 1.2.6 with no update waiting');
  assert.ok(updates.some((u) => u.mod_id === 'create'), 'create update present');

  const changed = ops.mods_inventory.diff.changed as Array<{ mod_id: string; prev_version: string; version: string }>;
  assert.equal(changed.length, 8, "the three from SAMPLE.md plus five more updated jars for the Changes table");
  assert.ok(changed.some((c) => c.mod_id === 'supplementaries' && c.prev_version === '3.0.4' && c.version === '3.1.10'));
  assert.ok(changed.some((c) => c.mod_id === 'moonlight' && c.prev_version === '2.11.0' && c.version === '2.13.4'));
  assert.ok(changed.some((c) => c.mod_id === 'farmersdelight' && c.prev_version === '1.2.5' && c.version === '1.2.6'));

  assert.ok(ops.issues_list.some((i: { key: string }) => i.key === 'mod:jei-duplicate'));
  assert.ok(ops.mod_issues.entries.some((e: { mod_id: string }) => e.mod_id === 'jei'));

  assert.equal(mrStatus.enabled, true);
  assert.equal(mrStatus.running, false);
  assert.equal(backups.backups.length, 3);
  assert.ok(backups.backups.some((b: { mod_id: string; actor_name: string }) => b.mod_id === 'supplementaries' && b.actor_name === 'ella'));
  assert.ok(backups.backups.some((b: { mod_id: string; actor_name: string }) => b.mod_id === 'moonlight' && b.actor_name === 'ella'));
  assert.ok(backups.backups.some((b: { mod_id: string; from_version: string; to_version: string }) => b.mod_id === 'create' && b.from_version === '5.1.2' && b.to_version === '6.0.6'));

  const modsDataSrc = fs.readFileSync(path.join(root, 'scripts/mock-mods-data.ts'), 'utf8');
  assert.ok(!/[\u2013\u2014]/.test(modsDataSrc), 'no em/en dash in mock-mods-data.ts');
});
