import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

// F2 Task 1: the preview fixtures must carry the numbers the Concept 9 boards draw, and they must add up across routes.
// Shape validity is checked by contract.test.ts; this file checks the sums and the story.
const here = path.dirname(fileURLToPath(import.meta.url));
const dir = path.join(here, '..', 'mock', 'routes');
const load = (name: string) => JSON.parse(fs.readFileSync(path.join(dir, `${name}.json`), 'utf8')) as any;
const r1 = (n: number) => Math.round(n * 10) / 10;
const sum = (a: number[]) => a.reduce((s, x) => s + x, 0);
const median = (a: number[]) => {
  const v = [...a].sort((x, y) => x - y);
  const m = Math.floor(v.length / 2);
  return v.length % 2 ? v[m]! : (v[m - 1]! + v[m]!) / 2;
};

test('Last start: five phases add up to 142.0 s, in the board order and sizes', () => {
  const p = load('ops-cache').startup_profile;
  assert.deepEqual(p.phases.map((x: any) => x.id), ['construct', 'registry_freeze', 'common_setup', 'datapack_load', 'server_start']);
  assert.deepEqual(p.phases.map((x: any) => x.sec), [41.6, 27.3, 22.8, 33.1, 17.2]);
  assert.equal(r1(sum(p.phases.map((x: any) => x.sec))), 142.0);
  assert.equal(p.total_sec, 142.0);
  assert.equal(p.slowest[0].phase, 'construct');
  assert.equal(p.slowest[0].sec, 41.6);
});

test('Startup history: twelve starts, the last is the latest, the usual start is 129.0 s', () => {
  const p = load('ops-cache').startup_profile;
  const h = p.boot_history as any[];
  assert.equal(h.length, 12);
  for (const b of h) assert.equal(r1(sum(b.phases.map((x: any) => x.sec))), r1(b.total_sec), b.done_at);
  const last = h[h.length - 1];
  assert.equal(last.total_sec, p.total_sec);
  assert.equal(last.done_at, p.done_at);
  assert.equal(median(h.slice(0, -1).map((b) => b.total_sec)), 129.0);
  assert.equal(r1(p.total_sec - 129.0), 13.0);
  assert.equal(p.compare_to_last_boot.delta_sec, r1(p.total_sec - h[h.length - 2].total_sec));
  assert.deepEqual(h.slice(0, 10).map((b) => b.status), Array(10).fill('ok'));
  assert.deepEqual(h.slice(10).map((b) => b.status), ['warnings', 'warnings']);
  // The 24 sample lines carry no counts (the server caps them); the per-mod and per-kind totals must add up.
  assert.equal(p.warning_event_count, sum(p.warning_mods.map((m: any) => m.total)));
  assert.equal(p.warning_event_count, sum(Object.values(p.warning_totals) as number[]));
  assert.equal(p.warning_mod_count, p.warning_mods.length);
});

test('Disk: 1,000 GB splits into backups 158.9, world 46.2, rest 7.4, other 400.5, free 387', () => {
  const live = load('live');
  const l = live.latest;
  const backups = load('ops-cache').backups_live.inventory_summary.total_gb;
  const rest = r1(l.server_dir_gb - l.world_gb);
  const other = r1(l.disk_total_gb - l.disk_free_gb - backups - l.server_dir_gb);
  assert.equal(l.disk_total_gb, 1000);
  assert.equal(l.disk_free_gb, 387);
  assert.equal(backups, 158.9);
  assert.equal(l.world_gb, 46.2);
  assert.equal(rest, 7.4);
  assert.equal(other, 400.5);
  assert.equal(r1(sum([backups, l.world_gb, rest, other, l.disk_free_gb])), 1000);
  assert.equal(r1(sum(l.by_dimension.map((d: any) => d.gb))), 46.2);
  const s = live.storage;
  assert.equal(s.world_gb, l.world_gb);
  assert.equal(s.server_dir_gb, l.server_dir_gb);
  assert.equal(s.total_gb, 1000);
  assert.equal(r1(sum(s.by_dimension.map((d: any) => d.gb))), 46.2);
});

test('Backups: last one is 18.4 GB and 18.8 h old, disk runway is 19 days', () => {
  const o = load('ops-cache');
  const last = o.backups_live.last_backup;
  assert.equal(r1(last.size_mb / 1024), 18.4);
  assert.equal(last.age_hours, 18.8);
  assert.equal(o.backups_live.inventory[0].file, last.file);
  assert.equal(o.disk_projection.days_until_full, 19.2);
  assert.equal(o.disk_projection.disk_free_gb, 387);
  assert.equal(load('overview-meta').age_hours, 18.8);
});

test('Host memory: 24 GB is Java 13.1, other 1.1, free 9.8', () => {
  const l = load('live').latest;
  assert.equal(l.mem_total_gb, 24);
  assert.equal(l.java_rss_gb, 13.1);
  assert.equal(l.mem_available_gb, 9.8);
  assert.equal(r1(l.mem_total_gb - l.mem_available_gb - l.java_rss_gb), 1.1);
});

test('Pregen: Chunky 43.5% (7d 8h left) and Distant Horizons 21.8% (5h 12m left)', () => {
  const live = load('live');
  assert.equal(live.chunky_pregen.last.pct, 43.5);
  assert.equal(live.chunky_pregen.last.eta, '176:00:00');
  assert.equal(live.dh_pregen.last.pct, 21.8);
  assert.equal(live.dh_pregen.last.eta, '05:12:00');
});

test('This week: tick averages Sun to Sat match the board and the digest', () => {
  const d = load('performance-dashboard');
  const days = d.daily_series.map((x: any) => x.mspt_avg);
  assert.deepEqual(days, [28, 30, 29, 31, 33, 29, 37]);
  assert.equal(Math.round(sum(days) / 7), 31);
  assert.equal(Math.max(...days), 37);
  assert.equal(d.summary_extended.mspt_avg, 31);
  assert.equal(d.period_compare.current.mspt_avg, 31);
  assert.equal(load('weekly-digest').history[0].performance.mspt_avg, 31);
  assert.equal(load('weekly-digest').history[0].crashes.count, 1);
});

test('Issues tick chart: the last hour climbs from 31 ms to 52 ms, steady until 20:58', () => {
  const s = load('samples');
  const base = Date.parse('2026-10-31T20:45:00Z');
  const board = [31, 30, 31, 34, 38, 42, 45, 48, 50, 52, 51, 52, 52];
  const pts = s.mspt as { t: string; v: number }[];
  const at = (min: number) => {
    const want = base + min * 60000;
    return pts.reduce((b, p) => (Math.abs(Date.parse(p.t) - want) < Math.abs(Date.parse(b.t) - want) ? p : b)).v;
  };
  board.forEach((v, i) => assert.ok(Math.abs(at(i * 5) - v) <= 2.5, `minute ${i * 5}: ${at(i * 5)} vs ${v}`));
  const before = pts.filter((p) => Date.parse(p.t) < Date.parse('2026-10-31T20:58:00Z'));
  assert.ok(before.every((p) => p.v >= 29 && p.v <= 33));
  assert.equal(pts[pts.length - 1]!.v, 52);
  assert.equal(load('live').latest.mspt, 52);
});

test('Mods: 146 in mods/, 12 client-only (9 sure, 3 to check), so 134 server mods', () => {
  const o = load('ops-cache');
  assert.equal(o.mods_inventory.jar_count, 146);
  const sum12 = o.mods_light.client_only_mods_summary;
  assert.equal(sum12.detected, 12);
  assert.equal(sum12.likely_removable_count, 9);
  assert.equal(sum12.test_remove_count, 3);
  assert.equal(o.mods_inventory.jar_count - sum12.detected, 134);
});

test('Crashes: counts agree across Overview and Crashes, and the memory crashes sit on the board dates', () => {
  const c = load('crashes');
  const m = load('overview-meta');
  assert.equal(c.unreviewed, m.status.unreviewed_crashes);
  assert.equal(c.unreviewed_groups, m.status.unreviewed_crash_groups);
  assert.equal(sum(c.groups.map((g: any) => g.count)), c.count);
  assert.equal(sum(c.groups.map((g: any) => g.unreviewed)), c.unreviewed);
  const oom = c.groups.find((g: any) => g.failure_kind === 'host_resource');
  assert.deepEqual(oom.members.map((x: any) => x.time).sort(), ['2026-10-12T20:31:14Z', '2026-10-20T21:12:37Z']);
});
