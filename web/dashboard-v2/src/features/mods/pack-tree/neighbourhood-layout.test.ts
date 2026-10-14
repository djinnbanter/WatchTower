import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { buildPackGraph, visibleGraph } from './graph.ts';
import { edgePath, layoutPackMap } from './neighbourhood-layout.ts';
import { classifyPack } from './roles.ts';
import type { PackGraph } from './types.ts';

function pack(spec: Record<string, string[]>): PackGraph {
  const ids = new Set<string>();
  for (const [id, deps] of Object.entries(spec)) {
    ids.add(id);
    for (const d of deps) ids.add(d);
  }
  const nodes = [...ids].sort().map((id) => ({ id, display_name: id, disabled: false, ghost: false }));
  const edges = Object.entries(spec).flatMap(([from, deps]) => deps.map((to) => ({ from, to, mandatory: true })));
  return { nodes, edges };
}

function bigPack(): PackGraph {
  const spec: Record<string, string[]> = {};
  for (let l = 0; l < 10; l++) spec[`lib${l}`] = [];
  for (let h = 0; h < 5; h++) spec[`head${h}`] = [`lib${h}`];
  for (let i = 0; i < 300; i++) spec[`addon${i}`] = [`head${i % 5}`, `lib${i % 10}`];
  for (let i = 0; i < 60; i++) spec[`user${i}`] = [`lib${i % 10}`];
  for (let i = 0; i < 125; i++) spec[`solo${i}`] = [];
  return pack(spec);
}

const FIXTURE = new URL('../../../../../../samples/fixtures/mod-tree/create-plus-mods.json', import.meta.url);
const rows = JSON.parse(readFileSync(FIXTURE, 'utf8')) as Record<string, unknown>[];
const createPlus = visibleGraph(buildPackGraph(rows), { hideLoader: true, includeOptional: false });

describe('layoutPackMap', () => {
  const c = classifyPack(createPlus);
  const layout = layoutPackMap(c);

  it('draws every grouped mod exactly once', () => {
    const ids = layout.tiles.map((t) => t.id);
    assert.equal(new Set(ids).size, ids.length);
    assert.equal(ids.length, c.groups.reduce((s, g) => s + g.memberIds.length, 0));
  });

  it('has no overlapping tiles', () => {
    const t = layout.tiles;
    for (let i = 0; i < t.length; i++) {
      for (let j = i + 1; j < t.length; j++) {
        const a = t[i]!;
        const b = t[j]!;
        const overlap = Math.abs(a.x - b.x) < (a.w + b.w) / 2 && Math.abs(a.y - b.y) < (a.h + b.h) / 2;
        assert.ok(!overlap, `${a.id} overlaps ${b.id}`);
      }
    }
  });

  it('keeps neighbourhood circles apart', () => {
    const g = layout.groups;
    for (let i = 0; i < g.length; i++) {
      for (let j = i + 1; j < g.length; j++) {
        assert.ok(Math.hypot(g[i]!.cx - g[j]!.cx, g[i]!.cy - g[j]!.cy) >= g[i]!.r + g[j]!.r, `${g[i]!.id} vs ${g[j]!.id}`);
      }
    }
  });

  it('keeps everything finite and inside the map', () => {
    for (const t of layout.tiles) {
      assert.ok(Number.isFinite(t.x) && Number.isFinite(t.y), t.id);
      assert.ok(t.x - t.w / 2 >= 0 && t.y - t.h / 2 >= 0, t.id);
      assert.ok(t.x + t.w / 2 <= layout.width && t.y + t.h / 2 <= layout.height, t.id);
    }
  });

  it('is deterministic', () => {
    assert.deepEqual(layoutPackMap(classifyPack(createPlus)), layout);
  });

  it('puts the biggest family head first', () => {
    assert.equal(layout.groups[0]!.id, 'family:create');
    assert.ok(layout.tiles.find((t) => t.id === 'create')!.head);
  });

  it('lays out a 500-mod pack quickly without overlaps', () => {
    const t0 = performance.now();
    const big = layoutPackMap(classifyPack(bigPack()));
    assert.ok(performance.now() - t0 < 200);
    const g = big.groups;
    for (let i = 0; i < g.length; i++) {
      for (let j = i + 1; j < g.length; j++) {
        assert.ok(Math.hypot(g[i]!.cx - g[j]!.cx, g[i]!.cy - g[j]!.cy) >= g[i]!.r + g[j]!.r);
      }
    }
  });

  it('returns an empty map for an empty pack', () => {
    assert.deepEqual(layoutPackMap(classifyPack({ nodes: [], edges: [] })), { tiles: [], groups: [], width: 0, height: 0 });
  });
});

describe('edgePath', () => {
  it('starts and ends at the tile borders', () => {
    const d = edgePath({ x: 0, y: 0, w: 100, h: 40 }, { x: 300, y: 0, w: 100, h: 40 });
    assert.equal(d, 'M 50 0 L 246 0');
  });

  it('returns null when tiles touch or overlap', () => {
    assert.equal(edgePath({ x: 0, y: 0, w: 100, h: 40 }, { x: 90, y: 0, w: 100, h: 40 }), null);
  });
});
