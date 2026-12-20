import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireCrashes, WireCrashesAcks, WireCrashesContext } from '../src/api/wire.gen';
import { ApiError } from '../src/api/client';
import {
  ackAllBody,
  ackCrashBody,
  ackGroupBody,
  crashReviewErrorText,
  crashReviewReducer,
  crashPageErrorText,
  crashScanErrorText,
  filesToMoveBack,
  isGroupStillReviewed,
  nextAfterCrashReview,
  nextCrashKey,
  shouldHandleCrashKey,
  shouldSendCrash,
  showCrashUndo,
  type CrashReviewState,
} from '../src/pages/crashes/submit';
import {
  NEEDS_CRASH_COPY,
  bareCrashFile,
  crashHeadingCopy,
  crashReportRows,
  crashesSplit,
  culpritClassFromFrames,
  culpritClassFromStackText,
  filterCrashHistory,
  findClassErrorText,
  formatFindClassResult,
  isCrashAcked,
  preCrashMetrics,
  resolveCrashDeepLink,
} from '../src/pages/crashes/view';

const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const crashes = read('crashes.json') as WireCrashes;
const acks = read('crashes-acks.json') as WireCrashesAcks;
const crashCtx = read('crashes-context.json') as WireCrashesContext;

test('crashesSplit puts Create contraption in needs and all groups in history with ack metadata', () => {
  const { needs, history, totalGroups } = crashesSplit(crashes, acks);
  assert.equal(totalGroups, 4);
  assert.equal(needs.length, 1);
  assert.equal(needs[0]!.tag, 'Mod');
  assert.equal(needs[0]!.modId, 'create');
  assert.equal(needs[0]!.reviewed, false);
  assert.match(needs[0]!.title, /Create contraption/);
  assert.match(needs[0]!.doThis ?? '', /812 64 -2210/);
  assert.ok(needs[0]!.then.some((t) => t.href === '?tab=mods&view=overview&mod=create'));
  assert.ok(needs[0]!.facts.some((f) => f.label === 'Where' && f.value === '812 64 -2210'));
  assert.ok(needs[0]!.facts.some((f) => f.label === 'Report files' && f.value === '1'));
  assert.equal(needs[0]!.ruleLine, 'from rule crash.create.contraption_collider (built-in)');

  assert.equal(history.length, 4);
  const reviewed = history.filter((c) => c.reviewed);
  assert.equal(reviewed.length, 3);
  const oom = reviewed.find((c) => c.tag === 'Memory')!;
  assert.equal(oom.count, 2);
  assert.equal(oom.reviewedBy, 'ella');
  assert.equal(oom.reviewedAt, '2026-10-22T18:10:00Z');
  assert.ok(oom.then.some((t) => t.href === '?tab=spark'));
});

test('crashesSplit reads stack_frames, mod_file, and matched_pack_id/rule_source directly from /api/crashes members', () => {
  const liveCrashes = structuredClone(crashes) as WireCrashes & {
    groups: Array<{
      members: Array<Record<string, unknown>>;
    }>;
  };
  const member = liveCrashes.groups[0]!.members[0]!;
  member.mod_file = 'mods/create-1.21.1-6.0.0.jar';
  member.stack_frames = [
    { method: 'net.minecraft.world.level.Level.guardEntityTick(Level.java:507)', source: 'mc' },
    {
      method: 'com.simibubi.create.content.contraptions.ContraptionCollider.collideBlocks(ContraptionCollider.java:412)',
      mod_id: 'create',
      source: 'mod',
    },
  ];
  delete member.rule_source;
  member.matched_pack_id = 'official';

  const { needs } = crashesSplit(liveCrashes, acks);
  assert.equal(needs[0]!.installedJar, 'mods/create-1.21.1-6.0.0.jar');
  assert.equal(needs[0]!.culpritClass, 'com.simibubi.create.content.contraptions.ContraptionCollider');
  assert.match(needs[0]!.stackText, /ContraptionCollider\.collideBlocks/);
  assert.equal(needs[0]!.ruleLine, 'from rule crash.create.contraption_collider (official)');
});

test('bareCrashFile and isCrashAcked match both <bare> and crash-reports/<bare>', () => {
  assert.equal(bareCrashFile('crash-reports/crash-1.txt'), 'crash-1.txt');
  assert.equal(bareCrashFile('crash-1.txt'), 'crash-1.txt');

  const ackMap = {
    'crash-bare.txt': { acked_at: '2026-10-30T08:00:00Z', by: 'ella' },
    'crash-reports/crash-prefixed.txt': { acked_at: '2026-10-30T09:00:00Z', by: 'sam_ops' },
  };
  assert.equal(isCrashAcked(ackMap, 'crash-bare.txt'), true);
  assert.equal(isCrashAcked(ackMap, 'crash-reports/crash-bare.txt'), true);
  assert.equal(isCrashAcked(ackMap, 'crash-prefixed.txt'), true);
  assert.equal(isCrashAcked(ackMap, 'crash-reports/crash-prefixed.txt'), true);
  assert.equal(isCrashAcked(ackMap, 'crash-other.txt'), false);

  const syntheticCrashes: WireCrashes = {
    count: 1,
    unreviewed: 1,
    unreviewed_groups: 1,
    groups: [
      {
        fingerprint: 'fp-prefixed',
        label: 'Test',
        failure_kind: 'mod_runtime',
        count: 1,
        unreviewed: 1,
        incident_ids: [],
        members: [
          {
            file: 'crash-prefixed.txt',
            acknowledged: false,
            confidence_label: 'High',
            display_label: 'Test crash',
            failure_kind: 'mod_runtime',
            fix_headline: 'Fix it',
            fix_headline_first: true,
            fix_hints: [],
            fix_plan: { chip_label: 'Mod', chip_tone: 'danger', family: 'mod', filters: ['mod'], headline: 'Fix it', steps: [] },
            fix_steps: [],
            plain_english: 'Details',
            rule_id: 'rule.test',
            title: 'Test crash',
          },
        ],
      },
    ],
  };
  const split = crashesSplit(syntheticCrashes, { acknowledged_crashes: ackMap, acknowledged_groups: {} });
  assert.equal(split.needs.length, 0);
  assert.equal(split.history[0]!.reviewed, true);
  assert.equal(split.history[0]!.reviewedBy, 'sam_ops');
});

test('filterCrashHistory filters by search, kind, mod, status and sorts', () => {
  const { history } = crashesSplit(crashes, acks);
  assert.equal(filterCrashHistory(history, { q: 'contraption', kind: 'all', mod: 'all', status: 'any', sort: 'newest' }).length, 1);
  assert.equal(filterCrashHistory(history, { q: '2026-09-26', kind: 'all', mod: 'all', status: 'any', sort: 'newest' }).length, 1);
  assert.equal(filterCrashHistory(history, { q: '', kind: 'hang', mod: 'all', status: 'any', sort: 'newest' }).length, 2);
  assert.equal(filterCrashHistory(history, { q: '', kind: 'mem', mod: 'all', status: 'any', sort: 'newest' }).length, 1);
  assert.equal(filterCrashHistory(history, { q: '', kind: 'all', mod: 'chunky', status: 'any', sort: 'newest' }).length, 1);
  assert.equal(filterCrashHistory(history, { q: '', kind: 'all', mod: 'all', status: 'open', sort: 'newest' }).length, 1);
  assert.equal(filterCrashHistory(history, { q: '', kind: 'all', mod: 'all', status: 'reviewed', sort: 'newest' }).length, 3);

  const newest = filterCrashHistory(history, { q: '', kind: 'all', mod: 'all', status: 'any', sort: 'newest' }).map((c) => c.fingerprint);
  const oldest = filterCrashHistory(history, { q: '', kind: 'all', mod: 'all', status: 'any', sort: 'oldest' }).map((c) => c.fingerprint);
  assert.deepEqual(oldest, [...newest].reverse());

  const often = filterCrashHistory(history, { q: '', kind: 'all', mod: 'all', status: 'any', sort: 'often' });
  assert.equal(often[0]!.count, 2);

  const byKind = filterCrashHistory(history, { q: '', kind: 'all', mod: 'all', status: 'any', sort: 'kind' }).map((c) => c.tag);
  assert.deepEqual(byKind, [...byKind].sort((a, b) => a.localeCompare(b)));
});

test('resolveCrashDeepLink resolves fingerprint or file to its tab and marks missing when absent', () => {
  const { needs, history } = crashesSplit(crashes, acks);
  const createFp = needs[0]!.fingerprint;
  const oomFp = history.find((c) => c.tag === 'Memory')!.fingerprint;

  assert.deepEqual(resolveCrashDeepLink({ group: createFp }, needs, history), {
    view: 'review',
    fingerprint: createFp,
  });
  assert.deepEqual(resolveCrashDeepLink({ group: 'crash-2026-10-30_07.44.12-server.txt' }, needs, history), {
    view: 'review',
    fingerprint: createFp,
  });
  assert.deepEqual(resolveCrashDeepLink({ group: oomFp }, needs, history), {
    view: 'reviewed',
    fingerprint: oomFp,
  });
  assert.deepEqual(resolveCrashDeepLink({ group: 'crash-reports/crash-2026-10-12_20.31.14-server.txt' }, needs, history), {
    view: 'reviewed',
    fingerprint: oomFp,
  });
  assert.deepEqual(resolveCrashDeepLink({ view: 'reviewed', group: createFp }, needs, history), {
    view: 'reviewed',
    fingerprint: createFp,
  });
  assert.deepEqual(resolveCrashDeepLink({ group: 'nonexistent-fp' }, needs, history), {
    view: 'review',
    missing: true,
  });
  assert.deepEqual(resolveCrashDeepLink({ view: 'reviewed' }, needs, history), { view: 'reviewed' });
});

test('culpritClassFromFrames skips loader/game/JDK packages and extracts mod class', () => {
  const frames = [
    { method: 'java.lang.Thread.run(Thread.java:1583)', source: 'java' },
    { method: 'net.neoforged.fml.ModLoader.dispatch(ModLoader.java:120)', mod_id: 'neoforge', source: 'loader' },
    { method: 'net.minecraft.world.level.Level.guardEntityTick(Level.java:507)', mod_id: 'minecraft', source: 'mc' },
    {
      method: 'com.simibubi.create.content.contraptions.ContraptionCollider.collideBlocks(ContraptionCollider.java:412)',
      source: 'stack',
    },
  ];
  assert.equal(culpritClassFromFrames(frames), 'com.simibubi.create.content.contraptions.ContraptionCollider');
  assert.equal(
    culpritClassFromFrames(['at java.base/java.util.Arrays.copyOf(Arrays.java:3541)', 'at net.minecraft.server.MinecraftServer.run(MinecraftServer.java:1)']),
    null,
  );
  assert.equal(culpritClassFromStackText('com.example.ModException: Failed in Foo.bar()'), null);
  assert.equal(
    culpritClassFromStackText(
      'com.example.ModException: Failed in Foo.bar()\n\tat com.simibubi.create.content.contraptions.ContraptionCollider.collideBlocks(ContraptionCollider.java:412)',
    ),
    'com.simibubi.create.content.contraptions.ContraptionCollider',
  );
});

test('formatFindClassResult handles building, skipped, and matches with installed jar check', () => {
  assert.deepEqual(formatFindClassResult({ state: 'building', message: 'Indexing mod jars...', matches: [] }), {
    text: 'Indexing mod jars...',
    waiting: true,
  });
  assert.deepEqual(formatFindClassResult({ state: 'building', matches: [] }), {
    text: 'Still reading the mod jars. Try again in a few seconds.',
    waiting: true,
  });
  assert.deepEqual(formatFindClassResult({ state: 'skipped', error: 'Mod forensics is turned off.', matches: [] }), {
    text: 'Mod forensics is turned off.',
    waiting: false,
  });
  assert.deepEqual(
    formatFindClassResult(
      {
        message: 'Found in 1 mod jar.',
        matches: [{ mod_id: 'create', jar: 'mods/create-1.21.1-6.0.0.jar' }],
      },
      'create-1.21.1-6.0.0.jar',
    ),
    {
      text: 'Found in 1 mod jar. The installed jar is one of them.',
      waiting: false,
    },
  );
  assert.deepEqual(
    formatFindClassResult(
      {
        message: 'Found in 1 mod jar.',
        matches: [{ mod_id: 'create', jar: 'mods/other-mod.jar' }],
      },
      'mods/create-1.21.1-6.0.0.jar',
    ),
    {
      text: 'Found in 1 mod jar. The installed jar is not one of them.',
      waiting: false,
    },
  );
});

test('preCrashMetrics formats finite pre-crash context fields cleanly', () => {
  const items = preCrashMetrics(crashCtx, [{ label: 'Longest tick', value: '60.00 s' }]);
  assert.deepEqual(items, [
    { label: 'Longest tick', value: '60.00 s' },
    { label: 'TPS before crash', value: '19.8' },
    { label: 'Tick time (MSPT)', value: '46 ms (max 64 ms)' },
    { label: 'Players online', value: '2' },
    { label: 'Chunk pregen', value: 'chunky (41.2%)' },
  ]);
  assert.deepEqual(preCrashMetrics(undefined), []);
});

test('submit.ts prevents double-submit, handles failure without Undo, and skips stale Undo', () => {
  const empty: CrashReviewState = {};
  const s1 = crashReviewReducer(empty, { type: 'start', fingerprint: 'fp1' });
  assert.equal(s1.fp1, 'pending');
  assert.equal(shouldSendCrash(s1, { type: 'start', fingerprint: 'fp1' }), false);
  assert.equal(crashReviewReducer(s1, { type: 'start', fingerprint: 'fp1' }), s1);

  const failed = crashReviewReducer(s1, { type: 'fail', fingerprint: 'fp1' });
  assert.equal(failed.fp1, 'failed');
  assert.equal(showCrashUndo(failed, 'fp1'), false);
  assert.equal(shouldSendCrash(failed, { type: 'start', fingerprint: 'fp1' }), true);

  const done = crashReviewReducer(s1, { type: 'success', fingerprint: 'fp1' });
  assert.equal(done.fp1, 'done');
  assert.equal(showCrashUndo(done, 'fp1'), true);
  assert.equal(shouldSendCrash(done, { type: 'undo', fingerprint: 'fp1', stillReviewed: false }), false);
  assert.equal(shouldSendCrash(done, { type: 'undo', fingerprint: 'fp1', stillReviewed: true }), true);

  const undoing = crashReviewReducer(done, { type: 'undo', fingerprint: 'fp1', stillReviewed: true });
  assert.equal(undoing.fp1, 'undoing');
  assert.equal(shouldSendCrash(undoing, { type: 'undo', fingerprint: 'fp1', stillReviewed: true }), false);
  assert.equal(crashReviewReducer(undoing, { type: 'undone', fingerprint: 'fp1' }).fp1, undefined);
  assert.equal(crashReviewReducer(undoing, { type: 'undo_failed', fingerprint: 'fp1' }).fp1, 'done');

  const { history } = crashesSplit(crashes, acks);
  const oomCard = history.find((c) => c.tag === 'Memory')!;
  assert.deepEqual(filesToMoveBack(oomCard), [
    'crash-2026-10-20_21.12.37-server.txt',
    'crash-2026-10-12_20.31.14-server.txt',
  ]);
  assert.deepEqual(ackCrashBody('crash-1.txt', false), { file: 'crash-1.txt', reviewed: false });
  assert.deepEqual(ackGroupBody('fp1'), { fingerprint: 'fp1', scope: 'unreviewed' });
  assert.deepEqual(ackAllBody(), { scope: 'unreviewed' });
  assert.equal(isGroupStillReviewed(oomCard, acks), true);
  assert.equal(isGroupStillReviewed(oomCard, { acknowledged_crashes: {}, acknowledged_groups: {} }), false);

  assert.equal(
    crashReviewErrorText(new ApiError(403, '/api/crashes/ack', '', 'read_only_account')),
    "Your role can't mark crashes reviewed.",
  );
  assert.equal(
    crashScanErrorText(new ApiError(403, '/api/crashes/scan', '', 'read_only_account')),
    "Your role can't scan crash reports.",
  );
  assert.equal(nextCrashKey(['a', 'b', 'c'], 'a', 1), 'b');
  assert.equal(nextAfterCrashReview(['a', 'b'], 'a'), 'b');
  assert.equal(shouldHandleCrashKey({ tagName: 'INPUT' }), false);
  assert.equal(shouldHandleCrashKey({ tagName: 'BUTTON' }), true);
});

test('stripped crash payload never throws or produces NaN, undefined, or em/en dashes', () => {
  const stripped = {
    count: 1,
    unreviewed: 1,
    unreviewed_groups: 1,
    groups: [
      {
        fingerprint: 'unknown|-|-|-',
        label: 'Unknown crash',
        failure_kind: '',
        count: 1,
        unreviewed: 1,
        incident_ids: [],
        members: [
          {
            file: 'crash-minimal.txt',
            acknowledged: false,
            confidence_label: '',
            display_label: '',
            fix_headline: '',
            fix_headline_first: false,
            fix_hints: [],
            fix_plan: { chip_label: '', chip_tone: '', family: '', filters: [], headline: '', steps: [] },
            fix_steps: [],
            plain_english: '',
            title: '',
          },
        ],
      },
    ],
  } as unknown as WireCrashes;

  const { needs, history } = crashesSplit(stripped, { acknowledged_crashes: {}, acknowledged_groups: {} });
  assert.equal(needs.length, 1);
  assert.equal(history.length, 1);
  const serialized = JSON.stringify(needs[0]);
  assert.ok(!serialized.includes('NaN'));
  assert.ok(!serialized.includes('undefined'));
  assert.ok(!new RegExp('[\\u2013\\u2014]').test(serialized));
  assert.equal(needs[0]!.modLabel, 'Not reported');
  assert.equal(NEEDS_CRASH_COPY(0), 'No crash needs you.');
  assert.equal(NEEDS_CRASH_COPY(1), '1 crash needs you.');
  assert.equal(NEEDS_CRASH_COPY(3), '3 crashes need you.');
});

test('source files for crashes contain zero em or en dashes', () => {
  const dashRe = new RegExp('[\\u2013\\u2014]');
  for (const f of [
    '../src/pages/crashes/view.ts',
    '../src/pages/crashes/submit.ts',
    '../src/pages/crashes/CrashesPage.tsx',
    '../src/pages/crashes/CrashGroupCard.tsx',
    '../src/pages/crashes/CrashesHistory.tsx',
    '../src/pages/crashes/crashes.css',
    './crashes-view.test.ts',
  ]) {
    const text = readFileSync(new URL(f, import.meta.url), 'utf8');
    assert.ok(!dashRe.test(text), f);
  }
});

test('a card carries the lead crash report file name only when the server sent one', () => {
  const cards = [...crashesSplit(crashes, acks).needs, ...crashesSplit(crashes, acks).history];
  const withPage = cards.find((c) => c.leadFile === 'crash-2026-10-30_07.44.12-server.txt');
  assert.equal(withPage?.leadPageFile, 'crash-2026-10-30_07.44.12-server.html');
  const without = cards.find((c) => c.leadFile === 'crash-2026-09-26_20.41.55-server.txt');
  assert.ok(without, 'fixture keeps one crash with no report file');
  assert.equal(without?.leadPageFile, undefined);
});

test('report file download errors read plainly', () => {
  assert.equal(crashPageErrorText(new ApiError(403, '/api/crashes/page')), "Your role can't download crash report files.");
  assert.equal(crashPageErrorText(new ApiError(404, '/api/crashes/page')), 'The report file is not on the server any more.');
});

test('jar check errors prefer the server sentence over the short code', () => {
  const body = JSON.stringify({ error: 'server_error', message: 'WatchTower could not read that jar. Nothing was changed.' });
  assert.equal(findClassErrorText(new ApiError(500, '/api/crashes/find-class', body)), 'WatchTower could not read that jar. Nothing was changed.');
  assert.equal(findClassErrorText(new ApiError(400, '/api/crashes/find-class', JSON.stringify({ error: 'Give a class name.' }))), 'Give a class name.');
});

test('crashHeadingCopy pairs group count with repeat occurrences cleanly', () => {
  assert.equal(crashHeadingCopy(0, 0), 'No crash needs you.');
  assert.equal(crashHeadingCopy(1, 1), '1 crash needs you.');
  assert.equal(crashHeadingCopy(1, 8), '1 crash, happened 8 times');
  assert.equal(crashHeadingCopy(2, 9), '2 crashes, happened 9 times');
  assert.equal(crashHeadingCopy(3, 3), '3 crashes need you.');
});

test('crashReportRows lists every file newest-first with boot labels', () => {
  const card = {
    leadFile: 'crash-b.txt',
    leadPageFile: 'crash-b.html',
    lastAt: '2026-12-18T10:15:00Z',
    reviewed: false,
    occurrences: [
      { file: 'crash-a.txt', time: '2026-12-18T09:05:00Z', acknowledged: false },
      { file: 'crash-c.txt', time: '2026-12-18T11:30:00Z', acknowledged: false },
      { file: 'crash-b.txt', time: '2026-12-18T10:15:00Z', acknowledged: false, pageFile: 'crash-b.html' },
    ],
  };
  const events = [
    { type: 'server_start', time: '2026-12-18T09:00:00Z' },
    { type: 'server_start', time: '2026-12-18T10:00:00Z' },
  ];
  const rows = crashReportRows(card, events, 'UTC');
  assert.deepEqual(rows.map((r) => r.file), ['crash-c.txt', 'crash-b.txt', 'crash-a.txt']);
  assert.equal(rows[0]?.bootLabel, 'Boot #2 (10:00)');
  assert.equal(rows[1]?.bootLabel, 'Boot #2 (10:00)');
  assert.equal(rows[1]?.pageFile, 'crash-b.html');
  assert.equal(rows[2]?.bootLabel, 'Boot #1 (09:00)');
});
