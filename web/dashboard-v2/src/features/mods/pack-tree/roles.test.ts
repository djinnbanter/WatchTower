import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { buildPackGraph, visibleGraph } from './graph.ts';
import { classifyPack, roleLine, standaloneSections } from './roles.ts';
import type { PackGraph, PackGraphNode } from './types.ts';

function pack(spec: Record<string, string[]>, extra: Record<string, Partial<PackGraphNode>> = {}): PackGraph {
  const ids = new Set<string>();
  for (const [id, deps] of Object.entries(spec)) {
    ids.add(id);
    for (const d of deps) ids.add(d);
  }
  const nodes = [...ids].sort().map((id) => ({ id, display_name: id, disabled: false, ghost: false, ...extra[id] }));
  const edges = Object.entries(spec).flatMap(([from, deps]) => deps.map((to) => ({ from, to, mandatory: true })));
  return { nodes, edges };
}

const FIXTURE = new URL('../../../../../../samples/fixtures/mod-tree/create-plus-mods.json', import.meta.url);
const rows = JSON.parse(readFileSync(FIXTURE, 'utf8')) as Record<string, unknown>[];
const createPlus = visibleGraph(buildPackGraph(rows), { hideLoader: true, includeOptional: false });

describe('classifyPack rules', () => {
  it('count rule: needs nothing and needed by 3+ is a library', () => {
    const c = classifyPack(pack({ a: ['lib'], b: ['lib'], c: ['lib'] }));
    assert.equal(c.roleById.get('lib'), 'library');
    const users = c.groups.find((g) => g.id === 'library_users:lib');
    assert.ok(users);
    assert.equal(users.label, 'lib users');
    assert.deepEqual(users.memberIds, ['a', 'b', 'c']);
  });

  it('a big mod with its own dependencies is a family head, not a library', () => {
    const c = classifyPack(pack({ create: ['flywheel'], x: ['create', 'flywheel'], y: ['create', 'flywheel'], z: ['create', 'flywheel'] }));
    assert.equal(c.roleById.get('flywheel'), 'library');
    assert.equal(c.roleById.get('create'), 'family');
    const fam = c.groups.find((g) => g.id === 'family:create')!;
    assert.equal(fam.headId, 'create');
    assert.equal(fam.memberIds.length, 4);
  });

  it('a library-looking name only counts when something uses it', () => {
    const c = classifyPack(pack({ ferritecore: [], txnilib: [], m: ['txnilib'] }, { ferritecore: { display_name: 'Ferrite Core' } }));
    assert.equal(c.roleById.get('ferritecore'), 'standalone');
    assert.equal(c.roleById.get('txnilib'), 'library');
    assert.equal(c.roleById.get('m'), 'standalone');
  });

  it('the Modrinth library tag works even with no users', () => {
    const c = classifyPack(pack({ lonely: [] }, { lonely: { modrinth_categories: ['library'] } }));
    assert.equal(c.roleById.get('lonely'), 'library');
  });

  it('the tag rule needs every dependency to be a library already', () => {
    const c = classifyPack(pack({ addonapi: ['create'], create: [], u: ['addonapi'] }));
    assert.equal(c.roleById.get('addonapi'), 'family');
  });

  it('an addon of an addon hangs off that addon (longest path to the head)', () => {
    // `create: ['base']` keeps Create off the count rule (needs nothing + 3 users = library).
    const c = classifyPack(pack({ create: ['base'], dp: ['create'], kitchen: ['create', 'dp'], a: ['create'], b: ['create'] }));
    const fam = c.groups.find((g) => g.id === 'family:create')!;
    assert.equal(fam.parentById.get('kitchen'), 'dp');
    assert.equal(fam.parentById.get('dp'), 'create');
  });

  it('mutual addon deps attach to head with an acyclic parent map', () => {
    const c = classifyPack(
      pack({
        create: ['base'],
        addon_a: ['create', 'addon_b'],
        addon_b: ['create', 'addon_a'],
        u1: ['create'],
        u2: ['create'],
      }),
    );
    const fam = c.groups.find((g) => g.id === 'family:create')!;
    const head = 'create';
    for (const id of fam.memberIds) {
      if (id === head) continue;
      let cur = id;
      const seen = new Set<string>();
      while (cur !== head) {
        assert.ok(!seen.has(cur), `cycle at ${cur}`);
        seen.add(cur);
        cur = fam.parentById.get(cur)!;
        assert.ok(cur, `broken parent chain from ${id}`);
      }
    }
  });

  it('two linked mods are a small group, listed last', () => {
    const c = classifyPack(pack({ x: ['y'], h: ['z'], p: ['h'], q: ['h'], r: ['h', 'p'] }));
    assert.equal(c.roleById.get('x'), 'pair');
    assert.equal(c.roleById.get('y'), 'pair');
    assert.equal(c.groups.at(-1)!.id, 'pairs');
    assert.equal(c.groups.at(-1)!.label, 'Small groups');
  });

  it('missing (ghost) mods are never libraries', () => {
    const c = classifyPack(pack({ a: ['gone'], b: ['gone'], c: ['gone'] }, { gone: { ghost: true } }));
    assert.notEqual(c.roleById.get('gone'), 'library');
  });
});

describe('standaloneSections + roleLine', () => {
  it('one A–Z section when nothing has categories', () => {
    const nodes = new Map(pack({ a: [], b: [] }).nodes.map((n) => [n.id, n]));
    assert.deepEqual(standaloneSections(['a', 'b'], nodes), [{ id: 'all', label: 'A–Z', ids: ['a', 'b'] }]);
  });

  it('category sections in priority order, Other last', () => {
    const g = pack({ a: [], b: [], c: [] }, { a: { modrinth_categories: ['magic'] }, b: { modrinth_categories: ['technology'] } });
    const nodes = new Map(g.nodes.map((n) => [n.id, n]));
    assert.deepEqual(
      standaloneSections(['a', 'b', 'c'], nodes).map((s) => [s.label, s.ids]),
      [['Technology', ['b']], ['Magic', ['a']], ['Other', ['c']]],
    );
  });

  it('describes each role in plain English', () => {
    const g = pack({ create: ['base'], dp: ['create', 'lib'], a: ['create', 'lib'], b: ['create', 'lib'], solo: [] });
    const c = classifyPack(g);
    const nodes = new Map(g.nodes.map((n) => [n.id, n]));
    assert.equal(roleLine('lib', c, nodes), 'Library · used by 3');
    assert.equal(roleLine('create', c, nodes), 'create family · main mod');
    assert.equal(roleLine('dp', c, nodes), 'create family · addon of create');
    assert.equal(roleLine('solo', c, nodes), 'Standalone');
  });
});

describe('classifyPack on the real Create+ pack', () => {
  const c = classifyPack(createPlus);

  it('classifies every mod exactly once', () => {
    assert.equal(c.roleById.size, createPlus.nodes.length);
    const listed = [...c.libraryIds, ...c.standaloneIds, ...c.groups.flatMap((g) => g.memberIds)];
    assert.equal(listed.length, createPlus.nodes.length);
    assert.equal(new Set(listed).size, listed.length);
  });

  it('puts Create at the head of its family', () => {
    const fam = c.groups.find((g) => g.id === 'family:create');
    assert.ok(fam);
    assert.equal(fam.label, 'Create');
    assert.equal(c.groups[0]!.id, 'family:create');
  });

  it('finds the shared libraries and keeps Create off the strip', () => {
    for (const id of ['flywheel', 'ponder', 'yungsapi', 'cloth_config', 'geckolib']) {
      assert.equal(c.roleById.get(id), 'library', id);
    }
    assert.notEqual(c.roleById.get('create'), 'library');
    assert.equal(c.roleById.get('ferritecore'), 'standalone');
    assert.ok(!c.groups.some((g) => /geckolib/i.test(g.label)), 'no GeckoLib family');
  });

  it('hangs Central Kitchen off Create: Dragons Plus', () => {
    const fam = c.groups.find((g) => g.id === 'family:create')!;
    assert.equal(fam.parentById.get('create_central_kitchen'), 'create_dragons_plus');
  });

  it('groups YUNG mods as YUNG\'s API users', () => {
    assert.equal(c.groups.find((g) => g.id === 'library_users:yungsapi')?.memberIds.length, 10);
  });

  it('matches the measured counts', () => {
    assert.equal(createPlus.nodes.length, 259);
    assert.equal(c.libraryIds.length, 29);
    assert.equal(c.groups.find((g) => g.id === 'family:create')!.memberIds.length, 48);
    assert.equal(c.standaloneIds.length, 107);
  });

  it('is fast', () => {
    const t0 = performance.now();
    classifyPack(createPlus);
    assert.ok(performance.now() - t0 < 50);
  });
});
