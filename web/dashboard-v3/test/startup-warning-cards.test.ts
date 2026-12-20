import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireOpsCache } from '../src/api/wire.gen';
import { buildStartupView } from '../src/pages/startup/view';
import { filterModLines, modLinesCopy, modLinesEmpty, modLinesSub, stripLinePrefix } from '../src/pages/startup/modLines';
import { buildWarningCards, showSeeAll, topLineFor } from '../src/pages/startup/warningCards';

const mockOps = JSON.parse(readFileSync(new URL('../mock/routes/ops-cache.json', import.meta.url), 'utf8')) as WireOpsCache;
const profile = mockOps.startup_profile!;
const samples = (profile.warnings ?? []).map((w) => w.sample ?? '').filter(Boolean);

const cardsFor = (p = profile, modLog = mockOps.mod_log_errors, events = p.warning_event_count ?? 0) =>
  buildWarningCards({ profile: p, modLog, events, samples });

test('top line: totals from the server, buckets from the verdicts', () => {
  const c = cardsFor();
  assert.equal(c.mode, 'mods');
  assert.equal(
    c.topLine,
    '289 warnings from 12 mods: 2 need a look, 4 are safe to ignore.',
  );
});

test('top line wording for each shape', () => {
  const none = { needs: 0, look: 0, unchecked: 0, safe: 0 };
  assert.equal(topLineFor(289, 12, { ...none, needs: 1, safe: 11 }), '289 warnings from 12 mods: 1 needs a look, 11 are safe to ignore.');
  assert.equal(topLineFor(5, 2, { ...none, safe: 2 }), '5 warnings from 2 mods: 2 are safe to ignore.');
  assert.equal(topLineFor(1, 1, { ...none, safe: 1 }), '1 warning from 1 mod: 1 is safe to ignore.');
  assert.equal(topLineFor(7, 3, { ...none, look: 1, safe: 2 }), '7 warnings from 3 mods: 2 are safe to ignore.');
  assert.equal(topLineFor(0, 0, none), 'No warnings were logged during this start.');
});

test('cards join warning_mods to the explainer verdict on mod_id', () => {
  const c = cardsFor();
  assert.deepEqual(c.needs.map((x) => x.modId).sort(), ['create', 'powergrid']);
  assert.deepEqual(c.unchecked.map((x) => x.modId), ['supplementaries']);
  assert.deepEqual(c.safe.map((x) => x.modId), ['create_connected', 'createcasing', 'create_enchantment_industry', 'client_noise']);

  // Its 144 broken recipes make Steam 'n' Rails worth a look (beta.5 Problems mock).
  const rail = c.look.find((x) => x.modId === 'railways')!;
  assert.equal(rail.name, "Create: Steam 'n' Rails");
  assert.equal(rail.count, 246);
  assert.equal(rail.countText, '246 warnings');
  assert.equal(rail.kindText, '246 loot tables');
  assert.equal(rail.verdictLabel, 'Tell the mod author');
  assert.match(rail.reason, /144 recipes or loot tables in Create: Steam 'n' Rails/);
  assert.ok(rail.techLines.length > 0, 'sample lines that name the mod sit under Technical details');
  assert.ok(rail.techLines.some((l) => /railways:/i.test(l)));

  const missing = c.unchecked[0]!;
  assert.equal(missing.verdictLabel, 'Not checked yet');
  assert.equal(missing.name, 'supplementaries');
  assert.equal(missing.tone, 'neutral');
  assert.equal(c.safeTitle, 'Safe to ignore, 4 mods');
});

test('mods the server counted but did not list count as not checked, and mixed kinds read plainly', () => {
  const p = { ...profile, warning_mod_count: 14 };
  const c = cardsFor(p);
  assert.equal(c.topLine, '289 warnings from 14 mods: 2 need a look, 4 are safe to ignore.');
  const things = c.look.find((x) => x.modId === 'create_things_and_misc')!;
  assert.equal(things.kindText, '6 recipes');
  assert.equal(c.safe.find((x) => x.modId === 'client_noise')!.name, 'Client-only code');
});

test('fallback: a server without warning_mods keeps the sample list and says so', () => {
  const { warning_mods: _a, warning_mod_count: _b, ...rest } = profile;
  const c = cardsFor(rest as typeof profile);
  assert.equal(c.mode, 'samples');
  assert.equal(
    c.topLine,
    '289 warnings logged. This server did not send totals per mod, so only the first 24 lines are listed.',
  );
  assert.deepEqual([c.needs, c.look, c.unchecked, c.safe], [[], [], [], []]);

  const view = buildStartupView({ ops: { ...mockOps, startup_profile: rest as typeof profile } }, 'UTC');
  assert.equal(view.warnings.modCount, null);
  assert.equal(view.warnings.rows.length, 24);
  assert.match(view.subline, /289 warnings logged across 2 kinds, and no mod failed/);

  const small = buildWarningCards({ profile: { ...rest, warning_event_count: 3 } as typeof profile, modLog: undefined, events: 3, samples: samples.slice(0, 3) });
  assert.equal(small.topLine, '3 warnings logged.');
});

test('with the explainer missing entirely every mod is "not checked yet", never invented', () => {
  const c = buildWarningCards({ profile, modLog: undefined, events: 289, samples });
  assert.equal(c.unchecked.length, 12);
  assert.equal(c.topLine, '289 warnings from 12 mods: the details are below.');
});

test('the view carries the cards and the sample note', () => {
  const view = buildStartupView({ ops: mockOps }, 'UTC');
  assert.equal(view.warnings.modCount, 12);
  assert.equal(view.warnings.cards.mode, 'mods');
  assert.equal(view.warnings.cards.sampleNote, 'The first 24 of 289 lines, in log order. One noisy mod can fill them all.');
});

test('history bars: one quiet fill, only the picked part is lit', () => {
  const view = buildStartupView({ ops: mockOps, selectedPhaseId: 'construct' }, 'UTC');
  for (const col of view.historyChart.columns) {
    assert.deepEqual(col.parts.filter((p) => p.picked).map((p) => p.id), ['construct']);
    assert.ok(col.parts.every((p) => !('pattern' in p)));
  }
  assert.deepEqual(view.historyChart.series.filter((s) => s.picked).map((s) => s.key), ['construct']);
  assert.ok(view.historyChart.series.every((s) => !('pattern' in s)));
});

test('a card with more warnings than lines says how many it shows', () => {
  const c = cardsFor();
  const all = [...c.needs, ...c.look, ...c.unchecked, ...c.safe];
  const things = all.find((x) => x.modId === 'create_things_and_misc')!;
  assert.equal(things.count, 6);
  assert.equal(things.techLines.length, 3);
  assert.equal(things.moreLines, 3);
  assert.equal(things.moreLabel, 'The first 3 of 6 lines');
});

test('a card whose lines are all shown has no label and no See all button', () => {
  const c = cardsFor();
  const all = [...c.needs, ...c.look, ...c.unchecked, ...c.safe];
  const full = all.find((x) => x.count === x.techLines.length);
  if (full) {
    assert.equal(full.moreLines, 0);
    assert.equal(full.moreLabel, null);
    assert.equal(showSeeAll(full, 'owner'), false);
  }
  assert.equal(showSeeAll({ moreLines: 0 }, 'admin'), false);
});

test('See all shows for owner and admin only', () => {
  assert.equal(showSeeAll({ moreLines: 3 }, 'owner'), true);
  assert.equal(showSeeAll({ moreLines: 3 }, 'admin'), true);
  assert.equal(showSeeAll({ moreLines: 3 }, 'viewer'), false);
  assert.equal(showSeeAll({ moreLines: 3 }, undefined), false);
});

test('the lines dialog subtitle and empty note', () => {
  const lines = Array.from({ length: 2000 }, () => ({ time: '', level: 'WARN', text: 'x' }));
  assert.equal(modLinesEmpty({ total: 0, log_missing: true }), "This start's log has been rotated, so the lines are gone.");
  assert.equal(modLinesSub({ total: 0, truncated: false, log_missing: true, lines: [] }), '');
  assert.equal(modLinesSub({ total: 2500, truncated: true, log_missing: false, lines }), '2,500 lines from this start · Showing the first 2,000 of 2,500');
  assert.equal(modLinesSub({ total: 6, truncated: false, log_missing: false, lines: lines.slice(0, 6) }), '6 lines from this start');
  assert.equal(modLinesSub({ total: 1, truncated: false, log_missing: false, lines: lines.slice(0, 1) }), '1 line from this start');
  assert.equal(modLinesEmpty({ total: 0, log_missing: false }), 'No lines found in this start.');
});

test('the line text drops the thread, level and logger prefix; copy keeps the raw line', () => {
  const raw = '[Worker-Main-3/ERROR] [net.minecraft.world.item.crafting.RecipeManager/]: Parsing error loading loot table railways:blocks/track_1';
  assert.equal(stripLinePrefix(raw), 'Parsing error loading loot table railways:blocks/track_1');
  assert.equal(stripLinePrefix('[12:03:04] [Server thread/WARN] [Create/]: Missing item'), 'Missing item');
  assert.equal(stripLinePrefix('[Server thread/WARN]: no logger'), 'no logger');
  assert.equal(stripLinePrefix('Plain line with no prefix'), 'Plain line with no prefix');
  assert.equal(stripLinePrefix('[Worker-Main-3/ERROR] '), '[Worker-Main-3/ERROR] ');
  const rows = [{ time: '07:43:05', level: 'ERROR', text: raw }, { time: '07:43:06', level: 'WARN', text: 'other thing' }];
  assert.equal(modLinesCopy(rows), raw + '\nother thing');
  assert.deepEqual(filterModLines(rows, 'TRACK_1'), [rows[0]]);
  assert.equal(filterModLines(rows, '  ').length, 2);
});
