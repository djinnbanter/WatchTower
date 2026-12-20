import assert from 'node:assert/strict';
import { test } from 'node:test';
import { playersAxisMax, playersTicks, shapeTickPlayersRows, tooltipLines } from '../src/pages/live/tickPlayers';

test('missing readings become null so the line breaks', () => {
  const out = shapeTickPlayersRows([{ t: '10:00', mspt: 20, players: 2 }, { t: '10:05', players: 3 }, { t: '10:10', mspt: Number.NaN }]);
  assert.deepEqual(out.map((r) => r.mspt), [20, null, null]);
  assert.deepEqual(out.map((r) => r.players), [2, 3, null]);
});

test('players axis is whole numbers and never below 1', () => {
  assert.equal(playersAxisMax(0), 1);
  assert.equal(playersAxisMax(6.2), 7);
  assert.deepEqual(playersTicks(1), [0, 1]);
  assert.deepEqual(playersTicks(8), [0, 2, 4, 6, 8]);
  assert.ok(playersTicks(30).every(Number.isInteger));
  assert.equal(playersTicks(30).at(-1), 30);
});

test('tooltip text', () => {
  const base = { ms: 0, msptMax: null, msptBand: null };
  assert.deepEqual(tooltipLines({ ...base, t: '10:00', mspt: 23.456, players: 3 }), { time: '10:00', tick: '23.5 ms', players: '3', peak: null });
  assert.deepEqual(tooltipLines({ ...base, t: 'x', mspt: null, players: null }), { time: 'x', tick: 'Not reported', players: 'Not reported', peak: null });
  const banded = shapeTickPlayersRows([{ t: '10:00', ms: 5, mspt: 20, mspt_max: 44, players: 1 }])[0]!;
  assert.deepEqual(banded.msptBand, [20, 44]);
  assert.equal(tooltipLines(banded).peak, '44.0 ms');
});
