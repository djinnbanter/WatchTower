import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import type { SparkFinding, SparkSource } from './model.ts';
import {
  COMPARE_OTHER_CAP,
  WORLD_BUSY_CHUNK_CAP,
  compareDeltaTone,
  findingListEntries,
  hotspotTypeSharePct,
  isAttentionSeverity,
  isInternalEvidencePath,
  mergeCompareConfigColumns,
  modOwnPctPairs,
  modOwnPctSeries,
  rankSourcesForDesk,
  shortProfileLabel,
  sourceIdFromFinding,
  toggleCompareOther,
} from './desk-spark-jobs.ts';

function finding(overrides: Partial<SparkFinding>): SparkFinding {
  return {
    id: 'x',
    title: 't',
    detail: 'd',
    severity: 'info',
    confidence: 'contextual',
    evidence: [],
    caveats: [],
    ...overrides,
  };
}

function source(overrides: Partial<SparkSource>): SparkSource {
  return {
    id: 'mod',
    label: 'Mod',
    ownPct: 1,
    involvementPct: 2,
    methodCount: 3,
    topLabel: 'tick',
    ...overrides,
  };
}

describe('desk-spark-jobs', () => {
  it('treats warn as attention and info as also-noted', () => {
    assert.equal(isAttentionSeverity('warn'), true);
    assert.equal(isAttentionSeverity('info'), false);
    const entries = findingListEntries([
      finding({ id: 'a', severity: 'info', title: 'Note' }),
      finding({ id: 'b', severity: 'warn', title: 'Hot' }),
    ]);
    assert.deepEqual(
      entries.map((e) => e.kind === 'group' ? e.label : e.id),
      ['Start here', 'b', 'Also noted', 'a'],
    );
  });

  it('parses spark.source.<id> and hides schema evidence paths', () => {
    assert.equal(sourceIdFromFinding('spark.source.create.tick'), 'create');
    assert.equal(sourceIdFromFinding('spark.entity.overworld'), '');
    assert.equal(isInternalEvidencePath('source_rollups.own_pct'), true);
    assert.equal(isInternalEvidencePath('Create mechanical crafter'), false);
  });

  it('returns type share only when top_count and total_entities are finite > 0', () => {
    assert.equal(hotspotTypeSharePct({ top_count: 8, total_entities: 20 }), 40);
    assert.equal(hotspotTypeSharePct({ top_count: 8 }), null);
    assert.equal(hotspotTypeSharePct({ total_entities: 20 }), null);
    assert.equal(hotspotTypeSharePct({ top_count: 0, total_entities: 20 }), null);
  });

  it('ranks sources by metric and caps at 15', () => {
    const rows = Array.from({ length: 20 }, (_, i) =>
      source({ id: `m${i}`, label: `M${i}`, ownPct: i, involvementPct: 20 - i }),
    );
    const own = rankSourcesForDesk(rows, 'own');
    assert.equal(own.length, 15);
    assert.equal(own[0].id, 'm19');
    assert.equal(own[0].value, 19);
    assert.equal(own[0].altLabel, 'on stack');
    const invol = rankSourcesForDesk(rows, 'involvement');
    assert.equal(invol[0].id, 'm0');
    assert.equal(invol[0].altLabel, 'own code');
  });

  it('shortens stamped profile filenames and keeps the busy-chunk cap at 36', () => {
    assert.equal(WORLD_BUSY_CHUNK_CAP, 36);
    assert.match(shortProfileLabel('homestead-prod_profile-2026-07-13_12.59.52.sparkprofile'), /12\.59\.52/);
    assert.equal(shortProfileLabel('short.sparkprofile'), 'short');
  });

  it('pairs current source own% to the other profile, defaulting missing to 0, cap 8', () => {
    const current = Array.from({ length: 10 }, (_, i) =>
      source({ id: `m${i}`, label: `M${i}`, ownPct: i + 1 }),
    );
    const other = [source({ id: 'm0', ownPct: 50 })];
    const pairs = modOwnPctPairs(current, other);
    assert.equal(pairs.length, 8);
    assert.equal(pairs[0].current, 1);
    assert.equal(pairs[0].other, 50);
    assert.equal(pairs[1].other, 0);
  });

  it('toggleCompareOther adds up to COMPARE_OTHER_CAP then ignores extras', () => {
    let selected: string[] = [];
    selected = toggleCompareOther(selected, 'a');
    selected = toggleCompareOther(selected, 'b');
    selected = toggleCompareOther(selected, 'c');
    selected = toggleCompareOther(selected, 'd');
    assert.deepEqual(selected, ['a', 'b', 'c']);
    assert.equal(COMPARE_OTHER_CAP, 3);
    selected = toggleCompareOther(selected, 'b');
    assert.deepEqual(selected, ['a', 'c']);
  });

  it('modOwnPctSeries is current plus N others, missing → 0, cap 8', () => {
    const current = Array.from({ length: 10 }, (_, i) =>
      source({ id: `m${i}`, label: `M${i}`, ownPct: i + 1 }),
    );
    const otherA = [source({ id: 'm0', ownPct: 50 })];
    const otherB = [source({ id: 'm0', ownPct: 7 })];
    const rows = modOwnPctSeries(current, [otherA, otherB]);
    assert.equal(rows.length, 8);
    assert.deepEqual(rows[0].values, [1, 50, 7]);
    assert.deepEqual(rows[1].values, [2, 0, 0]);
  });

  it('compareDeltaTone uses lowerBetter like DeskCompare', () => {
    assert.equal(compareDeltaTone(40, 50, true), 'better');
    assert.equal(compareDeltaTone(19, 20, false), 'worse');
    assert.equal(compareDeltaTone(5, 5, true), 'same');
  });

  it('mergeCompareConfigColumns unions keys with Current = target', () => {
    const rows = mergeCompareConfigColumns([
      [{ key: 'view-distance', baseline: '8', target: '10' }],
      [{ key: 'view-distance', baseline: '12', target: '10' }, { key: 'simulation-distance', baseline: '6', target: '10' }],
    ]);
    const view = rows.find((row) => row.key === 'view-distance');
    const sim = rows.find((row) => row.key === 'simulation-distance');
    assert.equal(view?.current, '10');
    assert.deepEqual(view?.others, ['8', '12']);
    assert.equal(sim?.current, '10');
    assert.deepEqual(sim?.others, ['—', '6']);
  });
});
