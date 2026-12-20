import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireLogsContent, WireLogsList } from '../src/api/wire.gen';
import { parseMcLog } from '../src/pages/logs/parseLog';
import {
  RAW_LOG_VIEWER_TEXT,
  SEARCH_PLACEHOLDER,
  buildLogsView,
  emptyLogText,
  formatLinesForExport,
  readAtLabel,
  pickDefaultLogFile,
  shouldFetchRawLog,
  stepMatchIndex,
} from '../src/pages/logs/view';

const read = <T,>(name: string): T =>
  JSON.parse(readFileSync(new URL(`../mock/routes/${name}`, import.meta.url), 'utf8')) as T;

const logsContent = read<WireLogsContent>('logs-content.json');
const logsList = read<WireLogsList>('logs-list.json');

function assertNoDashes(text: string, label: string) {
  assert.ok(!text.includes('\u2014'), `${label} must not contain an em dash`);
  assert.ok(!text.includes('\u2013'), `${label} must not contain an en dash`);
}

test('parseMcLog parses NeoForge, vanilla, chat, Can\'t keep up, and stack traces from logs-content.json', () => {
  const parsed = parseMcLog(logsContent.content);
  assert.equal(parsed.lineCount, 34);
  assert.equal(parsed.entries.length, 27);
  assert.equal(parsed.counts.ERROR, 2);
  assert.equal(parsed.counts.WARN, 8);
  assert.equal(parsed.counts.DEBUG, 2);
  assert.equal(parsed.counts.INFO, 15);

  const neoSpark = parsed.entries.find((e) => e.logger === 'spark');
  assert.ok(neoSpark);
  assert.equal(neoSpark.message, 'Profiler started.');
  assert.equal(neoSpark.thread, 'Server thread');

  const neoMoon = parsed.entries.find((e) => e.logger === 'moonlight');
  assert.ok(neoMoon);
  assert.equal(neoMoon.level, 'WARN');

  const chats = parsed.entries.filter((e) => e.isChat);
  assert.equal(chats.length, 8);
  assert.equal(chats[0]?.message, '<Kestrel_> anyone selling iron? i have emeralds');

  const cmdInfo = parsed.entries.find((e) => e.message.startsWith('[ella:'));
  assert.ok(cmdInfo);
  assert.equal(cmdInfo.isChat, false);

  const errors = parsed.entries.filter((e) => e.level === 'ERROR');
  assert.equal(errors.length, 2);
  assert.ok(errors[0]!.lines.length > 1);
  assert.match(errors[0]!.stack, /ContraptionCollider|ControlsBlockEntity/);

  assert.ok(parsed.threads.includes('Server thread'));
  assert.ok(parsed.threads.includes('Worker-Main-12'));
  assert.ok(parsed.threads.includes('Netty Epoll Server IO #3'));
});

test('parseMcLog handles dated NeoForge lines, loose headers, leading unknown lines, and empty input', () => {
  const empty = parseMcLog('');
  assert.equal(empty.entries.length, 0);
  assert.equal(empty.lineCount, 0);
  assert.deepEqual(empty.threads, []);

  const sample = [
    'Boot banner line without header',
    '[31Oct2026 21:30:12.123] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Starting server',
    '[21:31:00] [main/WARN] Loose warning without colon',
  ].join('\n');
  const parsed = parseMcLog(sample);
  assert.equal(parsed.entries.length, 3);
  assert.equal(parsed.entries[0]?.level, 'UNKNOWN');
  assert.equal(parsed.entries[0]?.timeShort, '-');
  assert.equal(parsed.entries[1]?.timeShort, '21:30:12');
  assert.equal(parsed.entries[1]?.logger, 'net.minecraft.server.MinecraftServer');
  assert.equal(parsed.entries[2]?.level, 'WARN');
});

test('shouldFetchRawLog blocks viewers and null files, allows owner and admin', () => {
  assert.equal(RAW_LOG_VIEWER_TEXT, 'Viewers cannot see the raw log.');
  assert.equal(shouldFetchRawLog('viewer', 'latest.log'), false);
  assert.equal(shouldFetchRawLog(undefined, 'latest.log'), false);
  assert.equal(shouldFetchRawLog('admin', null), false);
  assert.equal(shouldFetchRawLog('owner', ''), false);
  assert.equal(shouldFetchRawLog('admin', 'latest.log'), true);
  assert.equal(shouldFetchRawLog('owner', 'debug.log'), true);
});

test('pickDefaultLogFile prefers latest.log, honours preferred, and falls back to newest mtime', () => {
  assert.equal(pickDefaultLogFile(logsList.files), 'latest.log');
  assert.equal(pickDefaultLogFile(logsList.files, 'debug.log'), 'debug.log');
  assert.equal(pickDefaultLogFile(logsList.files, 'missing.log'), 'latest.log');
  assert.equal(
    pickDefaultLogFile([
      { name: 'older.log.gz', size: 100, mtime: 100, gz: true },
      { name: 'newer.log.gz', size: 100, mtime: 500, gz: true },
    ]),
    'newer.log.gz',
  );
  assert.equal(pickDefaultLogFile([]), null);
});

test('buildLogsView defaults to oldest-first and reverses on newest-first', () => {
  const { entries } = parseMcLog(logsContent.content);
  const oldest = buildLogsView({
    entries,
    level: 'all',
    thread: 'all',
    query: '',
    regex: false,
    order: 'oldest',
    file: 'latest.log',
    matchIndex: 0,
  });
  assert.equal(oldest.rows.length, 27);
  assert.equal(oldest.rows[0]?.timeShort, '21:30:12');
  assert.equal(oldest.rows[oldest.rows.length - 1]?.timeShort, '21:46:12');
  assert.equal(oldest.headline, '2 errors and 8 warnings in latest.log, from 21:30 on.');
  assert.equal(
    oldest.subline,
    '6 of the warnings are “Can’t keep up”, the server falling behind. The Issues page tracks that lag.',
  );
  assert.equal(oldest.firstProblemId, 2);

  const newest = buildLogsView({
    entries,
    level: 'all',
    thread: 'all',
    query: '',
    regex: false,
    order: 'newest',
    file: 'latest.log',
    matchIndex: 0,
  });
  assert.equal(newest.rows[0]?.timeShort, '21:46:12');
  assert.equal(newest.rows[newest.rows.length - 1]?.timeShort, '21:30:12');
});

test('buildLogsView provides 7 level chips with accurate counts and thread filtering', () => {
  const { entries } = parseMcLog(logsContent.content);
  const view = buildLogsView({
    entries,
    level: 'problems',
    thread: 'Server thread',
    query: '',
    regex: false,
    order: 'oldest',
    file: 'latest.log',
    matchIndex: 0,
  });

  assert.equal(view.levelChips.length, 7, 'chat and debug both have lines in the sample');
  const chipMap = Object.fromEntries(view.levelChips.map((c) => [c.id, c.count]));
  assert.deepEqual(chipMap, {
    all: 27,
    problems: 10,
    ERROR: 2,
    WARN: 8,
    INFO: 7,
    chat: 8,
    DEBUG: 2,
  });
  assert.ok(view.rows.every((r) => (r.level === 'WARN' || r.level === 'ERROR') && r.thread === 'Server thread'));
  assert.equal(view.rows.length, 7);

  const chatView = buildLogsView({
    entries,
    level: 'chat',
    thread: 'all',
    query: '',
    regex: false,
    order: 'oldest',
    file: 'latest.log',
    matchIndex: 0,
  });
  assert.equal(chatView.rows.length, 8);
  assert.ok(chatView.rows.every((r) => r.isChat));
});

test('buildLogsView highlights plaintext and regex matches in context without hiding rows', () => {
  const { entries } = parseMcLog(logsContent.content);

  const plain = buildLogsView({
    entries,
    level: 'all',
    thread: 'all',
    query: 'overloaded',
    regex: false,
    order: 'oldest',
    file: 'latest.log',
    matchIndex: 1,
  });
  assert.equal(plain.badPattern, false);
  assert.equal(plain.rows.length, 27, 'non-matching rows stay visible in context');
  assert.equal(plain.matchIds.length, 6);
  assert.equal(plain.activeMatchIndex, 1);
  assert.equal(plain.matchText, '2 of 6');
  const activeRow = plain.rows.find((r) => r.id === plain.activeMatchId)!;
  assert.equal(activeRow.isActiveMatch, true);
  assert.equal(activeRow.hit.toLowerCase(), 'overloaded');
  assert.equal(`${activeRow.pre}${activeRow.hit}${activeRow.post}`, activeRow.message);

  const rx = buildLogsView({
    entries,
    level: 'all',
    thread: 'all',
    query: 'behind|Contraption',
    regex: true,
    order: 'oldest',
    file: 'latest.log',
    matchIndex: -1,
  });
  assert.equal(rx.badPattern, false);
  assert.equal(rx.matchIds.length, 7);
  assert.equal(rx.activeMatchIndex, 6);
});

test('buildLogsView handles invalid regex safely and gates truncationText on truncated === true', () => {
  const { entries } = parseMcLog(logsContent.content);

  const bad = buildLogsView({
    entries,
    level: 'all',
    thread: 'all',
    query: '[unclosed',
    regex: true,
    order: 'oldest',
    file: 'latest.log',
    truncated: false,
    notice: 'Ignored when not truncated',
    matchIndex: 0,
  });
  assert.equal(bad.badPattern, true);
  assert.deepEqual(bad.matchIds, []);
  assert.equal(bad.matchText, '');
  assert.equal(bad.truncationText, null);

  const trunc = buildLogsView({
    entries,
    level: 'all',
    thread: 'all',
    query: '',
    regex: false,
    order: 'oldest',
    file: 'latest.log',
    truncated: true,
    notice: 'Showing last 500 lines (file trimmed at 1 MB).',
    matchIndex: 0,
  });
  assert.equal(trunc.truncationText, 'Showing last 500 lines (file trimmed at 1 MB).');
});

test('formatLinesForExport exports visible rows and empty log has no dashes or NaN', () => {
  const { entries } = parseMcLog(logsContent.content);
  const errorOnly = buildLogsView({
    entries,
    level: 'ERROR',
    thread: 'all',
    query: '',
    regex: false,
    order: 'oldest',
    file: 'latest.log',
    matchIndex: 0,
  });
  const exported = formatLinesForExport(errorOnly.rows);
  assert.match(exported, /ControlsBlockEntity\.tick/);
  assert.match(exported, /CommandRuntimeException/);

  const emptyView = buildLogsView({
    entries: [],
    level: 'all',
    thread: 'all',
    query: '',
    regex: false,
    order: 'oldest',
    file: null,
    matchIndex: 0,
  });
  assert.equal(emptyView.headline, 'No errors or warnings');
  assert.ok(!emptyView.headline.includes('NaN'));
  assert.ok(!emptyView.subline.includes('undefined'));
  assertNoDashes(emptyView.headline, 'empty headline');
  assertNoDashes(emptyView.subline, 'empty subline');
  assertNoDashes(RAW_LOG_VIEWER_TEXT, 'RAW_LOG_VIEWER_TEXT');
});

test('stepMatchIndex steps forward and back and wraps at both ends', () => {
  assert.equal(stepMatchIndex(0, 1, 6), 1);
  assert.equal(stepMatchIndex(5, 1, 6), 0, 'next from the last match wraps to the first');
  assert.equal(stepMatchIndex(0, -1, 6), 5, 'previous from the first match wraps to the last');
  assert.equal(stepMatchIndex(2, -1, 6), 1);
  assert.equal(stepMatchIndex(0, 1, 1), 0);
  assert.equal(stepMatchIndex(3, 1, 0), 0, 'no matches stays at zero');
});

test('board story: level pill counts and answer line for the sample log', () => {
  const { entries } = parseMcLog(logsContent.content);
  const view = buildLogsView({
    entries, level: 'all', thread: 'all', query: '', regex: false, order: 'oldest', file: 'latest.log', matchIndex: 0,
  });
  assert.deepEqual(
    view.levelChips.map((c) => `${c.label} ${c.count}`),
    ['All 27', 'Problems 10', 'Errors 2', 'Warnings 8', 'Info 7', 'Chat 8', 'Debug 2'],
  );
  assert.equal(view.headline, '2 errors and 8 warnings in latest.log, from 21:30 on.');
  const lagFree = buildLogsView({
    entries: entries.filter((e) => !/keep up/i.test(e.message)),
    level: 'all', thread: 'all', query: '', regex: false, order: 'oldest', file: 'latest.log', matchIndex: 0,
  });
  assert.ok(!lagFree.subline.includes('Issues page'), 'the Issues sentence only follows a lag count');
});

test('search placeholder and empty text follow the board', () => {
  assert.equal(SEARCH_PLACEHOLDER, 'Search, or a pattern like behind|overloaded');
  assert.equal(
    emptyLogText({ hasFilters: true, noFiles: false, file: 'latest.log', readAt: '21:46' }),
    'No lines match these filters.',
  );
  assert.equal(
    emptyLogText({ hasFilters: false, noFiles: false, file: 'latest.log', readAt: '21:46' }),
    'latest.log had no lines when it was read at 21:46.',
  );
  assert.equal(
    emptyLogText({ hasFilters: false, noFiles: false, file: 'latest.log', readAt: null }),
    'latest.log had no lines when it was read.',
  );
  assert.equal(
    emptyLogText({ hasFilters: false, noFiles: true, file: null, readAt: null }),
    'No log files are available.',
  );
  assert.equal(readAtLabel(new Date(2026, 11, 8, 21, 46, 12).getTime()), '21:46');
  assert.equal(readAtLabel(new Date(2026, 11, 8, 7, 5, 0).getTime()), '07:05');
  assertNoDashes(SEARCH_PLACEHOLDER, 'placeholder');
});

test('rows carry the logger prefix the board shows in front of the message', () => {
  const { entries } = parseMcLog(logsContent.content);
  const view = buildLogsView({
    entries, level: 'all', thread: 'all', query: '', regex: false, order: 'oldest', file: 'latest.log', matchIndex: 0,
  });
  const spark = view.rows.find((r) => r.logger === 'spark')!;
  assert.equal(spark.prefix, '[spark/]: ');
  assert.equal(spark.message, 'Profiler started.');
  const plain = view.rows.find((r) => r.timeShort === '21:30:12')!;
  assert.equal(plain.prefix, '');
});

test('headline names the file and says the time is the first line, not the server start', () => {
  const entries = Array.from({ length: 3 }, (_, i) => ({
    id: i, timeShort: i === 0 ? '22:58:01' : '22:59:00', level: i === 0 ? 'ERROR' : 'WARN', message: 'x', lines: ['x'], isChat: false,
  })) as never[];
  const v = buildLogsView({ entries, level: 'all', thread: 'all', query: '', regex: false, order: 'oldest', file: 'latest.log', matchIndex: 0 });
  assert.equal(v.headline, '1 error and 2 warnings in latest.log, from 22:58 on.');
  const noFile = buildLogsView({ entries, level: 'all', thread: 'all', query: '', regex: false, order: 'oldest', file: null, matchIndex: 0 });
  assert.equal(noFile.headline, '1 error and 2 warnings, from 22:58 on.');
});

test('chips with a zero count are not returned, except the one that is pressed', () => {
  const mk = (id: number, level: string, isChat = false) => ({ id, timeShort: '10:00:00', level, message: 'm', lines: ['m'], isChat }) as never;
  const entries = [mk(0, 'INFO'), mk(1, 'WARN'), mk(2, 'ERROR')];
  const base = { entries, thread: 'all', query: '', regex: false, order: 'oldest' as const, file: 'latest.log', matchIndex: 0 };
  const v = buildLogsView({ ...base, level: 'all' });
  assert.deepEqual(v.levelChips.map((c) => c.label), ['All', 'Problems', 'Errors', 'Warnings', 'Info']);
  const pressed = buildLogsView({ ...base, level: 'chat' });
  assert.deepEqual(pressed.levelChips.map((c) => c.label), ['All', 'Problems', 'Errors', 'Warnings', 'Info', 'Chat']);
});

test('row alt follows the entry, so a long stack trace is one stripe', () => {
  const stack = Array.from({ length: 40 }, (_, i) => `\tat a.b.C${i}`);
  const entries = [
    { id: 0, timeShort: '10:00:00', level: 'ERROR', message: 'boom', lines: ['boom', ...stack], stack: stack.join('\n'), isChat: false },
    { id: 1, timeShort: '10:00:01', level: 'INFO', message: 'ok', lines: ['ok'], isChat: false },
    { id: 2, timeShort: '10:00:02', level: 'INFO', message: 'ok2', lines: ['ok2'], isChat: false },
  ] as never[];
  const v = buildLogsView({ entries, level: 'all', thread: 'all', query: '', regex: false, order: 'oldest', file: 'latest.log', matchIndex: 0 });
  assert.deepEqual(v.rows.map((r) => r.alt), [false, true, false]);
});
