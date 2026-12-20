import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireIssuesAcks, WireOpsCache } from '../src/api/wire.gen';
import { actionFor } from '../src/pages/issues/links';
import { ApiError } from '../src/api/client';
import {
  isStillReviewed, issueAckErrorText, nextAfterReview, nextOpenKey, reviewState, rowHidden, shouldHandleKey,
  shouldSend, showUndo, suppressErrorText, type ReviewState,
} from '../src/pages/issues/submit';
import {
  NEEDS_COPY, ackBody, crashesWaitingLine, filterBySeverity, issuesHistory, issuesNow, resolveDeepLink, searchCards, tagFor,
} from '../src/pages/issues/view';

const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const ops = read('ops-cache.json') as WireOpsCache;
const acks = read('issues-acks.json') as WireIssuesAcks;
const ALL = { q: '', kind: 'all', status: 'any', sort: 'newest' } as const;

const row = (over: Record<string, unknown>) => ({
  key: 'issue:X', kind: 'issue', source: 'ops', severity: 'warning', title: 'T', summary: 'S', detail: '',
  steps: [], hints: [], link_mod: '', in_queue: true, ledger: false, status: '', ...over,
});
const opsOf = (rows: unknown[]) => ({ issues_list: rows, status: { open_issue_count: 1 } }) as unknown as WireOpsCache;
const acksOf = (keys: string[]) =>
  ({ acknowledged_issues: Object.fromEntries(keys.map((k) => [k, { ackedAt: '2026-10-30T08:00:00Z' }])) }) as WireIssuesAcks;

test('Now splits needs (critical, warning) from worth (info) and sorts newest first', () => {
  const { needs, worth } = issuesNow(ops, acks);
  assert.ok(needs.length > 0 && worth.length > 0);
  assert.ok(needs.every((c) => c.severity !== 'info'));
  assert.ok(worth.every((c) => c.severity === 'info'));
  // A lag issue in the queue is still going, so it leads. The rest follow newest first.
  const whens = needs.slice(1).map((c) => c.when ?? '');
  assert.deepEqual([...whens].sort().reverse(), whens);
  assert.equal(needs[0]!.key, 'lag:lag-2026-10-31-2058');
  assert.deepEqual(needs.map((c) => c.key), ['lag:lag-2026-10-31-2058', 'issue:issue.mod.data-files', 'issue:JOIN_PACK_MISMATCH', 'crash:unreviewed']);
  assert.deepEqual(worth.map((c) => c.key), ['issue:MOD_UPDATE_CREATE', 'BOOT_WARN:client_only', 'issue:MEMORY_HOST_SHARE']);
});

test('Now: a reviewed row leaves, a reopened row stays (Review Focus 2)', () => {
  const { needs, worth } = issuesNow(ops, acks);
  const keys = [...needs, ...worth].map((c) => c.key);
  assert.ok(keys.includes('crash:unreviewed'), 'the crash is open, so it is in Now');
  assert.ok(!keys.includes('issue:VIEW_DISTANCE_HIGH'), 'acked info row is not in Now');
  assert.ok(!keys.includes('mod:jei-duplicate'), 'acked mod row is not in Now');
  assert.equal(needs.find((c) => c.key === 'crash:unreviewed')!.reviewed, false);
});

test('a resolved ledger row with an old ack also stays in Now', () => {
  const o = opsOf([row({ ledger: true, status: 'resolved' })]);
  assert.equal(issuesNow(o, acksOf(['issue:X'])).needs.length, 1);
});

test('a row outside the queue never shows in Now', () => {
  const o = opsOf([row({ in_queue: false })]);
  assert.equal(issuesNow(o, acksOf([])).needs.length, 0);
});

test('History holds acked keys and skips a reopened ledger row (Review Focus 2)', () => {
  const h = issuesHistory(acks, ALL, ops);
  const keys = h.map((c) => c.key);
  assert.ok(keys.includes('mod:jei-duplicate'));
  assert.ok(keys.includes('issue:VIEW_DISTANCE_HIGH'));
  const jei = h.find((c) => c.key === 'mod:jei-duplicate')!;
  assert.equal(jei.reviewed, true);
  assert.ok(jei.reviewedAt);
  const reopened = issuesHistory(acksOf(['issue:X']), ALL, opsOf([row({ ledger: true, status: 'open' })]));
  const reopenedRow = reopened.find((c) => c.key === 'issue:X');
  assert.ok(reopenedRow);
  assert.equal(reopenedRow.reviewed, false);
});

test('History without ops uses retained ack fields and falls back only for legacy acks', () => {
  const retained = {
    acknowledged_issues: {
      'issue:GONE_NEW': {
        ackedAt: '2026-10-30T09:00:00Z',
        title: 'Server disk was 95% full',
        severity: 'critical',
        evidence: '/srv/world: 47.5 GB of 50 GB',
      },
      'issue:GONE_LEGACY': {
        ackedAt: '2026-10-30T08:00:00Z',
      },
    },
  } as unknown as WireIssuesAcks;
  const h = issuesHistory(retained, ALL);
  const kept = h.find((c) => c.key === 'issue:GONE_NEW')!;
  assert.equal(kept.title, 'Server disk was 95% full');
  assert.equal(kept.severity, 'critical');
  assert.deepEqual(kept.evidence, ['/srv/world: 47.5 GB of 50 GB']);
  assert.equal(kept.cause, undefined);
  assert.equal(kept.reviewed, true);

  const legacy = h.find((c) => c.key === 'issue:GONE_LEGACY')!;
  assert.equal(legacy.title, 'issue:GONE_LEGACY');
  assert.equal(legacy.severity, 'info');
  assert.deepEqual(legacy.evidence, []);
  assert.equal(legacy.cause, 'Marked reviewed.');
});

test('History includes resolved ledger rows with resolved_at and evidence_refs, and open ops rows', () => {
  const o = {
    issues_list: [
      row({
        key: 'issue:DISK_HIGH',
        ledger: true,
        status: 'resolved',
        in_queue: false,
        title: 'Server disk was 94% full',
        when: '2026-10-29T08:00:00Z',
        resolved_at: '2026-10-30T10:00:00Z',
        evidence_refs: ['/srv/world: 47.2 GB of 50 GB'],
      }),
      row({
        key: 'issue:OPEN_ONE',
        ledger: true,
        status: 'open',
        in_queue: true,
        title: 'Open issue',
        when: '2026-10-30T11:00:00Z',
      }),
      row({
        key: 'log_stale',
        kind: 'log_stale',
        ledger: false,
        status: '',
        in_queue: false,
        title: 'Quiet log',
      }),
    ],
  } as unknown as WireOpsCache;

  const h = issuesHistory(acksOf(['issue:DISK_HIGH']), ALL, o);
  assert.deepEqual(h.map((c) => c.key), ['issue:OPEN_ONE', 'issue:DISK_HIGH']);
  const resolved = h.find((c) => c.key === 'issue:DISK_HIGH')!;
  assert.equal(resolved.reviewed, true);
  assert.equal(resolved.reviewedAt, '2026-10-30T10:00:00Z');
  assert.deepEqual(resolved.evidence, ['/srv/world: 47.2 GB of 50 GB']);

  assert.deepEqual(issuesHistory(acksOf(['issue:DISK_HIGH']), { ...ALL, status: 'open' }, o).map((c) => c.key), ['issue:OPEN_ONE']);
  assert.deepEqual(issuesHistory(acksOf(['issue:DISK_HIGH']), { ...ALL, status: 'reviewed' }, o).map((c) => c.key), ['issue:DISK_HIGH']);
});

test('History lists open ops rows and filters by status', () => {
  const h = issuesHistory(acks, ALL, ops);
  const open = h.filter((c) => !c.reviewed);
  const reviewed = h.filter((c) => c.reviewed);
  assert.ok(open.some((c) => c.key === 'lag:lag-2026-10-31-2058'));
  assert.ok(open.some((c) => c.key === 'crash:unreviewed'));
  assert.equal(open.length, 7);
  assert.equal(reviewed.length, 2);
  assert.equal(h.length, 9);
  assert.ok(issuesHistory(acks, { ...ALL, status: 'open' }, ops).every((c) => !c.reviewed));
  assert.ok(issuesHistory(acks, { ...ALL, status: 'reviewed' }, ops).every((c) => c.reviewed));
});

test('History filters by kind and search, and sorts', () => {
  const kinds = issuesHistory(acks, { ...ALL, kind: 'crash' }, ops).map((c) => c.kind);
  assert.ok(kinds.length > 0 && kinds.every((k) => k === 'crash'));
  assert.equal(issuesHistory(acks, { ...ALL, q: 'contraption' }, ops).length, 1);
  const f = { ...ALL, status: 'reviewed' } as const;
  const newest = issuesHistory(acks, f, ops).map((c) => c.key);
  const oldest = issuesHistory(acks, { ...f, sort: 'oldest' }, ops).map((c) => c.key);
  assert.equal(newest.length, 2);
  assert.deepEqual(oldest, [...newest].reverse());
  const byKind = issuesHistory(acks, { ...ALL, sort: 'kind' }, ops).map((c) => c.kind);
  assert.deepEqual(byKind, [...byKind].sort());
});

test('tagFor: kind first, then source (P3)', () => {
  assert.equal(tagFor('lag', 'live'), 'Lag');
  assert.equal(tagFor('crash', 'crashes'), 'Crash');
  assert.equal(tagFor('mod', 'live'), 'Mod');
  assert.equal(tagFor('boot_warn', 'boot'), 'Startup');
  assert.equal(tagFor('boot_err', 'boot'), 'Startup');
  assert.equal(tagFor('log_stale', 'live'), 'Logs');
  assert.equal(tagFor('issue', 'ops'), 'Scan');
  assert.equal(tagFor('issue', 'updates'), 'Update');
  assert.equal(tagFor('issue', 'backups'), 'Backup');
  assert.equal(tagFor('issue', 'event'), 'Event');
  assert.equal(tagFor('issue', 'catchup'), 'Install');
  assert.equal(tagFor('issue', 'report'), 'Install');
  assert.equal(tagFor('issue', 'whatever'), 'WatchTower');
});

test('actionFor maps every link v2 maps', () => {
  assert.deepEqual(actionFor('live', ''), { label: 'Open Live', href: '?tab=live' });
  assert.deepEqual(actionFor('logs', ''), { label: 'Open Logs', href: '?tab=logs' });
  assert.deepEqual(actionFor('backups', ''), { label: 'Open Backups', href: '?tab=backups' });
  assert.deepEqual(actionFor('session', ''), { label: 'Open Session activity', href: '?tab=players' });
  assert.deepEqual(actionFor('crashes', ''), { label: 'Open Crashes', href: '?tab=crashes&view=review' });
  assert.deepEqual(actionFor('mods', 'jei'), { label: 'Open Mods', href: '?tab=mods&view=overview&mod=jei' });
  assert.deepEqual(actionFor('mods', ''), { label: 'Open Mods', href: '?tab=mods&view=overview' });
  assert.deepEqual(actionFor('mods.changes', ''), { label: 'Open Mods Changes', href: '?tab=mods&view=changes' });
  assert.deepEqual(actionFor('mods.client', 'x'), {
    label: 'Open Mods (Client)', href: '?tab=mods&view=overview&filter=client&mod=x',
  });
  assert.deepEqual(actionFor('insights.world', ''), { label: 'Open World pressure', href: '?tab=insights&view=world' });
  assert.deepEqual(actionFor('insights.configs', ''), { label: 'Open Insights', href: '?tab=insights&view=configs' });
  assert.equal(actionFor('nope', ''), null);
  assert.equal(actionFor(null, ''), null);
  assert.equal(actionFor(undefined, ''), null);
});

test('a card carries the plain fields the page reads', () => {
  const { needs } = issuesNow(ops, acks);
  const join = needs.find((c) => c.key === 'issue:JOIN_PACK_MISMATCH')!;
  assert.match(join.doThis!, /^Send FridayGuest/);
  assert.equal(join.then.length, 2);
  assert.match(join.then[0]!.text, /reinstall the pack/);
  assert.deepEqual(join.then[1], { text: 'Open Session activity', href: '?tab=players' });
  assert.equal(join.tag, 'Scan');
  assert.equal(join.firstSeen, '2026-10-31T21:06:00Z');
  assert.equal(join.lastSeen, '2026-10-31T21:12:00Z');
  assert.equal(join.ruleLine, 'from rule join.pack_mismatch (built-in)');
  assert.ok(join.evidence.includes('latest.log:21:12:40'));
  assert.deepEqual(join.metrics, [{ label: 'Players online', value: '27' }]);
  assert.equal(join.hangDump, false);
});

test('metrics show only finite values and a hang dump extracts a safe filename', () => {
  const o = opsOf([
    row({ key: 'issue:A', metrics: { tps: 14.46, mspt: Number.NaN, players_online: 3, soft_hang_dump_path: 'a/b.txt' } }),
    row({ key: 'issue:B', metrics: { soft_hang_dump_path: 'dumps\\hang-1.txt' } }),
    row({ key: 'issue:C', metrics: { soft_hang_dump_path: '../secret.txt' } }),
  ]);
  const [a, b, c] = issuesNow(o, acksOf([])).needs;
  assert.deepEqual(a!.metrics.map((m) => m.label), ['TPS', 'Players online']);
  assert.equal(a!.metrics[0]!.value, '14.5');
  assert.equal(a!.hangDump, true);
  assert.equal(a!.hangDumpFile, 'b.txt');
  assert.equal(b!.hangDump, true);
  assert.equal(b!.hangDumpFile, 'hang-1.txt');
  assert.equal(c!.hangDump, false);
  assert.equal(c!.hangDumpFile, undefined);
});

test('when sorts chronologically across mixed timezone offsets', () => {
  const o = opsOf([
    row({ key: 'issue:EARLIER_OFFSET', when: '2026-10-31T22:30:00+02:00' }), // 20:30Z
    row({ key: 'issue:LATER_Z', when: '2026-10-31T21:00:00Z' }), // 21:00Z
    row({ key: 'issue:EMPTY', when: '' }),
  ]);
  const keys = issuesNow(o, acksOf([])).needs.map((c) => c.key);
  assert.deepEqual(keys, ['issue:LATER_Z', 'issue:EARLIER_OFFSET', 'issue:EMPTY']);
});

test('History maps ops.issues_live evidence_refs and handles undefined ops', () => {
  const liveOps = {
    issues_list: [row({ key: 'issue:issue.lag.mspt-now', title: 'MSPT over 50 ms', severity: 'warning', in_queue: true })],
    issues_live: [{ id: 'issue.lag.mspt-now', key: 'issue:issue.lag.mspt-now', evidence_refs: ['mspt=62ms'], first_seen: '', last_seen: '', fix_steps: [], message: '' }],
  } as unknown as WireOpsCache;
  const h = issuesHistory(acksOf([]), ALL, liveOps);
  const lag = h.find((c) => c.key === 'issue:issue.lag.mspt-now');
  assert.ok(lag);
  assert.equal(lag.reviewed, false);
  assert.equal(lag.title, 'MSPT over 50 ms');
  assert.deepEqual(lag.evidence, ['mspt=62ms']);

  const noOps = issuesHistory(acksOf(['crash:unreviewed']), ALL, undefined);
  assert.ok(noOps.some((c) => c.key === 'crash:unreviewed'));
});

test('extraNote counts non-issue rows like v2', () => {
  assert.match(issuesNow(ops, acks).extraNote!, /^The count includes \d+ startup warnings/);
  assert.equal(issuesNow(opsOf([row({})]), acksOf([])).extraNote, undefined);
  const one = opsOf([row({}), row({ key: 'log_stale', kind: 'log_stale' })]);
  assert.equal(
    issuesNow(one, acksOf([])).extraNote,
    'The count includes 1 startup warning or live check.',
  );
  const noStatus = { issues_list: [row({ kind: 'lag', key: 'lag:a' })] } as unknown as WireOpsCache;
  assert.equal(issuesNow(noStatus, acksOf([])).extraNote, undefined);
});

test('extraNote says non-issue rows are counted, matching the server badge rule', () => {
  const one = opsOf([row({}), row({ key: 'log_stale', kind: 'log_stale' })]);
  const note = issuesNow(one, acksOf([])).extraNote!;
  assert.doesNotMatch(note, /not counted/i);
  assert.match(note, /includes/);
});

test('severity filter and search over title, cause, key', () => {
  const { needs, worth } = issuesNow(ops, acks);
  const all = [...needs, ...worth];
  assert.equal(filterBySeverity(all, 'all').length, all.length);
  assert.ok(filterBySeverity(all, 'info').every((c) => c.severity === 'info'));
  assert.ok(searchCards(all, 'dropped items').some((c) => c.key === 'lag:lag-2026-10-31-2058'));
  assert.ok(searchCards(all, 'supplementaries').some((c) => c.key === 'issue:JOIN_PACK_MISMATCH'));
  assert.deepEqual(searchCards(all, 'client_only').map((c) => c.key), ['BOOT_WARN:client_only']);
  assert.equal(searchCards(all, '  ').length, all.length);
  assert.equal(searchCards(all, 'zzzz-nothing').length, 0);
});

test('deep links (Review Focus 5)', () => {
  const now = issuesNow(ops, acks);
  const live = [...now.needs, ...now.worth];
  const hist = issuesHistory(acks, ALL, ops);
  assert.deepEqual(resolveDeepLink('lag:lag-2026-10-31-2058', live, hist), { view: 'active', key: 'lag:lag-2026-10-31-2058' });
  assert.deepEqual(resolveDeepLink('crash:unreviewed', live, hist), { view: 'active', key: 'crash:unreviewed' });
  assert.deepEqual(resolveDeepLink('mod:jei-duplicate', live, hist), { view: 'reviewed', key: 'mod:jei-duplicate' });
  assert.deepEqual(resolveDeepLink('nothing', live, hist), { view: 'active', missing: true });
  assert.deepEqual(resolveDeepLink('JOIN_PACK_MISMATCH', live, hist), { view: 'active', key: 'issue:JOIN_PACK_MISMATCH' });
  assert.deepEqual(resolveDeepLink('issue:VIEW_DISTANCE_HIGH', live, hist), { view: 'reviewed', key: 'issue:VIEW_DISTANCE_HIGH' });
  assert.deepEqual(resolveDeepLink('VIEW_DISTANCE_HIGH', live, hist), { view: 'reviewed', key: 'issue:VIEW_DISTANCE_HIGH' });
  assert.deepEqual(resolveDeepLink(null, live, hist), { view: 'active' });
  assert.deepEqual(resolveDeepLink('', live, hist), { view: 'active' });
});

test('ackBody has exactly id and reviewed', () => {
  assert.deepEqual(ackBody('issue:X', true), { id: 'issue:X', reviewed: true });
  assert.deepEqual(Object.keys(ackBody('k', false)).sort(), ['id', 'reviewed']);
});

test('reviewState: double ack, failure and stale undo (Review Focus 4)', () => {
  const empty: ReviewState = {};
  const s1 = reviewState(empty, { type: 'start', key: 'k' });
  assert.equal(s1.k, 'pending');
  assert.equal(shouldSend(s1, { type: 'start', key: 'k' }), false);
  assert.equal(reviewState(s1, { type: 'start', key: 'k' }), s1);
  assert.equal(rowHidden(s1, 'k'), true);
  assert.equal(showUndo(s1, 'k'), false);

  const done = reviewState(s1, { type: 'success', key: 'k' });
  assert.equal(done.k, 'done');
  assert.equal(showUndo(done, 'k'), true);
  assert.equal(rowHidden(done, 'k'), true);

  const failed = reviewState(s1, { type: 'fail', key: 'k' });
  assert.equal(failed.k, 'failed');
  assert.equal(rowHidden(failed, 'k'), false);
  assert.equal(showUndo(failed, 'k'), false);
  assert.equal(shouldSend(failed, { type: 'start', key: 'k' }), true);

  assert.equal(shouldSend(done, { type: 'undo', key: 'k', stillReviewed: false }), false);
  assert.equal(reviewState(done, { type: 'undo', key: 'k', stillReviewed: false }), done);
  assert.equal(shouldSend(done, { type: 'undo', key: 'k', stillReviewed: true }), true);
  const undoing = reviewState(done, { type: 'undo', key: 'k', stillReviewed: true });
  assert.equal(undoing.k, 'undoing');
  assert.equal(shouldSend(undoing, { type: 'undo', key: 'k', stillReviewed: true }), false);
  assert.equal(rowHidden(undoing, 'k'), false);
  assert.equal(reviewState(undoing, { type: 'undone', key: 'k' }).k, undefined);
  assert.equal(reviewState(undoing, { type: 'undo_failed', key: 'k' }).k, 'done');
  assert.equal(reviewState(done, { type: 'reset', key: 'k' }).k, undefined);
  assert.equal(reviewState(empty, { type: 'reset', key: 'k' }), empty);
  assert.equal(shouldSend(empty, { type: 'undo', key: 'k', stillReviewed: true }), false);
  assert.deepEqual(empty, {});
});

test('keys track independently', () => {
  const s = reviewState(reviewState({}, { type: 'start', key: 'a' }), { type: 'start', key: 'b' });
  assert.deepEqual(s, { a: 'pending', b: 'pending' });
});

test('NEEDS_COPY', () => {
  assert.equal(NEEDS_COPY(0), 'Nothing needs you right now.');
  assert.equal(NEEDS_COPY(1), '1 thing needs you.');
  assert.equal(NEEDS_COPY(4), '4 things need you.');
});

test('copy and source files carry no em or en dashes', () => {
  for (const f of ['view.ts', 'links.ts', 'submit.ts']) {
    const text = readFileSync(new URL(`../src/pages/issues/${f}`, import.meta.url), 'utf8');
    assert.ok(!/[–—]/.test(text), f);
  }
  const copy = [NEEDS_COPY(0), NEEDS_COPY(1), NEEDS_COPY(3), tagFor('lag', 'x'), actionFor('session', '')!.label];
  assert.ok(copy.every((c) => !/[–—]/.test(c)));
});

test('nextOpenKey, nextAfterReview and shouldHandleKey', () => {
  assert.equal(nextOpenKey([], null, 1), null);
  assert.equal(nextOpenKey(['a', 'b', 'c'], null, 1), 'a');
  assert.equal(nextOpenKey(['a', 'b', 'c'], 'a', 1), 'b');
  assert.equal(nextOpenKey(['a', 'b', 'c'], 'c', 1), 'c');
  assert.equal(nextOpenKey(['a', 'b', 'c'], 'a', -1), 'a');
  assert.equal(nextOpenKey(['a', 'b', 'c'], 'b', -1), 'a');
  assert.equal(nextOpenKey(['a', 'b', 'c'], 'missing', 1), 'a');

  assert.equal(nextAfterReview(['a', 'b', 'c'], 'a', ['x']), 'b');
  assert.equal(nextAfterReview(['a', 'b'], 'b', ['x']), 'a');
  assert.equal(nextAfterReview(['a'], 'a', ['x']), 'x');
  assert.equal(nextAfterReview(['a'], 'a', []), null);

  assert.equal(shouldHandleKey({ tagName: 'INPUT' }), false);
  assert.equal(shouldHandleKey({ tagName: 'TEXTAREA' }), false);
  assert.equal(shouldHandleKey({ tagName: 'SELECT' }), false);
  assert.equal(shouldHandleKey({ tagName: 'DIV', isContentEditable: true }), false);
  assert.equal(shouldHandleKey({ tagName: 'BUTTON' }), true);
  assert.equal(shouldHandleKey(null), true);
});

test('issueAckErrorText, suppressErrorText and isStillReviewed (Review Focus 4)', () => {
  assert.equal(
    issueAckErrorText(new ApiError(403, '/api/issues/ack', '', 'read_only_account')),
    "Your role can't mark issues reviewed.",
  );
  assert.equal(
    issueAckErrorText(new ApiError(403, '/api/issues/ack', '', 'capability_required')),
    "Your role can't mark issues reviewed.",
  );
  assert.equal(
    issueAckErrorText(new ApiError(0, '/api/issues/ack')),
    "WatchTower isn't answering. Check that the server is running, then try again.",
  );
  assert.equal(
    suppressErrorText(new ApiError(403, '/api/issues/suppress', '', 'read_only_account')),
    "Your role can't suppress rules.",
  );
  assert.equal(suppressErrorText(new Error('boom')), 'Could not suppress this issue.');

  assert.equal(isStillReviewed('mod:jei-duplicate', acks, ops), true);
  assert.equal(isStillReviewed('issue:VIEW_DISTANCE_HIGH', acks, ops), true);
  assert.equal(isStillReviewed('lag:lag-2026-10-31-2058', acks, ops), false);
  assert.equal(isStillReviewed('issue:MEMORY_HOST_SHARE', acks, ops), false);
  assert.equal(isStillReviewed('issue:X', acksOf(['issue:X']), opsOf([row({ ledger: true, status: 'open' })])), false);
});

test('crash card not on the Issues page', () => {
  const rows = opsOf([row({ key: 'crash:unreviewed', kind: 'crash' }), row({ key: 'BOOT_WARN:x', kind: 'boot_warn' })]);
  const keys = (o: WireOpsCache, flag: boolean) => {
    const n = issuesNow(o, acksOf([]), flag ? { forIssuesPage: true } : {});
    return [...n.needs, ...n.worth].map((c) => c.key).sort();
  };
  assert.deepEqual(keys(rows, true), ['BOOT_WARN:x']);
  assert.deepEqual(keys(rows, false), ['BOOT_WARN:x', 'crash:unreviewed']);
});

test('server down stays on the Issues page', () => {
  const rows = opsOf([row({ key: 'issue:issue.server.down', kind: 'issue', ledger: true }), row({ key: 'crash:unreviewed', kind: 'crash' })]);
  const n = issuesNow(rows, acksOf([]), { forIssuesPage: true });
  assert.deepEqual([...n.needs, ...n.worth].map((c) => c.key), ['issue:issue.server.down']);
});

test('the Issues page points at waiting crash reports', () => {
  const o = (n: number) => ({ status: { unreviewed_crashes: n } }) as unknown as WireOpsCache;
  assert.equal(crashesWaitingLine(o(3))!.text, '3 crash reports are waiting on the Crashes page');
  assert.equal(crashesWaitingLine(o(1))!.text, '1 crash report is waiting on the Crashes page');
  assert.equal(crashesWaitingLine(o(0)), undefined);
  assert.equal(crashesWaitingLine(undefined), undefined);
});

test('Now follows the server queue: a resolved ledger row the server left out of the queue never shows', () => {
  const o = opsOf([row({ ledger: true, status: 'resolved', in_queue: false }), row({ key: 'mod:x', in_queue: true })]);
  assert.deepEqual(issuesNow(o, acksOf([])).needs.map((c) => c.key), ['mod:x']);
});

test('mock status counts follow the queue the Desk renders (needs_you and badge)', () => {
  const acked = acks.acknowledged_issues ?? {};
  const rows = (ops.issues_list ?? []).filter((r) => r.in_queue && (r.ledger || !(r.key in acked)));
  const st = ops.status as { needs_you_count?: number; issues_badge_count?: number; open_issue_count?: number };
  const { needs } = issuesNow(ops, acks);
  assert.equal(st.needs_you_count, needs.length, 'Needs you total equals status.needs_you_count');
  assert.equal(st.issues_badge_count, rows.filter((r) => r.kind !== 'crash').length, 'rail badge equals queue minus crash card');
});
