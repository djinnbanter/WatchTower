import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  mapBusyQuiet,
  mapDailySeries,
  mapHourOfWeekToGrid,
  mapIncidents,
  mapModDiff,
  mapPlayerBins,
  mapStorageTreeInputs,
  mapSummary,
  mapTakeaways,
  mapWorldPressure,
} from './insights-map.ts';

describe('mapSummary', () => {
  it('reads summary_extended without merging fixture defaults', () => {
    const mapped = mapSummary(
      {
        summary_extended: {
          tps_avg: 19.14,
          mspt_p95: 42,
          low_tps_minutes: 99,
          players_peak: 8,
          sample_minutes: 10080,
          sticky_episode_count: 1,
          outlier_count: 1,
        },
        related_events: [{ id: 'a' }, { id: 'b' }],
      },
      '7d',
    );
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.summary.tpsAvg, 19.14);
    assert.equal(mapped.summary.msptP95, 42);
    assert.equal(mapped.summary.lowTpsMin, 99);
    assert.equal(mapped.summary.playersPeak, 8);
    assert.equal(mapped.summary.sampleMinutes, 10080);
    assert.equal(mapped.summary.relatedCount, 2);
    assert.equal(mapped.window, '7d');
  });

  it('falls back to summary when summary_extended is missing', () => {
    const mapped = mapSummary({ summary: { tps_avg: 18.2, mspt_p95: 55 } }, '30d');
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.summary.tpsAvg, 18.2);
    assert.equal(mapped.summary.msptP95, 55);
    assert.equal(mapped.summary.playersPeak, undefined);
    assert.equal(mapped.window, '30d');
  });

  it('returns ok false when both summary objects are missing', () => {
    assert.deepEqual(mapSummary({}, '7d'), { ok: false });
    assert.deepEqual(mapSummary(null, '7d'), { ok: false });
  });
});

describe('mapDailySeries', () => {
  it('omits tps when tps_avg is missing (never 20)', () => {
    const mapped = mapDailySeries({
      daily_series: [{ date: '2026-08-20', mspt_avg: 12.4 }],
    });
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.rows.length, 1);
    assert.equal(mapped.rows[0]?.tps, undefined);
    assert.equal(mapped.rows[0]?.mspt, 12.4);
    assert.equal(mapped.rows[0]?.lowTps, undefined);
    assert.equal(mapped.rows[0]?.playersPeak, undefined);
    assert.notEqual(mapped.rows[0]?.tps, 20);
  });

  it('returns ok false when daily_series is missing or empty', () => {
    assert.deepEqual(mapDailySeries({}), { ok: false });
    assert.deepEqual(mapDailySeries({ daily_series: [] }), { ok: false });
  });
});

describe('mapTakeaways', () => {
  it('maps insights titles and does not invent fixture takeaways', () => {
    const rows = mapTakeaways({
      insights: [{ id: 'a', title: 'Tick lag', detail: 'p95 high', severity: 'warning', tab: 'overview' }],
    });
    assert.equal(rows.length, 1);
    assert.equal(rows[0]?.title, 'Tick lag');
    assert.equal(rows[0]?.severity, 'warn');
  });

  it('returns empty list when insights is missing', () => {
    assert.deepEqual(mapTakeaways({}), []);
    assert.deepEqual(mapTakeaways(null), []);
  });
});

describe('mapHourOfWeekToGrid', () => {
  it('keeps a known UTC cell and leaves holes unpainted (not 0 / 20)', () => {
    const mapped = mapHourOfWeekToGrid(
      [
        {
          dow: 1,
          hour_utc: 14,
          avg_mspt: 42,
          avg_tps: 18.5,
          avg_players: 6,
          sample_minutes: 10,
        },
      ],
      'UTC',
      new Date('2026-08-27T12:00:00Z'),
    );
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.mspt[1]?.[14], 42);
    assert.equal(mapped.tps[1]?.[14], 18.5);
    assert.equal(mapped.players[1]?.[14], 6);
    assert.equal(mapped.mspt[1]?.[15], null);
    assert.equal(mapped.tps[1]?.[15], null);
    assert.notEqual(mapped.mspt[1]?.[15], 0);
    assert.notEqual(mapped.tps[1]?.[15], 20);
  });

  it('returns ok false for missing or empty hour_of_week and does not throw', () => {
    assert.deepEqual(mapHourOfWeekToGrid(undefined, 'UTC'), { ok: false });
    assert.deepEqual(mapHourOfWeekToGrid([], 'UTC'), { ok: false });
  });
});

describe('mapBusyQuiet', () => {
  it('localizes busy hours in UTC without inventing 14.2 players', () => {
    const mapped = mapBusyQuiet(
      {
        busy_hours: [{ hour_utc: 20, dow: 0, avg_players: 7.7, avg_mspt: 24.9, label: '20:00–21:00 UTC' }],
        quiet_hours: [],
      },
      'UTC',
      new Date('2026-08-27T12:00:00Z'),
    );
    assert.equal(mapped.busy.length, 1);
    assert.equal(mapped.busy[0]?.avgPlayers, 7.7);
    assert.equal(mapped.quiet.length, 0);
  });

  it('returns empty lists when busy_quiet is missing', () => {
    const mapped = mapBusyQuiet(undefined, 'UTC');
    assert.deepEqual(mapped.busy, []);
    assert.deepEqual(mapped.quiet, []);
  });
});

describe('mapPlayerBins', () => {
  it('keeps band minutes without defaulting tps to 20', () => {
    const mapped = mapPlayerBins({
      player_bins: [{ players_band: '1-2', minutes: 280, mspt_avg: 14.2 }],
    });
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.bins[0]?.band, '1-2');
    assert.equal(mapped.bins[0]?.minutes, 280);
    assert.equal(mapped.bins[0]?.avgTps, undefined);
  });

  it('returns ok false when player_bins is missing or empty', () => {
    assert.deepEqual(mapPlayerBins({}), { ok: false });
    assert.deepEqual(mapPlayerBins({ player_bins: [] }), { ok: false });
  });
});

describe('mapIncidents', () => {
  it('returns all-empty when dashboard incident arrays are missing', () => {
    const mapped = mapIncidents({});
    assert.deepEqual(mapped.sticky, []);
    assert.deepEqual(mapped.outliers, []);
    assert.deepEqual(mapped.correlations, []);
    assert.deepEqual(mapped.related, []);
    assert.equal(mapped.empty, true);
  });

  it('passes through sticky_lag rows', () => {
    const mapped = mapIncidents({
      sticky_lag: [{ narrative: 'lag', duration_min: 12, peak_mspt: 80 }],
    });
    assert.equal(mapped.empty, false);
    assert.equal(mapped.sticky.length, 1);
    assert.equal(mapped.sticky[0]?.narrative, 'lag');
  });
});

describe('mapModDiff', () => {
  it('combines added/removed/changed and returns empty when none', () => {
    const rows = mapModDiff({
      mods_inventory: {
        diff: {
          added: [{ mod_id: 'jei', display_name: 'JEI', version: '19.21.0' }],
          removed: [],
          changed: [{ mod_id: 'create', display_name: 'Create', version: '6.0.0', prev_version: '5.1.0' }],
        },
      },
    });
    assert.equal(rows.length, 2);
    assert.equal(rows[0]?.kind, 'added');
    assert.equal(rows[1]?.kind, 'updated');
    assert.deepEqual(mapModDiff({}), []);
  });
});

describe('mapWorldPressure', () => {
  it('maps dimensions and compare when present', () => {
    const mapped = mapWorldPressure(
      {
        world_pressure: {
          learning: false,
          census_at: '2026-08-27T14:54:09.835Z',
          dimensions: [{ id: 'minecraft:overworld', label: 'Overworld', entities: 5100, loaded_chunks: 312 }],
          classifiers: [{ kind: 'item_storm', dimension: 'minecraft:overworld', headline: 'Item storm' }],
        },
      },
      { world_pressure_compare: { quiet: { entities_p95: 1800, sample_minutes: 10 }, busy: { entities_p95: 4000 }, peak: { entities_max: 5100 } } },
    );
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.world.pollInterval, undefined);
    assert.equal(mapped.world.dimensions[0]?.entities, 5100);
    assert.equal(mapped.world.compare?.ready, true);
    assert.equal(mapped.world.classifiers[0]?.kind, 'item_storm');
    assert.equal(mapped.world.chunkWrite.length, 0);
  });

  it('copies poll_interval only when the payload has it', () => {
    const mapped = mapWorldPressure(
      { world_pressure: { poll_interval: '15s', dimensions: [{ id: 'x' }] } },
      {},
    );
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.world.pollInterval, '15s');
  });

  it('returns ok false when world_pressure is missing', () => {
    assert.deepEqual(mapWorldPressure({}, {}), { ok: false });
  });
});

describe('mapStorageTreeInputs', () => {
  it('reads world_gb from facts.optional.storage not 71.4', () => {
    const mapped = mapStorageTreeInputs(
      { latest: { world_gb: 40.1, by_dimension: [{ id: 'overworld', label: 'Overworld', gb: 30 }] } },
      { optional: { storage: { world_gb: 51.0, mods_gb: 1.8, logs_gb: 0.2, total_gb: 60, by_logs: [], by_other: [] } } },
      {},
    );
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.equal(mapped.input.worldGb, 51);
    assert.equal(mapped.input.modsGb, 1.8);
    assert.notEqual(mapped.input.totalGb, 71.4);
  });

  it('returns ok false when there is nothing to map', () => {
    assert.deepEqual(mapStorageTreeInputs({}, {}, {}), { ok: false });
  });
});
