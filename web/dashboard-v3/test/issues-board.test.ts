import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireActivity, WireIssuesPeek, WireLive, WireOpsCache, WireSamples } from '../src/api/wire.gen';
import {
  boardKindOf, clientBar, crashTimeline, foundBy, historyView, hostMemory, isClientOnlyKey, joinRows, needsRowWords, lagChart, lagClimbAt,
  climbStart, metaLine, nearText, restartAfter, shortDate, splitStep, type HistoryItem,
} from '../src/pages/issues/board';

const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const samples = read('samples.json') as WireSamples;
const peek = read('issues-peek.json') as WireIssuesPeek;
const live = read('live.json') as WireLive;
const ops = read('ops-cache.json') as WireOpsCache;
const activity = read('activity.json') as WireActivity;
const Z = 'UTC';
const ms = (iso: string) => Date.parse(iso);

test('board kinds: the six words of the board, then the old tag for the rest', () => {
  const k = (kind: string, key: string, over: Record<string, unknown> = {}) =>
    boardKindOf({ kind, key, source: 'ops', ...over } as never).label;
  assert.equal(k('lag', 'lag:lag-2026-10-31-2058'), 'Lag');
  assert.equal(k('crash', 'crash:unreviewed'), 'Crash');
  assert.equal(k('issue', 'issue:JOIN_PACK_MISMATCH', { issueId: 'JOIN_PACK_MISMATCH' }), 'Join');
  assert.equal(k('issue', 'issue:X', { issueId: 'X', ruleId: 'join.pack_mismatch' }), 'Join');
  assert.equal(k('issue', 'issue:HEAP_AFTER_SAVE', { issueId: 'HEAP_AFTER_SAVE' }), 'Memory');
  assert.equal(k('issue', 'issue:VIEW_DISTANCE_HIGH', { issueId: 'VIEW_DISTANCE_HIGH' }), 'Lag');
  assert.equal(k('mod', 'mod:jei-duplicate'), 'Tidy up');
  assert.equal(k('boot_warn', 'BOOT_WARN:client_only'), 'Tidy up');
  assert.equal(k('issue', 'issue:MOD_UPDATE', { source: 'updates' }), 'Update');
  assert.equal(k('log_stale', 'log_stale'), 'Logs');
  assert.equal(k('boot_err', 'BOOT_ERR:x'), 'Startup');
  assert.equal(k('issue', 'issue:WHO_KNOWS', { source: 'backups' }), 'Backup');
});

test('found by and the plate line use the board words', () => {
  assert.equal(foundBy('join', 'ops'), 'Join check');
  assert.equal(foundBy('crash', 'crashes'), 'Crash report');
  assert.equal(foundBy('lag', 'live'), 'Live sample');
  assert.equal(foundBy('update', 'updates'), 'Modrinth lookup');
  assert.equal(foundBy('mem', 'ops'), 'Host sample');
  assert.equal(foundBy('tidy', 'boot'), 'Mods scan');
  assert.equal(foundBy('other', 'backups'), 'Backup');
  assert.equal(metaLine({ kindId: 'lag', source: 'live', near: '21:46 today', climbText: '20:58' }), 'Seen live \u00B7 started 20:58, still going');
  assert.equal(metaLine({ kindId: 'crash', source: 'crashes', near: 'Fri 30 Oct 07:44' }), 'Crash report \u00B7 Fri 30 Oct 07:44');
  assert.equal(metaLine({ kindId: 'tidy', source: 'boot', near: 'Fri 30 Oct 07:47' }), 'Found at boot \u00B7 Fri 30 Oct 07:47');
  assert.equal(metaLine({ kindId: 'update', source: 'updates', near: '15:40 today' }), 'Modrinth lookup \u00B7 15:40 today');
});

test('times: same day reads "15:40 today", other days read "Fri 30 Oct 07:44"', () => {
  const now = ms('2026-10-31T21:46:00Z');
  assert.equal(nearText(ms('2026-10-31T15:40:00Z'), now, Z), '15:40 today');
  assert.equal(nearText(ms('2026-10-30T07:44:00Z'), now, Z), 'Fri 30 Oct 07:44');
  assert.equal(shortDate(ms('2026-10-27T10:00:00Z'), Z), 'Tue 27 Oct');
});

test('split a step into words and a copyable line', () => {
  assert.deepEqual(splitStep('Clear the pile: /kill @e[type=item,x=-340,y=70,z=1180,distance=..64]'), {
    text: 'Clear the pile with this command:', code: '/kill @e[type=item,x=-340,y=70,z=1180,distance=..64]', copyLabel: 'Copy command',
  });
  assert.deepEqual(splitStep('Send FridayGuest: Your mods do not match the server. Please install Supplementaries 3.1.10.'), {
    text: 'Send FridayGuest this message:', code: 'Your mods do not match the server. Please install Supplementaries 3.1.10.', copyLabel: 'Copy message',
  });
  assert.deepEqual(splitStep('Lower the heap at your next restart: -Xmx12G'), {
    text: 'Lower the heap at your next restart:', code: '-Xmx12G', copyLabel: 'Copy flag',
  });
  assert.deepEqual(splitStep('Open Live and watch the heap line after the next save.'), { text: 'Open Live and watch the heap line after the next save.' });
  assert.deepEqual(splitStep('Stop the server: then wait'), { text: 'Stop the server: then wait' });
  assert.deepEqual(splitStep('Move jei out of mods/.'), { text: 'Move jei out of mods/.' });
});

test('climb detector: the first point after which every point rises or holds', () => {
  const v = (vals: number[]) => vals.map((x, i) => ({ ms: i * 300_000, v: x }));
  assert.equal(climbStart(v([31, 30, 31, 34, 38, 42, 45, 48, 50, 52, 51, 52, 52])), 2 * 300_000);
  assert.equal(climbStart(v([30, 30, 30, 30])), undefined);
  assert.equal(climbStart(v([40, 38, 36, 35])), undefined);
  assert.equal(climbStart(v([30, 34, 33, 40, 44])), 2 * 300_000);
  assert.equal(climbStart(v([30])), undefined);
});

test('climb time comes from the open lag incident in the issues peek', () => {
  assert.equal(lagClimbAt(peek, 'lag-2026-10-31-2058'), ms('2026-10-31T20:58:00Z'));
  assert.equal(lagClimbAt(peek, undefined), ms('2026-10-31T20:58:00Z'));
  const resolved = { ...peek, lag_issues: peek.lag_issues.map((l) => ({ ...l, resolved: true })) } as WireIssuesPeek;
  assert.equal(lagClimbAt(resolved, undefined), undefined);
  assert.equal(lagClimbAt(undefined, undefined), undefined);
});

test('lag chart: 13 bars every 5 minutes from 20:45 to 21:45, tones and words match the board', () => {
  const c = lagChart(samples, ms('2026-10-31T20:58:00Z'), Z)!;
  assert.deepEqual(c.bars.map((b) => b.value), [31, 30, 31, 34, 38, 42, 45, 48, 50, 52, 51, 52, 52]);
  assert.equal(c.bars[0]!.label, '20:45');
  assert.equal(c.bars[12]!.label, '21:45');
  assert.deepEqual(c.bars.map((b) => b.tone), [
    'faint', 'faint', 'faint', 'ink', 'ink', 'ink', 'ink', 'ink', 'ink', 'needs', 'needs', 'needs', 'needs',
  ]);
  assert.equal(c.title, 'Tick time over the last hour, ms');
  assert.equal(c.sub, 'Steady until 20:58, then climbing');
  assert.equal(
    c.aria,
    'Tick time every 5 minutes from 20:45 to 21:45, in ms: 31, 30, 31, 34, 38, 42, 45, 48, 50, 52, 51, 52, 52. The budget is 50 ms. It started climbing at 20:58.',
  );
  assert.deepEqual(c.legend.map((l) => l.label), ['Before the pile', 'Since 20:58', 'Over the 50 ms budget']);
  assert.deepEqual(c.labelEvery, 3);
});

test('lag chart without an incident time falls back to the detector, and says nothing with too few points', () => {
  const c = lagChart(samples, undefined, Z)!;
  assert.match(c.sub, /^Steady until \d\d:\d\d, then climbing$/);
  assert.equal(lagChart({ ...samples, mspt: samples.mspt!.slice(0, 3) } as WireSamples, undefined, Z), undefined);
  assert.equal(lagChart(undefined, undefined, Z), undefined);
});

test('restart: the first server start after the crash', () => {
  assert.equal(restartAfter(activity.events, ms('2026-10-30T07:44:00Z')), ms('2026-10-30T07:47:00Z'));
  assert.equal(restartAfter(activity.events, ms('2026-10-31T00:00:00Z')), undefined);
  assert.equal(restartAfter([], ms('2026-10-30T07:44:00Z')), undefined);
});

test('crash timeline: ran, down 3 minutes, running again', () => {
  const t = crashTimeline({ crashMs: ms('2026-10-30T07:44:00Z'), restartMs: ms('2026-10-30T07:47:00Z'), tz: Z })!;
  assert.equal(t.title, 'Fri 30 Oct, 07:30 to 08:00');
  assert.equal(t.sub, 'Down for 3 minutes, until the restart at 07:47');
  assert.equal(t.aria, 'The server ran until the crash at 07:44, was down for 3 minutes and was running again at 07:47.');
  assert.deepEqual(t.parts.map((p) => p.minutes), [14, 3, 13]);
  assert.deepEqual(t.parts.map((p) => p.tone), ['faint', 'serious', 'faint']);
  assert.deepEqual(t.ticks, ['07:30', '07:44', '07:47', '08:00']);
  assert.deepEqual(t.legend.map((l) => l.label), ['Running', 'Down after the crash']);
});

test('crash timeline: one minute reads singular, a freeze reads as a freeze, still down has no restart', () => {
  const one = crashTimeline({ crashMs: ms('2026-10-30T07:44:00Z'), restartMs: ms('2026-10-30T07:45:00Z'), tz: Z })!;
  assert.equal(one.sub, 'Down for 1 minute, until the restart at 07:45');
  const freeze = crashTimeline({
    crashMs: ms('2026-10-10T03:40:00Z'), restartMs: ms('2026-10-10T03:42:00Z'), freezeMs: 60_000, tz: Z,
  })!;
  assert.equal(freeze.aria, 'The server froze on one tick for 60 seconds at 03:40, stopped itself and was running again at 03:42.');
  assert.equal(freeze.sub, 'Frozen for 60 seconds, down for 2 minutes, until the restart at 03:42');
  assert.deepEqual(freeze.legend.map((l) => l.label), ['Running', 'Down after the freeze']);
  const down = crashTimeline({ crashMs: ms('2026-10-30T07:44:00Z'), tz: Z })!;
  assert.equal(down.aria, 'The server ran until the crash at 07:44 and has not come back yet.');
  assert.equal(down.sub, 'Down since 07:44, no restart yet');
  assert.deepEqual(down.parts.map((p) => p.tone), ['faint', 'serious']);
  assert.equal(crashTimeline({ crashMs: Number.NaN, tz: Z }), undefined);
});

test('join rows: wrong versions with both versions, missing mods with theirs absent', () => {
  const entry = {
    wrong_version: [
      { mod_id: 'supplementaries', server_version: '3.1.10', client_version: '3.0.4' },
      { mod_id: 'moonlight', server_version: '2.13.4', client_version: '2.11.0' },
    ],
    missing: [{ mod_id: 'create', display_name: 'Create', server_version: '6.0.0' }],
  };
  const names = new Map([['supplementaries', 'Supplementaries'], ['moonlight', 'Moonlight Lib']]);
  const rows = joinRows(entry as never, names);
  assert.deepEqual(rows.map((r) => [r.name, r.server, r.theirs]), [
    ['Supplementaries', 'Server 3.1.10', 'Theirs 3.0.4'],
    ['Moonlight Lib', 'Server 2.13.4', 'Theirs 2.11.0'],
    ['Create', 'Server 6.0.0', 'Theirs missing'],
  ]);
  assert.equal(joinRows({ wrong_version: [{ mod_id: 'x' }], missing: [] } as never, new Map())[0]!.name, 'x');
  assert.deepEqual(joinRows(undefined, names), []);
});

test('client-only bar: server mods, sure, check first', () => {
  const c = clientBar(ops.modrinth_scan?.client_only_mods_summary, ops.mods_inventory?.jar_count)!;
  assert.equal(c.title, 'mods/, 146 jars');
  assert.equal(c.sub, '12 of them only work on a player\u2019s client');
  assert.deepEqual(c.segments.map((s) => [s.label, s.value]), [['Server mods', 134], ['Client-only, sure', 9], ['Client-only, check first', 3]]);
  assert.equal(c.aria, '146 jars in mods/: 134 server mods, 9 client-only for sure, 3 to check first');
  assert.equal(clientBar(undefined, 146), undefined);
  assert.equal(clientBar({ detected: 12, likely_removable_count: 9, test_remove_count: 3 } as never, undefined), undefined);
  assert.equal(clientBar({ detected: 0, likely_removable_count: 0, test_remove_count: 0 } as never, 146), undefined);
});

test('host memory bar: Java, other programs, free, from the live sample', () => {
  const m = hostMemory(live.latest)!;
  assert.equal(m.title, 'Host memory, 24 GB');
  assert.equal(m.sub, 'The heap limit is 14 GB');
  assert.deepEqual(m.segments.map((s) => [s.label, s.value]), [['Java', 13.1], ['Other', 1.1], ['Free', 9.8]]);
  assert.equal(m.aria, 'Host memory 24 GB: Java uses 13.1 GB, other programs 1.1 GB and 9.8 GB is free');
  assert.equal(hostMemory({ ...live.latest, java_rss_gb: undefined }), undefined);
  assert.equal(hostMemory({ ...live.latest, mem_total_gb: undefined }), undefined);
  const noHeap = hostMemory({ ...live.latest, heap_mb: undefined })!;
  assert.equal(noHeap.sub, '');
});

const NOW = ms('2026-10-31T21:46:00Z');
const item = (key: string, kindId: string, at: string | undefined, state: HistoryItem['state'], over: Partial<HistoryItem> = {}): HistoryItem => ({
  key, kindId, kindLabel: kindId, title: key, foundBy: 'x', atMs: at ? ms(at) : undefined, state, ...over,
});
const ITEMS: HistoryItem[] = [
  item('lag', 'lag', '2026-10-31T20:58:00Z', 'needs'),
  item('join', 'join', '2026-10-31T21:12:00Z', 'needs'),
  item('crash', 'crash', '2026-10-30T07:44:00Z', 'needs'),
  item('client', 'tidy', '2026-10-30T07:47:00Z', 'worth'),
  item('jei', 'tidy', '2026-10-27T07:51:00Z', 'reviewed'),
  item('vd', 'lag', '2026-10-26T20:30:00Z', 'reviewed'),
  item('old', 'mem', '2026-09-20T10:00:00Z', 'reviewed'),
  item('nodate', 'mem', undefined, 'reviewed'),
];
const F = { range: 30 as const, kind: 'all', status: 'all' as const, query: '', sort: 'new' as const };

test('history: headline, subline and the 30 day strip', () => {
  const h = historyView(ITEMS, { ...F, nowMs: NOW, tz: Z });
  assert.equal(h.headline, '7 issues, 3 reviewed');
  assert.equal(h.subline, 'In the last 30 days. 4 still open, listed above. Newest 21:12 today.');
  assert.equal(h.days.length, 30);
  assert.equal(h.days[29]!.lab, '31');
  assert.equal(h.days[29]!.segs.length, 2);
  assert.deepEqual(h.days[29]!.segs.map((s) => s.tone), ['needs', 'needs']);
  assert.equal(h.days[28]!.segs.length, 2);
  assert.equal(h.listFoot, 'Showing 7 of 7 issues. 1 older, pick 90 days to see them.');
  assert.match(h.chartAria, /^Issues found in the last 30 days: /);
  assert.match(h.chartAria, /Tue 27 Oct tidy/);
});

test('history: 7 and 90 day labels, empty range, kind dimming, kind counts', () => {
  const h7 = historyView(ITEMS, { ...F, range: 7, nowMs: NOW, tz: Z });
  assert.equal(h7.days.length, 7);
  assert.deepEqual(h7.days.map((d) => d.lab), ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']);
  const h90 = historyView(ITEMS, { ...F, range: 90, nowMs: NOW, tz: Z });
  assert.equal(h90.days.length, 90);
  assert.equal(h90.headline, '8 issues, 4 reviewed');
  assert.equal(h90.days[89]!.lab, '31');
  assert.ok(h90.days.some((d) => d.lab === 'Oct'));
  const none = historyView([], { ...F, nowMs: NOW, tz: Z });
  assert.equal(none.headline, 'No issues');
  assert.equal(none.subline, 'In the last 30 days.');
  assert.equal(none.chartAria, 'No issues in the last 30 days.');
  assert.equal(none.emptyText, 'No issues in the last 30 days.');
  const dim = historyView(ITEMS, { ...F, kind: 'lag', nowMs: NOW, tz: Z });
  assert.deepEqual(dim.days[29]!.segs.map((s) => s.tone).sort(), ['dim', 'needs']);
  assert.deepEqual(dim.kinds.map((k) => [k.id, k.n]), [['all', 7], ['lag', 2], ['crash', 1], ['join', 1], ['mem', 1], ['tidy', 2]]);
  assert.equal(dim.listed.length, 2);
});

test('history: filters, sorts and the empty words', () => {
  const open = historyView(ITEMS, { ...F, status: 'open', nowMs: NOW, tz: Z });
  assert.deepEqual(open.listed.map((i) => i.key), ['join', 'lag', 'client', 'crash']);
  assert.ok(open.listed.every((i) => i.state !== 'reviewed'));
  const rev = historyView(ITEMS, { ...F, status: 'reviewed', nowMs: NOW, tz: Z });
  assert.deepEqual(rev.listed.map((i) => i.key), ['jei', 'vd', 'nodate']);
  const old = historyView(ITEMS, { ...F, sort: 'old', nowMs: NOW, tz: Z });
  assert.equal(old.listed[0]!.key, 'vd');
  const byKind = historyView(ITEMS, { ...F, sort: 'kind', nowMs: NOW, tz: Z });
  assert.deepEqual(byKind.listed.map((i) => i.kindId).slice(0, 3), ['lag', 'lag', 'crash']);
  const q = historyView(ITEMS, { ...F, query: 'jei', nowMs: NOW, tz: Z });
  assert.deepEqual(q.listed.map((i) => i.key), ['jei']);
  assert.equal(q.emptyText, 'No issue matches these filters.');
  assert.equal(q.hasFilters, true);
  const nothing = historyView(ITEMS, { ...F, query: 'zzz', nowMs: NOW, tz: Z });
  assert.equal(nothing.listed.length, 0);
  assert.equal(nothing.emptyText, 'No issue matches these filters.');
});

test('history rows carry the state words the board uses', () => {
  const h = historyView(ITEMS, { ...F, nowMs: NOW, tz: Z });
  const by = (k: string) => h.listed.find((i) => i.key === k)!;
  assert.equal(by('lag').stateLabel, 'Needs you');
  assert.equal(by('client').stateLabel, 'Worth knowing');
  assert.equal(by('jei').stateLabel, '');
  assert.equal(by('lag').lastText, '31 Oct');
});

test('no em or en dash in the module or its tests', () => {
  for (const f of ['../src/pages/issues/board.ts', './issues-board.test.ts']) {
    const text = readFileSync(new URL(f, import.meta.url), 'utf8');
    assert.ok(!text.includes(String.fromCharCode(0x2014)) && !text.includes(String.fromCharCode(0x2013)), f);
  }
});

test('client-only key matcher accepts the keys real servers send', () => {
  assert.equal(isClientOnlyKey('CLIENT_ON_SERVER:examplemod'), true);
  assert.equal(isClientOnlyKey('issue:CLIENT_ON_SERVER:examplemod'), true);
  assert.equal(isClientOnlyKey('BOOT_WARN:client_on_server'), true);
  assert.equal(isClientOnlyKey('BOOT_WARN:client_only'), true);
  assert.equal(isClientOnlyKey('issue:HEAP_AFTER_SAVE'), false);
});

test('Overview needs rows use the board tags and times', () => {
  const now = Date.parse('2026-10-31T21:46:00Z');
  const lag = needsRowWords({ kind: 'lag', key: 'lag:x', source: 'Live peek', when: '2026-10-31T20:58:00Z' }, now, 'UTC');
  assert.deepEqual(lag, { tag: 'Lag', when: 'now' });
  const join = needsRowWords(
    { kind: 'issue', key: 'issue:JOIN_PACK_MISMATCH', source: 'ops', issueId: 'JOIN_PACK_MISMATCH', when: '2026-10-31T21:12:00Z' }, now, 'UTC');
  assert.deepEqual(join, { tag: 'Join', when: '21:12 today' });
  const crash = needsRowWords({ kind: 'crash', key: 'crash:u', source: 'crashes', when: '2026-10-30T07:44:00Z' }, now, 'UTC');
  assert.equal(crash.tag, 'Crash');
  assert.match(crash.when, /30 Oct 07:44$/);
  assert.equal(needsRowWords({ kind: 'crash', key: 'crash:u', source: 'crashes' }, now, 'UTC').when, 'Recently');
});
