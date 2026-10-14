import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { pullInPositions } from './pull-in.ts';

const home = new Map([
  ['sel', { x: 0, y: 0 }],
  ['same', { x: 50, y: 0 }],
  ['far1', { x: 1000, y: 0 }],
  ['far2', { x: 0, y: 1000 }],
]);
const groups = new Map([
  ['sel', 'family:a'],
  ['same', 'family:a'],
  ['far1', 'family:b'],
  ['far2', 'pairs'],
]);
const base = { homeById: home, groupIdById: groups, selectedId: 'sel', baseRadius: 156, ringGap: 72 };

describe('pullInPositions', () => {
  it('moves neighbours from other neighbourhoods onto a ring around the selection', () => {
    const out = pullInPositions({ ...base, neighborIds: ['sel', 'same', 'far1', 'far2'], selectedIsLibrary: false });
    assert.deepEqual([...out.keys()].sort(), ['far1', 'far2']);
    for (const p of out.values()) assert.ok(Math.abs(Math.hypot(p.x, p.y) - 156) < 1e-6);
  });

  it('never pulls for a library and ignores mods without a tile', () => {
    assert.equal(pullInPositions({ ...base, neighborIds: ['far1'], selectedIsLibrary: true }).size, 0);
    assert.equal(pullInPositions({ ...base, neighborIds: ['ghost'], selectedIsLibrary: false }).size, 0);
  });

  it('starts a second ring after six', () => {
    const many = new Map(home);
    const g = new Map(groups);
    const ids: string[] = [];
    for (let i = 0; i < 8; i++) {
      many.set(`n${i}`, { x: 5000 + i, y: 0 });
      g.set(`n${i}`, 'family:z');
      ids.push(`n${i}`);
    }
    const out = pullInPositions({ ...base, homeById: many, groupIdById: g, neighborIds: ids, selectedIsLibrary: false });
    const radii = [...out.values()].map((p) => Math.round(Math.hypot(p.x, p.y)));
    assert.equal(radii.filter((r) => r === 156).length, 6);
    assert.equal(radii.filter((r) => r === 228).length, 2);
  });
});
