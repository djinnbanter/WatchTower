import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  ERROR_COPY,
  HISTORY_EMPTY,
  LIST_ROWS,
  SKELETON_SHAPE,
  TRIAGE_BLOCKS,
  emptyHistoryText,
  failedLine,
  modNotFoundText,
  pageState,
  triedAgainLine,
} from '../src/kit/pageState';

test('pageState: data on screen always wins, even over a failed refresh', () => {
  assert.equal(pageState({ pending: false, failed: true, hasData: true }), 'ready');
  assert.equal(pageState({ pending: true, failed: false, hasData: true }), 'ready');
  assert.equal(pageState({ pending: false, failed: false, hasData: true, empty: true }), 'empty');
});

test('pageState: with no data it is loading, then error, then empty', () => {
  assert.equal(pageState({ pending: true, failed: false, hasData: false }), 'loading');
  assert.equal(pageState({ pending: false, failed: true, hasData: false }), 'error');
  assert.equal(pageState({ pending: false, failed: false, hasData: false }), 'empty');
  // A failure beats pending: a retry in flight keeps the error panel up.
  assert.equal(pageState({ pending: true, failed: true, hasData: false }), 'error');
});

test('skeleton shape per page follows the DeskLoading screens', () => {
  assert.deepEqual(SKELETON_SHAPE, {
    overview: 'overview',
    live: 'live',
    insights: 'insights',
    startup: 'panels',
    spark: 'panels',
    issues: 'triage',
    crashes: 'triage',
    logs: 'list',
    activity: 'list',
    mods: 'list',
    mod: 'panels',
  });
});

test('skeleton row widths and heights are the board numbers', () => {
  assert.deepEqual(LIST_ROWS.widths, [40, 57, 74, 56, 73, 55, 72, 48, 66]);
  assert.equal(LIST_ROWS.height, 64);
  assert.deepEqual(TRIAGE_BLOCKS.map((b) => [b.title, b.widths.length, b.height]), [
    ['Needs you', 3, 76],
    ['Worth knowing', 2, 64],
    ['History', 2, 64],
  ]);
  assert.deepEqual(TRIAGE_BLOCKS[0]!.widths, [40, 57, 74]);
});

test('error copy names every page and reads as one sentence each', () => {
  const pages = Object.keys(SKELETON_SHAPE);
  for (const p of pages) {
    const c = ERROR_COPY[p as keyof typeof ERROR_COPY];
    assert.ok(c, p);
    assert.match(c.asked, /^the /);
    assert.ok(c.what.length > 0);
  }
  assert.equal(ERROR_COPY.mods.what, 'Mods');
  assert.equal(ERROR_COPY.mods.asked, 'the mod list');
});

test('failed and retry lines match the board wording', () => {
  const at = new Date(2026, 9, 31, 21, 46, 12);
  assert.equal(failedLine(at), 'Failed at 21:46.');
  assert.equal(
    triedAgainLine(at),
    'Tried again at 21:46:12. Still no answer. If it keeps failing, make a support pack or check the server log.',
  );
});

test('empty history words: filters first, then the quiet-range line with the check time', () => {
  assert.equal(emptyHistoryText('issue', { range: 30, filtered: true, checkedAt: '21:46' }), 'No issue matches these filters.');
  assert.equal(emptyHistoryText('crash', { range: 30, filtered: true }), 'No crash matches these filters.');
  assert.equal(emptyHistoryText('issue', { range: 30, filtered: false, checkedAt: '21:46' }), 'No issues in the last 30 days, checked at 21:46.');
  assert.equal(emptyHistoryText('crash', { range: 7, filtered: false, checkedAt: '21:46' }), 'No crashes in the last 7 days, checked at 21:46.');
  assert.equal(emptyHistoryText('crash', { range: 7, filtered: false }), 'No crashes in the last 7 days.');
  assert.equal(HISTORY_EMPTY.issue.plural, 'issues');
});

test('mod not found: a near miss reads as a typo, anything else does not guess', () => {
  const known = ['jei', 'create', 'sodium'];
  const typo = modNotFoundText('jeii', known);
  assert.equal(typo.headline, 'No mod called “jeii” is installed. That looks like a typo, so check the spelling.');
  const gone = modNotFoundText('mekanism', known);
  assert.equal(gone.headline, 'No mod called “mekanism” is installed.');
  assert.match(gone.sub, /removed or renamed/);
  assert.match(gone.sub, /Activity lists every mod that was added, removed or updated\.$/);
  assert.equal(modNotFoundText('jei', known).headline.includes('typo'), false);
  assert.equal(modNotFoundText('ab', ['ac']).headline.includes('typo'), false, 'short ids never count as typos');
});

test('no em or en dashes in the state copy', () => {
  const all = JSON.stringify([ERROR_COPY, HISTORY_EMPTY, TRIAGE_BLOCKS, failedLine(new Date()), triedAgainLine(new Date()), modNotFoundText('x', [])]);
  assert.ok(!all.includes(String.fromCharCode(0x2013)) && !all.includes(String.fromCharCode(0x2014)));
});

test('issues history empty line carries the check time when the page has one', async () => {
  const { historyView } = await import('../src/pages/issues/board');
  const base = { range: 30 as const, kind: 'all', status: 'all' as const, query: '', sort: 'new' as const, nowMs: Date.UTC(2026, 9, 31, 21, 46) };
  assert.equal(historyView([], { ...base, checkedAt: '21:46' }).emptyText, 'No issues in the last 30 days, checked at 21:46.');
  assert.equal(historyView([], base).emptyText, 'No issues in the last 30 days.');
  assert.equal(historyView([], { ...base, query: 'zz', checkedAt: '21:46' }).emptyText, 'No issue matches these filters.');
});
