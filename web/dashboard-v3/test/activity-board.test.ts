import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { WireActivity } from '../src/api/wire.gen';
import { ariaDayColumns } from '../src/kit/charts/boardChartsView';
import {
  ACTIVITY_KIND_ORDER,
  AUDIT_HREF,
  DEFAULT_SELECTED_KINDS,
  FOOTER_NOTE,
  STRIP_LEAD,
  buildActivityView,
  buildDayColumns,
  dayOpenByDefault,
  onlyWhoLabel,
  summarizeDayRows,
  type ActivityKind,
} from '../src/pages/activity/view';

const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const activity = JSON.parse(read('../mock/routes/activity.json')) as WireActivity;

const NOW = new Date('2026-10-31T21:46:00Z');
const ALL = Object.fromEntries(ACTIVITY_KIND_ORDER.map((k) => [k, true])) as Record<ActivityKind, boolean>;
const opts = (range: '24h' | '7d' | '30d', extra: Partial<Parameters<typeof buildActivityView>[1]> = {}) => ({
  range,
  selectedKinds: { ...DEFAULT_SELECTED_KINDS },
  query: '',
  player: '',
  dayKey: null,
  foldSessions: true,
  ...extra,
});

function windowOf(hours: number): WireActivity {
  const cutoff = NOW.getTime() - hours * 3_600_000;
  return {
    ...activity,
    hours,
    events: activity.events.filter((e) => Date.parse(e.time) >= cutoff),
    incident_stories: activity.incident_stories,
  };
}

test('day group names read like the board: Today, Yesterday, then weekday and date', () => {
  const v = buildActivityView(windowOf(720), opts('30d'), NOW, 'UTC');
  const names = v.days.map((d) => d.name);
  assert.equal(names[0], 'Today · Sat 31 Oct');
  assert.equal(names[1], 'Yesterday · Fri 30 Oct');
  assert.ok(names.includes('Wed 28 Oct'));
  assert.ok(names.includes('Tue 20 Oct'));
  assert.ok(names.every((n) => !/This week/.test(n)));
});

test('day summaries join counts with a middle dot and say nothing of the picked types in lowercase', () => {
  const rows = (kind: ActivityKind) => ({
    id: kind, time: '2026-10-31T03:00:00Z', clock: '03:00', dayKey: '2026-10-31', kind, tag: 'x',
    tone: 'ink' as const, title: 't', lines: [], sourceText: 's',
  });
  const s = summarizeDayRows([rows('problems'), rows('server'), rows('server')]);
  assert.equal(s.text, '1 problem · 2 starts and stops');
  assert.equal(s.tone, 'needs');
  assert.equal(summarizeDayRows([]).text, 'nothing of the picked types');
});

test('the day picker keeps the 7 day labels and thins the 30 day labels to every fifth day', () => {
  const v7 = buildActivityView(windowOf(168), opts('7d', { selectedKinds: ALL }), NOW, 'UTC');
  const c7 = buildDayColumns(v7.dailyBars, '7d', ALL);
  assert.equal(c7.length, 7);
  assert.deepEqual(c7.map((c) => c.label), ['Sun 25', 'Mon 26', 'Tue 27', 'Wed 28', 'Thu 29', 'Fri 30', 'Sat 31']);
  assert.equal(c7[6]!.name, 'Sat 31 Oct');
  assert.equal(c7[6]!.id, '2026-10-31');

  const v30 = buildActivityView(windowOf(720), opts('30d', { selectedKinds: ALL }), NOW, 'UTC');
  const c30 = buildDayColumns(v30.dailyBars, '30d', ALL);
  assert.equal(c30.length, 30);
  assert.equal(c30[29]!.label, '31');
  assert.equal(c30[24]!.label, '26');
  assert.equal(c30[28]!.label, '');
  assert.equal(c30[0]!.label, '');
  assert.equal(c30[4]!.label, '6');

  assert.deepEqual(buildDayColumns([], '24h', ALL), []);
});

test('day columns stack only the picked types, crashes on top, and a day with nothing has no parts', () => {
  const picked = { ...DEFAULT_SELECTED_KINDS };
  const v = buildActivityView(windowOf(168), opts('7d', { selectedKinds: picked }), NOW, 'UTC');
  const cols = buildDayColumns(v.dailyBars, '7d', picked);
  const fri = cols.find((c) => c.id === '2026-10-30')!;
  assert.deepEqual(fri.parts.map((p) => p.id), ['server', 'crashes']);
  assert.ok(fri.parts.every((p) => p.value > 0));
  assert.equal(fri.parts.find((p) => p.id === 'crashes')!.tone, 'act-crash');
  assert.equal(fri.parts.find((p) => p.id === 'server')!.tone, 'act-server');
  assert.ok(fri.parts.every((p) => ['crashes', 'problems', 'changes', 'server'].includes(p.id)));
  const sat25 = cols[0]!;
  assert.equal(sat25.parts.length, 0);
});

test('the strip ignores the search text, as the board does, but follows the player filter', () => {
  const plain = buildActivityView(windowOf(168), opts('7d', { selectedKinds: ALL }), NOW, 'UTC');
  const searched = buildActivityView(windowOf(168), opts('7d', { selectedKinds: ALL, query: 'jei' }), NOW, 'UTC');
  assert.deepEqual(searched.dailyBars.map((b) => b.total), plain.dailyBars.map((b) => b.total));
  const ella = buildActivityView(windowOf(168), opts('7d', { selectedKinds: ALL, player: 'ella' }), NOW, 'UTC');
  assert.ok(ella.dailyBars.reduce((a, b) => a + b.total, 0) < plain.dailyBars.reduce((a, b) => a + b.total, 0));
});

test('the spoken strip lead matches the board', () => {
  const v = buildActivityView(windowOf(168), opts('7d'), NOW, 'UTC');
  const cols = buildDayColumns(v.dailyBars, '7d', DEFAULT_SELECTED_KINDS);
  const totals = cols.map((c) => c.parts.reduce((a, p) => a + p.value, 0));
  const aria = ariaDayColumns(STRIP_LEAD, cols.map((c, i) => ({ label: c.name ?? c.label, total: totals[i]! })));
  assert.match(aria, /^Events per day of the picked types, oldest first: Sun 25 Oct 0, Mon 26 Oct \d+,/);
  assert.match(aria, /Sat 31 Oct \d+\.$/);
});

test('a filtered day shows its weekday in the chip', () => {
  const v = buildActivityView(windowOf(168), opts('7d', { dayKey: '2026-10-30' }), NOW, 'UTC');
  assert.equal(v.activeDayLabel, 'Fri 30 Oct');
});

test('days open by default as on the board: filtering, today, or a past week day with picked rows', () => {
  const v = buildActivityView(windowOf(720), opts('30d'), NOW, 'UTC');
  const by = (key: string) => v.days.find((d) => d.dayKey === key)!;
  assert.equal(dayOpenByDefault(by('2026-10-31'), false), true);
  assert.equal(dayOpenByDefault(by('2026-10-30'), false), true);
  assert.equal(dayOpenByDefault(by('2026-10-20'), false), false);
  assert.equal(dayOpenByDefault(by('2026-10-20'), true), true);
});

test('page copy: the only-who link uses a curly apostrophe, the footer names commands, the audit link is panel=audit', () => {
  assert.equal(onlyWhoLabel('ella'), 'Only ella’s activity');
  assert.match(FOOTER_NOTE, /Commands show when the log records them\./);
  assert.match(FOOTER_NOTE, /^WatchTower reads this from latest\.log and from scans of the mods and config folders\./);
  assert.equal(AUDIT_HREF, '?tab=settings&panel=audit');
  const page = read('../src/pages/activity/ActivityPage.tsx');
  assert.ok(!/section:\s*'audit'/.test(page), 'the page must not use the older section= param');
  assert.ok(page.includes('AUDIT_HREF'));
});

test('activity board copy has no en or em dashes', () => {
  const v = buildActivityView(windowOf(720), opts('30d'), NOW, 'UTC');
  const blob = JSON.stringify([v.days.map((d) => d.name), FOOTER_NOTE, STRIP_LEAD, onlyWhoLabel('a')]);
  assert.doesNotMatch(blob, new RegExp(`[${String.fromCharCode(0x2013, 0x2014)}]`));
});

test('stops and restart warnings use the board words, and keep the log line as evidence', () => {
  const data: WireActivity = {
    count: 2, hours: 168, incident_stories: [],
    events: [
      { time: '2026-10-29T06:54:00Z', type: 'restart_scheduled', detail: '[Restart] Server will restart in 5 minutes', source: 'scan' },
      { time: '2026-10-29T07:00:00Z', type: 'clean_stop', detail: 'Stopping server', source: 'scan',
        evidence: [{ file: 'latest.log', line: 3117, quote: '[07:00:00] [Server thread/INFO]: Stopping server' }] },
    ],
  };
  const v = buildActivityView(data, opts('7d'), NOW, 'UTC');
  const rows = v.days.flatMap((d) => d.rows);
  const stop = rows.find((r) => r.title === 'Server stopped cleanly')!;
  assert.ok(stop);
  assert.deepEqual(stop.lines, ['[07:00:00] [Server thread/INFO]: Stopping server']);
  const warn = rows.find((r) => r.title === 'Restart warning sent to players')!;
  assert.ok(warn);
  assert.equal(warn.note, 'server will restart in 5 minutes');
});

test('mock: 27 players are on now, matching Overview, and the Friday crash is back at 07:47', () => {
  const joins = new Map<string, number>();
  for (const e of activity.events) {
    if (e.type === 'player_join' && e.player) joins.set(e.player, Math.max(joins.get(e.player) ?? 0, Date.parse(e.time)));
  }
  const leaves = new Map<string, number>();
  for (const e of activity.events) {
    if (e.type === 'player_leave' && e.player) leaves.set(e.player, Math.max(leaves.get(e.player) ?? 0, Date.parse(e.time)));
  }
  const on = [...joins].filter(([who, t]) => (leaves.get(who) ?? 0) < t);
  assert.equal(on.length, 27);
  const crash = activity.events.find((e) => e.type === 'crash' && e.time.startsWith('2026-10-30'))!;
  assert.equal(crash.time, '2026-10-30T07:44:12Z');
  assert.ok(activity.events.some((e) => e.type === 'server_start' && e.time === '2026-10-30T07:47:00Z'));
});

test('mock: no event type the server does not write', () => {
  const allowed = new Set([
    'player_join', 'player_leave', 'command', 'tick_lag', 'lag_incident', 'backup_job', 'server_start', 'clean_stop',
    'crash', 'oom', 'restart_scheduled', 'mod_jar_added', 'mod_jar_updated', 'mod_jar_removed', 'config_changed', 'config_resaved',
  ]);
  for (const e of activity.events) assert.ok(allowed.has(e.type), `unexpected ${e.type}`);
});

test('no Activity class name is defined by another stylesheet', () => {
  const root = fileURLToPath(new URL('../src/', import.meta.url));
  const own = join(root, 'pages/activity/activity.css');
  const classes = (css: string) => new Set(css.match(/\.ac-[a-z0-9-]+/g) ?? []);
  const mine = classes(readFileSync(own, 'utf8'));
  assert.ok(mine.size > 20);
  const walk = (dir: string, out: string[] = []): string[] => {
    for (const n of readdirSync(dir)) {
      const p = join(dir, n);
      if (statSync(p).isDirectory()) walk(p, out);
      else if (n.endsWith('.css') && p !== own) out.push(p);
    }
    return out;
  };
  const clashes: string[] = [];
  for (const file of walk(root)) {
    for (const c of classes(readFileSync(file, 'utf8'))) if (mine.has(c)) clashes.push(`${c} in ${file}`);
  }
  assert.deepEqual(clashes, []);
});
