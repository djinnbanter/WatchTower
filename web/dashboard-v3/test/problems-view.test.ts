import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireOpsCache } from '../src/api/wire.gen';
import {
  OTHER_MOD,
  OWN_ITEMS,
  byModLead,
  leadSentence,
  missingRows,
  moreLine,
  pointRows,
  pointStatus,
  splitStepIds,
  stepsAfterLead,
} from '../src/pages/mods/problemDetail';
import {
  canOpenPointRow,
  filterPointLines,
  olderLogsNote,
  pointLinesCopy,
  pointLinesQuery,
  pointLinesSub,
  pointLinesTitle,
  readPointLines,
} from '../src/pages/mods/problemLines';
import {
  buildProblemCards,
  buildProblemGroups,
  categoryTitleOf,
  mergePointsAt,
  pointsAtByMod,
  readPointsAt,
  problemRowOf,
  shortReasonOf,
  splitSharedSteps,
  type ProblemCard,
} from '../src/pages/mods/problemsView';
import { buildModsWorkspace, modCapabilities } from '../src/pages/mods/view';

const ops = JSON.parse(readFileSync('mock/routes/ops-cache.json', 'utf8')) as WireOpsCache;

function card(id: string, lines: number, steps: string[], over: Partial<ProblemCard> = {}): ProblemCard {
  return {
    modId: id,
    displayName: id.toUpperCase(),
    verdict: 'tell_author',
    verdictLabel: 'Tell the mod author',
    reasonKind: 'broken_recipe',
    reasonTitle: 'Recipes that will not load',
    reason: 'Some recipes could not load.',
    lines,
    files: 0,
    reasons: [],
    groups: [],
    dataFiles: [],
    sampleLines: [],
    topRecipes: [],
    issueKey: `mod:${id}`,
    reviewed: false,
    notes: [],
    fixSteps: steps,
    ...over,
  };
}

test('twelve cards that share two of three steps show those two once and keep one each', () => {
  const a = 'Update the mod to its newest version.';
  const b = 'Restart the server and read the log again.';
  const cards = Array.from({ length: 12 }, (_, i) => card(`m${i}`, 12 - i, [a, b, `Only for m${i}.`]));
  const { shared, cards: out } = splitSharedSteps(cards);
  assert.deepEqual(shared, [a, b]);
  assert.equal(out.length, 12);
  for (const [i, c] of out.entries()) assert.deepEqual(c.fixSteps, [`Only for m${i}.`]);
});

test('one card, or cards with different steps, share nothing', () => {
  assert.deepEqual(splitSharedSteps([card('a', 1, ['x'])]).shared, []);
  assert.deepEqual(splitSharedSteps([card('a', 1, ['x']), card('b', 1, ['y'])]).shared, []);
  assert.equal(splitSharedSteps([card('a', 1, ['x']), card('b', 1, ['y'])]).cards[0]!.fixSteps[0], 'x');
});

test('a card with no steps at all means nothing is shared', () => {
  const r = splitSharedSteps([card('a', 1, ['x']), card('b', 1, [])]);
  assert.deepEqual(r.shared, []);
});

test('short reason puts the mod count into the title', () => {
  const c = card('railways', 2952, [], {
    reasonKind: 'extras_missing_mod',
    reasonTitle: "Extras for mods you don't have",
    groups: Array.from({ length: 6 }, (_, i) => ({ namespace: `n${i}`, name: `N${i}`, count: 10 })),
  });
  assert.equal(shortReasonOf(c), "Extras for 6 mods you don't have");
  assert.equal(shortReasonOf(card('x', 3, [])), 'Recipes that will not load');
  assert.equal(shortReasonOf(card('p', 0, [], { notes: [{ id: 'n', label: 'Advice', title: 'Two copies of JEI', detail: '', fixSteps: [], hints: [] }] })), 'Two copies of JEI');
});

test('rows are sorted by lines, most first, inside each group', () => {
  const groups = buildProblemGroups({
    needs: [],
    look: [card('a', 3, []), card('b', 40, []), card('c', 7, [])],
    safe: [],
  });
  const worth = groups.find((g) => g.id === 'worth')!;
  assert.deepEqual(worth.rows.map((r) => r.detail.modId), ['b', 'c', 'a']);
  assert.equal(worth.rows[0]!.lines, 40);
  assert.equal(worth.rows[0]!.modName, 'B');
  assert.equal(worth.title, 'Worth a look');
});

test('empty groups are left out', () => {
  assert.deepEqual(buildProblemGroups({ needs: [], look: [], safe: [] }), []);
});

test('the AMP mock board: 13 mods, 3,552 lines, Power Grid first under Needs action', () => {
  const ws = buildModsWorkspace({ ops });
  const groups = ws.problemsBoard.groups;
  const rows = groups.flatMap((g) => g.rows);
  const logged = rows.filter((r) => r.lines > 0);
  assert.equal(logged.length, 13);
  assert.equal(rows.length, 14, 'plus the duplicate JEI jar, which has a note and no log lines');
  assert.equal(rows.reduce((n, r) => n + r.lines, 0), 3552);
  const needs = groups.find((g) => g.id === 'needs')!;
  assert.equal(needs.rows[0]!.detail.modId, 'powergrid');
  assert.equal(needs.rows[0]!.lines, 12);
  const worth = groups.find((g) => g.id === 'worth')!;
  const rail = worth.rows.find((r) => r.detail.modId === 'railways')!;
  assert.equal(rail.lines, 2952);
  assert.equal(rail.shortReason, 'Broken recipe or loot table in the mod');
  assert.equal(worth.rows[0]!.detail.modId, 'railways', 'the most lines first');
  assert.equal(worth.rows.length, 8, 'seven mods with log lines plus the duplicate JEI jar note');
  assert.equal(groups.find((g) => g.id === 'safe')!.rows.length, 4);
  assert.deepEqual(
    { ...ws.problemsBoard.summary },
    { mods: 14, lines: 3552, needsAction: 2, worthALook: 8, safeToIgnore: 4 },
    'the header counts every row on screen, the JEI note included',
  );
});

// beta.5: plain kind titles (task 1.4) and the open-row drafts (task 4.3).

test('the row shows category_title, and category_label only when the title is missing', () => {
  const row = {
    mod_id: 'lootmod',
    total: 4,
    top_category: 'loot_parse',
    category_label: 'loot parse',
    category_title: 'Broken loot tables',
  };
  const base = { issueRows: [], problems: [], ackedKeys: new Set<string>(), nameById: new Map<string, string>() };
  const [titled] = buildProblemCards({ ...base, logRows: [row] });
  assert.equal(problemRowOf(titled!).shortReason, 'Broken loot tables');
  const { category_title: _drop, ...old } = row;
  const [legacy] = buildProblemCards({ ...base, logRows: [old] });
  assert.equal(problemRowOf(legacy!).shortReason, 'loot parse');
  assert.equal(categoryTitleOf(row), 'Broken loot tables');
  assert.equal(categoryTitleOf(old), 'loot parse');
  assert.equal(categoryTitleOf({ category_title: '  ', category_label: 'loot parse' }), 'loot parse');
});

test('a reason title from the server still wins over the kind title', () => {
  const [c] = buildProblemCards({
    logRows: [{ mod_id: 'm', total: 2, reason_title: 'Leftover files in the mod', category_title: 'Broken loot tables' }],
    issueRows: [],
    problems: [],
    ackedKeys: new Set(),
    nameById: new Map(),
  });
  assert.equal(c!.reasonTitle, 'Leftover files in the mod');
});

test('a run of ids comes out of the step and the sentence still reads', () => {
  const s = splitStepIds(
    "Add or update 'immersiveengineering:hemp_fiber, immersiveengineering:treated_wood, create:tomato_paste' only if you want its recipes.",
  );
  assert.deepEqual(s.ids, ['immersiveengineering:hemp_fiber', 'immersiveengineering:treated_wood', 'create:tomato_paste']);
  assert.equal(s.text, 'Add or update the mods named here only if you want their recipes.');
  const r = splitStepIds(
    'If minecraft:oak_planks, create:andesite_alloy and railways:track_byg_embur is meant to be here, add it or update it. If not, ignore this. If the name starts with minecraft:, a datapack was made for another game version.',
  );
  assert.equal(r.ids.length, 3);
  assert.equal(
    r.text,
    'If the mods named here are meant to be here, add them or update them. If not, ignore this. If the name starts with minecraft:, a datapack was made for another game version.',
  );
  assert.ok(!/[a-z_]+:[a-z_]+/.test(r.text.replace('minecraft:,', '')), 'no id left in the sentence');
});

test('one id, a time or a path stays in the step', () => {
  assert.deepEqual(splitStepIds('Remove create:wrench from the loot table.').ids, []);
  assert.equal(splitStepIds('Logged at 09:08 and 09:09.').ids.length, 0);
  assert.equal(splitStepIds('Read https://example.com/a and https://example.com/b.').ids.length, 0);
});

test('lead sentence: nothing to do says so, otherwise the first step, else what the verdict means', () => {
  const safe = card('s', 9, ['Update the mod.'], { verdict: 'nothing_to_do' });
  assert.match(leadSentence(safe), /^Nothing to do\./);
  assert.deepEqual(stepsAfterLead(safe), ['Update the mod.']);
  const work = card('w', 3, ['Update the mod to its newest version. Then restart.', 'Tell the author.']);
  assert.equal(leadSentence(work), 'Update the mod to its newest version.');
  assert.deepEqual(stepsAfterLead(work), ['Then restart.', 'Tell the author.']);
  assert.match(leadSentence(card('x', 3, [], { verdict: 'fix_this' })), /fix the cause/);
  for (const c of [safe, work, card('y', 1, [])]) assert.ok(!/\n/.test(leadSentence(c)));
});

function cardOf(modId: string): ProblemCard {
  const ws = buildModsWorkspace({ ops });
  return ws.problemsBoard.groups.flatMap((g) => g.rows).find((r) => r.detail.modId === modId)!.detail;
}

/** The card as an older server sends it: no points_at, so the Desk infers the table. */
function withoutPointsAt(c: ProblemCard): ProblemCard {
  const { pointsAt: _drop, ...old } = c;
  return old;
}

test("Steam 'n' Rails: every points_at row is listed, biggest first, its own items included", () => {
  const rail = cardOf('railways');
  assert.equal(rail.lines, 2952);
  const rows = pointRows(rail);
  assert.deepEqual(
    rows.map((r) => [r.name, r.lines, r.installed]),
    [
      ["Oh The Biomes You'll Go", 1008, false],
      ['TerraFirmaCraft', 720, false],
      ["Nature's Spirit", 432, false],
      ['The Twilight Forest', 288, false],
      ['Hex Casting', 216, false],
      ['Quark', 144, false],
      ['Create', 96, true],
      [OWN_ITEMS, 48, true],
    ],
  );
  assert.equal(rows.reduce((n, r) => n + r.lines, 0), 2952, 'the lines add up to the card');
  assert.equal(moreLine(rail), null);
  assert.equal(byModLead(rail), "Most of these lines come from mods you don't have. Those recipes are skipped and nothing breaks.");
  for (const st of stepsAfterLead(rail)) assert.ok(!/[a-z_]+:[a-z_]+_slab/.test(st), `no ids in "${st}"`);
});

test("the row for the mod's own items reads as such and says to tell the author", () => {
  const self = pointRows(cardOf('railways')).find((r) => r.self)!;
  assert.equal(self.key, 'railways');
  assert.equal(self.name, "This mod's own items");
  assert.equal(pointStatus(self.installed).text, 'Installed, tell the author');
  // Even if a server marked it not installed, it is the mod itself.
  const c = card('a', 5, [], { pointsAt: { rows: [{ mod_id: 'a', installed: false, lines: 5 }], moreLines: 0 } });
  assert.deepEqual(pointRows(c).map((r) => [r.name, r.installed]), [[OWN_ITEMS, true]]);
});

test("Steam 'n' Rails from an older server: every inferred row is listed", () => {
  const old = withoutPointsAt(cardOf('railways'));
  assert.deepEqual(
    pointRows(old).map((r) => [r.name, r.lines, r.installed]),
    [
      ["Oh The Biomes You'll Go", 1008, false],
      ['TerraFirmaCraft', 720, false],
      ["Nature's Spirit", 432, false],
      ['The Twilight Forest', 288, false],
      ['Hex Casting', 216, false],
      ['Create', 144, true],
      ['Quark', 144, false],
    ],
  );
});

test('readPointsAt: sorted, bad rows dropped, points_at_more kept, absent field stays absent', () => {
  assert.equal(readPointsAt({ mod_id: 'a' }), undefined);
  assert.equal(readPointsAt({ points_at: [] }), undefined);
  assert.deepEqual(
    readPointsAt({
      points_at: [
        { mod_id: 'b', installed: true, lines: 3 },
        { mod_id: 'a', installed: false, lines: 9 },
        { mod_id: '', installed: true, lines: 4 },
        { mod_id: 'c', lines: 0 },
      ],
      points_at_more: 12,
    }),
    { rows: [{ mod_id: 'a', installed: false, lines: 9 }, { mod_id: 'b', installed: true, lines: 3 }], moreLines: 12 },
  );
});

test('two installed mods each get their own count from points_at', () => {
  const c = card('compat', 30, [], {
    installedNames: { create: 'Create', farmersdelight: "Farmer's Delight" },
    pointsAt: {
      rows: [
        { mod_id: 'create', installed: true, lines: 18 },
        { mod_id: 'farmersdelight', installed: true, lines: 12 },
      ],
      moreLines: 0,
    },
  });
  assert.deepEqual(
    pointRows(c).map((r) => [r.name, r.lines, r.installed]),
    [
      ['Create', 18, true],
      ["Farmer's Delight", 12, true],
    ],
  );
  assert.equal(byModLead(c), 'These recipes need items from mods you have. Tell the COMPAT author.');
  // The same card from an older server: the lines are not split, so neither installed mod gets a count.
  const old = card('compat', 30, [], {
    installedNames: { create: 'Create', farmersdelight: "Farmer's Delight" },
    dataFiles: [
      { kind: 'recipe', file: 'data/compat/recipe/a.json', missing: 'create:a', missingMod: true },
      { kind: 'recipe', file: 'data/compat/recipe/b.json', missing: 'farmersdelight:b', missingMod: true },
    ] as ProblemCard['dataFiles'],
  });
  assert.deepEqual(pointRows(old).map((r) => [r.name, r.lines]), [['Create', 0], ["Farmer's Delight", 0]]);
});

test('past the server cap: all 50 rows are listed and one line holds points_at_more', () => {
  const rows = Array.from({ length: 50 }, (_, i) => ({ mod_id: `m${String(i).padStart(2, '0')}`, installed: false, lines: 100 - i }));
  const c = card('big', 0, [], { pointsAt: { rows, moreLines: 40 } });
  assert.equal(pointRows(c).length, 50);
  assert.deepEqual(moreLine(c), { label: 'More mods past the first 50', lines: 40 });
});

test('status words: not installed is safe, installed means tell the author', () => {
  assert.deepEqual(pointStatus(false), { text: 'Not installed, safe', tone: 'safe' });
  assert.deepEqual(pointStatus(true), { text: 'Installed, tell the author', tone: 'author' });
  assert.equal(pointStatus(null).tone, 'unknown');
});

test('one-mod problem: Unchipped needs items from Chipped, which is installed', () => {
  const un = cardOf('unchipped');
  assert.equal(un.lines, 60);
  for (const c of [un, withoutPointsAt(un)]) {
    assert.deepEqual(pointRows(c).map((r) => [r.name, r.lines, r.installed]), [['Chipped', 60, true]]);
    assert.equal(byModLead(c), 'These recipes need items from mods you have. Tell the Unchipped author.');
  }
});

test("Farmer's Delight: missing_mod false means not installed, true means installed", () => {
  const fd = cardOf('farmersdelight');
  assert.deepEqual(
    missingRows(fd).map((r) => [r.missing, r.mod, r.notInstalled]),
    [
      ['immersiveengineering:hemp_fiber', 'immersiveengineering', true],
      ['immersiveengineering:treated_wood', 'immersiveengineering', true],
      ['create:tomato_paste', 'create', false],
    ],
  );
  assert.deepEqual(
    pointRows(fd).map((r) => [r.name, r.lines, r.installed]),
    [
      ['immersiveengineering', 2, false],
      ['Create', 1, true],
    ],
    'points_at counts the lines per mod',
  );
  assert.deepEqual(
    pointRows(withoutPointsAt(fd)).map((r) => [r.name, r.lines, r.installed]),
    [
      ['immersiveengineering', 0, false],
      ['Create', 0, true],
    ],
    'an older server counts no lines per mod here, so the line cells stay empty',
  );
  assert.match(byModLead(fd), /^Most of these lines come from mods you don't have/);
  for (const st of stepsAfterLead(fd)) assert.ok(!/hemp_fiber/.test(st), `no ids in "${st}"`);
  assert.ok(!/hemp_fiber/.test(byModLead(fd)));
  assert.equal(OTHER_MOD, 'Other mods');
});

// The popup behind a row.

const line = (text: string, file?: string, missing?: string) => ({
  time: '07:43:02',
  level: 'ERROR',
  text,
  ...(file !== undefined ? { file } : {}),
  ...(missing !== undefined ? { missing } : {}),
});

test('popup title and sub line name the two mods, the recipe count and the status', () => {
  const rail = cardOf('railways');
  const rows = pointRows(rail);
  assert.equal(pointLinesTitle(rail, rows[0]!), "Create: Steam 'n' Rails → Oh The Biomes You'll Go");
  assert.equal(pointLinesSub(rows[0]!), 'Not installed, safe');
  assert.equal(pointLinesSub(rows[0]!, 1008), '1,008 recipes in the current log · Not installed, safe');
  const self = rows.find((r) => r.self)!;
  assert.equal(pointLinesTitle(rail, self), "Create: Steam 'n' Rails → Create: Steam 'n' Rails");
  assert.equal(pointLinesSub(self, 48), '48 recipes in the current log · Installed, tell the author');
  assert.equal(pointLinesSub({ installed: true }, 1), '1 recipe in the current log · Installed, tell the author');
  assert.deepEqual(pointLinesQuery(rail, rows[0]!), { mod: 'railways', points_at: 'byg' });
});

test('popup lines: parsed pairs, the truncated note, copy as tab-separated text, and the filter', () => {
  const v = readPointLines(
    {
      mod: 'railways',
      points_at: 'byg',
      total: 2500,
      truncated: true,
      log_missing: false,
      lines: [
        line('a', 'data/railways/recipe/track/byg_maple.json', 'byg:maple_slab'),
        line('b', 'data/railways/recipe/track/byg_pine.json', 'byg:pine_slab'),
      ],
    },
    "Create: Steam 'n' Rails",
  );
  assert.equal(v.parsed, true);
  assert.equal(v.note, 'Showing the first 2 of 2,500.');
  assert.equal(v.unsorted, '');
  assert.equal(
    pointLinesCopy(v.lines),
    'data/railways/recipe/track/byg_maple.json\tbyg:maple_slab\ndata/railways/recipe/track/byg_pine.json\tbyg:pine_slab',
  );
  assert.deepEqual(filterPointLines(v.lines, 'PINE').map((l) => l.missing), ['byg:pine_slab']);
  assert.equal(filterPointLines(v.lines, '  ').length, 2);
});

test('popup lines from an older server: raw text, a note that they are not sorted by mod, raw text copied', () => {
  const v = readPointLines(
    { mod: 'railways', total: 2, truncated: false, log_missing: false, lines: [line('first raw line'), line('second raw line')] },
    "Create: Steam 'n' Rails",
  );
  assert.equal(v.parsed, false);
  assert.equal(v.note, '2 lines.');
  assert.match(v.unsorted, /does not sort the lines by mod/);
  assert.equal(pointLinesCopy(v.lines), 'first raw line\nsecond raw line');
  const gone = readPointLines({ mod: 'x', points_at: 'y', total: 0, truncated: false, log_missing: true, lines: [] }, 'X');
  assert.match(gone.note, /rotated/);
});

test('popup count comes from the server total; a bigger table count is explained as older logs', () => {
  assert.equal(olderLogsNote({ lines: 1008 }, 1008), '');
  assert.equal(olderLogsNote({ lines: 900 }, 1008), '');
  assert.equal(
    olderLogsNote({ lines: 1008 }, 600),
    'The table also counts 408 lines from older logs, which are no longer kept in full.',
  );
  assert.equal(
    olderLogsNote({ lines: 1001 }, 1000),
    'The table also counts 1 line from older logs, which are no longer kept in full.',
  );
});

test('a viewer sees the rows but cannot open them; owner and admin can', () => {
  const rail = cardOf('railways');
  const rows = pointRows(rail);
  assert.ok(rows.length > 0);
  for (const r of rows) {
    assert.equal(canOpenPointRow(rail, r, false), false, `viewer cannot open ${r.name}`);
    assert.equal(canOpenPointRow(rail, r, true), true, `admin can open ${r.name}`);
  }
  // The page passes caps.canWrite, which is owner or admin only.
  assert.equal(modCapabilities({ authenticated: true, role: 'viewer' } as never).canWrite, false);
  assert.equal(modCapabilities({ authenticated: true, role: 'admin' } as never).canWrite, true);
  assert.equal(modCapabilities({ authenticated: true, role: 'owner' } as never).canWrite, true);
  assert.equal(modCapabilities(undefined).canWrite, false);
});

test('an older-server row named only by a display name is not sent as a mod id', () => {
  const c = card('compat', 30, [], {
    reasons: [
      {
        kind: 'extras_missing_mod',
        count: 30,
        with: [
          { name: 'Some Mod', count: 20 },
          { name: 'Real', namespace: 'realmod', count: 10 },
        ],
      },
    ] as unknown as ProblemCard['reasons'],
  });
  const rows = pointRows(c);
  const byName = Object.fromEntries(rows.map((r) => [r.name, r]));
  assert.equal(byName['Some Mod']!.modId, '');
  assert.equal(canOpenPointRow(c, byName['Some Mod']!, true), false);
  assert.equal(byName['Real']!.modId, 'realmod');
  assert.equal(canOpenPointRow(c, byName['Real']!, true), true);
  assert.deepEqual(pointLinesQuery(c, byName['Real']!), { mod: 'compat', points_at: 'realmod' });
  // Every points_at row is a real mod id.
  for (const r of pointRows(cardOf('railways'))) assert.match(r.modId, /^[a-z0-9_.-]+$/);
});

test('one mod with two log rows: points_at lines add up per mod id, installed if either says so', () => {
  const merged = pointsAtByMod([
    {
      mod_id: 'compat',
      top_category: 'recipe_missing_item',
      points_at: [
        { mod_id: 'quark', installed: false, lines: 10 },
        { mod_id: 'create', installed: false, lines: 2 },
      ],
      points_at_more: 5,
    },
    {
      mod_id: 'compat',
      top_category: 'loot_parse',
      points_at: [
        { mod_id: 'create', installed: true, lines: 20 },
        { mod_id: 'byg', installed: false, lines: 3 },
      ],
      points_at_more: 1,
    },
    // The same row again (report and cache): counted once.
    {
      mod_id: 'compat',
      top_category: 'loot_parse',
      points_at: [
        { mod_id: 'create', installed: true, lines: 20 },
        { mod_id: 'byg', installed: false, lines: 3 },
      ],
      points_at_more: 1,
    },
    { mod_id: 'other', top_category: 'x', points_at: [{ mod_id: 'a', installed: false, lines: 1 }] },
  ]);
  assert.deepEqual(merged.get('compat'), {
    rows: [
      { mod_id: 'create', installed: true, lines: 22 },
      { mod_id: 'quark', installed: false, lines: 10 },
      { mod_id: 'byg', installed: false, lines: 3 },
    ],
    moreLines: 6,
  });
  assert.equal(merged.get('other')!.rows.length, 1);
  // Past the cap after merging: the cut rows go into the extra lines.
  const many = (from: number) => ({
    rows: Array.from({ length: 30 }, (_, i) => ({ mod_id: `m${from + i}`, installed: false, lines: 1 })),
    moreLines: 0,
  });
  const big = mergePointsAt(many(0), many(100));
  assert.equal(big.rows.length, 50);
  assert.equal(big.moreLines, 10);
});

test('the board merges points_at from a second log row of the same mod', () => {
  const copy = structuredClone(ops) as WireOpsCache;
  const entries = copy.mod_log_errors!.entries;
  const rail = entries.find((e) => e.mod_id === 'railways' && e.top_category === 'recipe_missing_item')!;
  entries.push({
    ...rail,
    top_category: 'loot_parse',
    points_at: [
      { mod_id: 'byg', installed: false, lines: 12 },
      { mod_id: 'sophisticatedbackpacks', installed: true, lines: 7 },
    ],
  });
  const ws = buildModsWorkspace({ ops: copy });
  const c = ws.problemsBoard.groups.flatMap((g) => g.rows).find((r) => r.detail.modId === 'railways')!.detail;
  const byg = c.pointsAt!.rows.find((r) => r.mod_id === 'byg')!;
  assert.equal(byg.lines, 1020);
  assert.ok(c.pointsAt!.rows.some((r) => r.mod_id === 'sophisticatedbackpacks' && r.installed));
});
