import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireOpsCache } from '../src/api/wire.gen';
import {
  explainerSummary,
  mergeExplainerCards,
  readExplainerCards,
  splitByBucket,
} from '../src/features/modExplainer';
import { buildModsWorkspace } from '../src/pages/mods/view';
import { buildProblemsBoard } from '../src/pages/mods/problemsView';

const ops = JSON.parse(readFileSync('mock/routes/ops-cache.json', 'utf8')) as WireOpsCache;
const rows = (ops as unknown as { mod_log_errors: { entries: unknown[]; summary: unknown } }).mod_log_errors;

function byId(cards: ReturnType<typeof readExplainerCards>, id: string) {
  const c = cards.find((x) => x.modId === id);
  assert.ok(c, `card ${id}`);
  return c;
}

test('one card per mod, worst verdict first, named by display_name', () => {
  const cards = readExplainerCards(rows.entries);
  assert.equal(cards.length, new Set(cards.map((c) => c.modId)).size);
  assert.equal(cards.length, rows.entries.length);
  assert.deepEqual(
    cards.slice(0, 2).map((c) => c.verdict),
    ['fix_this', 'fix_this'],
  );
  assert.equal(cards[cards.length - 1]!.verdict, 'nothing_to_do');
  assert.equal(byId(cards, 'railways').displayName, "Create: Steam 'n' Rails");
  assert.equal(byId(cards, 'powergrid').verdict, 'fix_this');
  assert.equal(byId(cards, 'sable').reasonKind, 'version_mismatch');
});

test('true counts add the files beyond the 40-file sample', () => {
  const rail = byId(readExplainerCards(rows.entries), 'railways');
  assert.equal(rail.dataFiles.length, 40);
  assert.equal(rail.files, 246);
  assert.equal(rail.lines, 2952);
  const small = byId(readExplainerCards(rows.entries), 'createdeco');
  assert.equal(small.files, 0);
  assert.equal(small.lines, 25);
});

test('groups name the missing mods, biggest first, summed over reasons', () => {
  const rail = byId(readExplainerCards(rows.entries), 'railways');
  assert.equal(rail.groups[0]!.name, "Oh The Biomes You'll Go");
  assert.equal(rail.groups[0]!.count, 1008);
  assert.equal(rail.groups.length, 6, 'the six mods it ships extras for; its 144 broken recipes name no mod');
  assert.equal(rail.groups.reduce((n, g) => n + g.count, 0), 2808);
  const merged = mergeExplainerCards(rail, {
    ...rail,
    reasons: [
      {
        ...rail.reasons[0]!,
        kind: 'version_mismatch',
        verdict: 'tell_author',
        with: [{ namespace: 'byg', name: "Oh The Biomes You'll Go", count: 6 }],
      },
    ],
  });
  assert.equal(merged.groups.find((g) => g.namespace === 'byg')!.count, 1014);
});

test('merging two rows of one mod keeps one card with the worse verdict and the larger count', () => {
  const cards = readExplainerCards([
    { mod_id: 'a', display_name: 'A', total: 3, verdict: 'nothing_to_do', reason: 'Leftovers.', reason_kind: 'leftover_files' },
    { mod_id: 'a', display_name: 'A', total: 5, verdict: 'fix_this', reason: 'Broke.', reason_kind: 'real_problem' },
  ]);
  assert.equal(cards.length, 1);
  assert.equal(cards[0]!.verdict, 'fix_this');
  assert.equal(cards[0]!.lines, 5);
  assert.equal(cards[0]!.reason, 'Broke.');
});

test('rows saved before beta.3 get a fallback verdict and the stored explanation', () => {
  const [warn, crit] = readExplainerCards([
    { mod_id: 'old', total: 2, severity: 'warning', explanation: 'Old words.' },
    { mod_id: 'older', total: 9, severity: 'critical', explanation: 'Worse.' },
  ]).reverse();
  assert.equal(warn!.verdict, 'tell_author');
  assert.equal(warn!.verdictLabel, 'Tell the mod author');
  assert.equal(warn!.reason, 'Old words.');
  assert.equal(crit!.verdict, 'fix_this');
});

test('summary uses the server counts when they match, and counts the cards when they do not', () => {
  const cards = readExplainerCards(rows.entries);
  const s = explainerSummary(cards, rows.summary);
  assert.deepEqual(s, {
    mods: 13,
    lines: 3552,
    needsAction: 2,
    worthALook: 7,
    safeToIgnore: 4,
  });
  const split = splitByBucket(cards);
  assert.equal(split.needs.length, s.needsAction);
  assert.equal(split.look.length, s.worthALook);
  assert.equal(split.safe.length, s.safeToIgnore);
  // Server counted a different number of mods: trust what is on screen.
  const off = explainerSummary(cards.slice(0, 5), rows.summary);
  assert.equal(off.mods, 5);
  assert.equal(off.needsAction + off.worthALook + off.safeToIgnore, 5);
  // No summary at all.
  assert.equal(explainerSummary(cards).mods, 13);
});

test('problems board: one card per mod, merged notes, safe cards folded', () => {
  const ws = buildModsWorkspace({
    ops,
    configHealth: {
      refreshing: false,
      scanned_at: '2026-10-31T21:46:00Z',
      issues: [{ mod_id: 'farmersdelight', path: 'config/farmersdelight-common.toml', reason: 'Keep inventory is on', severity: 'warning' }],
    },
  });
  const board = ws.problemsBoard;
  const all = [...board.needs, ...board.look, ...board.safe, ...board.reviewed];
  assert.equal(all.length, new Set(all.map((c) => c.modId)).size);

  // Farmer's Delight: log row, mod issue and config warning are one card.
  const fd = all.filter((c) => c.modId === 'farmersdelight');
  assert.equal(fd.length, 1);
  assert.equal(fd[0]!.reasons.length, 1);
  assert.ok(fd[0]!.notes.some((n) => n.label === 'Config file'));

  // A mod with only a note (duplicate jar) still gets a card.
  const jei = all.find((c) => c.modId === 'jei');
  assert.ok(jei);
  assert.equal(jei.lines, 0);
  assert.equal(jei.issueKey, '');

  // Harmless mods land in the folded group, real problems do not.
  assert.ok(board.safe.every((c) => c.verdict === 'nothing_to_do'));
  assert.ok(board.safe.some((c) => c.modId === 'create_connected'));
  assert.ok(board.look.some((c) => c.modId === 'railways'), 'its broken recipes make it worth a look');
  assert.ok(board.needs.some((c) => c.modId === 'powergrid'));
  assert.ok(!board.needs.some((c) => c.modId === 'railways'));

  // Header counts match the cards on screen.
  assert.equal(board.summary.needsAction, board.needs.length);
  assert.equal(board.summary.worthALook, board.look.length);
  assert.equal(board.summary.safeToIgnore, board.safe.length);
  assert.equal(ws.tabCounts.problems, board.needs.length + board.look.length);
});

test('marking a mod reviewed moves its card out of the counts', () => {
  const board = buildProblemsBoard({
    logRows: rows.entries,
    issueRows: [],
    problems: [],
    serverSummary: rows.summary,
    ackedKeys: new Set(['mod:powergrid']),
    nameById: new Map(),
  });
  assert.equal(board.reviewed.length, 1);
  assert.equal(board.reviewed[0]!.modId, 'powergrid');
  assert.equal(board.needs.length, 1);
  assert.equal(board.summary.needsAction, 1);
});

test('the Problems tab uses no raw jargon words', () => {
  const src = [
    'ProblemCards.tsx',
    'ProblemsHeader.tsx',
    'ModsProblemsPanel.tsx',
    'ModsAdvancedTools.tsx',
    'problemsView.ts',
  ]
    .map((f) => readFileSync(`src/pages/mods/${f}`, 'utf8'))
    .join('\n');
  for (const word of ['logger_error', 'loot parse', 'Advisory', 'Connector', 'Mod forensics', 'Index stale', 'Log errors']) {
    assert.ok(!src.includes(word), `jargon: ${word}`);
  }
});
