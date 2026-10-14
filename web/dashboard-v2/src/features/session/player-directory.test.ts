import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  dailyPlayerAverages,
  extractWindowStats,
  normalizePlayers,
  samplePoints,
} from './player-directory';

describe('normalizePlayers', () => {
  it('returns empty for empty or missing directory', () => {
    assert.deepEqual(normalizePlayers({}), []);
    assert.deepEqual(normalizePlayers(null), []);
  });

  it('reads a players array and omits missing ping', () => {
    const rows = normalizePlayers({
      players: [{ name: 'Steve', uuid: 'abc', online: true }],
    });
    assert.equal(rows.length, 1);
    assert.equal(rows[0].name, 'Steve');
    assert.equal(rows[0].uuid, 'abc');
    assert.equal(rows[0].online, true);
    assert.equal(rows[0].ping, null);
    assert.equal(rows[0].playtime_seconds, null);
  });

  it('strips online: uuid prefix', () => {
    const rows = normalizePlayers({
      players: [{ name: 'Alex', uuid: 'online:Alex', online: true, ping: 12 }],
    });
    assert.equal(rows[0].uuid, '');
    assert.equal(rows[0].ping, 12);
  });

  it('skips window_stats keys on a name→info map', () => {
    const rows = normalizePlayers({
      Steve: { uuid: 'u1', online: false, ping: 20 },
      window_stats: { peak_concurrent: 3 },
      online_count: 1,
    });
    assert.equal(rows.length, 1);
    assert.equal(rows[0].name, 'Steve');
  });
});

describe('extractWindowStats', () => {
  it('returns nulls when window_stats is missing', () => {
    const ws = extractWindowStats({});
    assert.equal(ws.peak_concurrent, null);
    assert.deepEqual(ws.sessions, []);
  });
});

describe('samplePoints / dailyPlayerAverages', () => {
  it('returns empty averages when there are no points', () => {
    assert.deepEqual(samplePoints({}, 'players'), []);
    assert.deepEqual(dailyPlayerAverages([], 14), []);
  });
});
