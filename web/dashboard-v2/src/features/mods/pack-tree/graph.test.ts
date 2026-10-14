import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { buildPackGraph, visibleGraph } from './graph.ts';

describe('pack-tree graph', () => {
  const mods = [
    { id: 'minecraft', display_name: 'Minecraft', dependencies: [] },
    { id: 'neoforge', display_name: 'NeoForge', dependencies: [{ modId: 'minecraft', mandatory: true }] },
    { id: 'flywheel', display_name: 'Flywheel', dependencies: [{ modId: 'minecraft', mandatory: true }] },
    {
      id: 'create',
      display_name: 'Create',
      dependencies: [
        { modId: 'flywheel', mandatory: true },
        { modId: 'neoforge', mandatory: true },
      ],
    },
    { id: 'railways', display_name: 'Railways', dependencies: [{ modId: 'create', mandatory: true }] },
    { id: 'ponder', display_name: 'Ponder', dependencies: [{ modId: 'create', mandatory: true }] },
    {
      id: 'addon',
      display_name: 'Addon',
      dependencies: [
        { modId: 'create', mandatory: true },
        { modId: 'missing_lib', mandatory: true },
        { modId: 'jei', mandatory: false },
      ],
    },
    { id: 'jei', display_name: 'JEI', disabled: true, dependencies: [] },
  ];

  it('buildPackGraph keeps one node per mod id', () => {
    const g = buildPackGraph(mods);
    assert.equal(g.nodes.filter((n) => n.id === 'create').length, 1);
  });

  it('buildPackGraph wires required addon edges to shared dependencies', () => {
    const g = buildPackGraph(mods);
    assert.ok(g.edges.some((e) => e.from === 'railways' && e.to === 'create'));
    assert.ok(g.edges.some((e) => e.from === 'ponder' && e.to === 'create'));
  });

  it('buildPackGraph keeps optional dependency edges', () => {
    const g = buildPackGraph(mods);
    assert.ok(
      g.edges.some((e) => e.from === 'addon' && e.to === 'jei' && e.mandatory === false),
    );
  });

  it('buildPackGraph adds ghost nodes for missing dependencies', () => {
    const g = buildPackGraph(mods);
    const ghost = g.nodes.find((n) => n.id === 'missing_lib');
    assert.ok(ghost);
    assert.equal(ghost!.ghost, true);
  });

  it('buildPackGraph preserves disabled flag on installed mods', () => {
    const g = buildPackGraph(mods);
    const jei = g.nodes.find((n) => n.id === 'jei');
    assert.ok(jei);
    assert.equal(jei!.disabled, true);
  });

  it('visibleGraph can hide loader mods', () => {
    const g = buildPackGraph(mods);
    const visible = visibleGraph(g, { hideLoader: true, includeOptional: false });
    const ids = new Set(visible.nodes.map((n) => n.id));
    assert.equal(ids.has('minecraft'), false);
    assert.equal(ids.has('neoforge'), false);
    assert.equal(ids.has('forge'), false);
    assert.equal(ids.has('create'), true);
    assert.equal(ids.has('railways'), true);
  });

  it('visibleGraph drops optional edges when includeOptional is false', () => {
    const g = buildPackGraph(mods);
    const visible = visibleGraph(g, { hideLoader: false, includeOptional: false });
    assert.ok(visible.edges.every((e) => e.mandatory));
  });

  it('buildPackGraph handles cyclic dependencies without throwing', () => {
    const cyclic = [
      { id: 'a', display_name: 'A', dependencies: [{ modId: 'b', mandatory: true }] },
      { id: 'b', display_name: 'B', dependencies: [{ modId: 'a', mandatory: true }] },
    ];
    const g = buildPackGraph(cyclic);
    assert.equal(g.nodes.length, 2);
    assert.ok(g.nodes.some((n) => n.id === 'a'));
    assert.ok(g.nodes.some((n) => n.id === 'b'));
    assert.equal(g.edges.length, 2);
    assert.ok(g.edges.some((e) => e.from === 'a' && e.to === 'b'));
    assert.ok(g.edges.some((e) => e.from === 'b' && e.to === 'a'));
  });

  it('buildPackGraph returns empty graph for empty input', () => {
    assert.deepEqual(buildPackGraph([]), { nodes: [], edges: [] });
    assert.deepEqual(buildPackGraph(null), { nodes: [], edges: [] });
    assert.deepEqual(buildPackGraph(undefined), { nodes: [], edges: [] });
  });

  it('buildPackGraph does not ghost implicit loader ids', () => {
    const g = buildPackGraph([
      {
        id: 'create',
        display_name: 'Create',
        dependencies: [
          { modId: 'minecraft', mandatory: true },
          { modId: 'java', mandatory: true },
          { modId: 'flywheel', mandatory: true },
        ],
      },
    ]);
    assert.equal(g.nodes.some((n) => n.id === 'java' || n.id === 'minecraft'), false);
    assert.ok(g.nodes.some((n) => n.id === 'flywheel' && n.ghost));
    assert.equal(g.edges.some((e) => e.to === 'minecraft' || e.to === 'java'), false);
  });

  it('buildPackGraph skips incompatible dependency types', () => {
    const g = buildPackGraph([
      {
        id: 'create',
        display_name: 'Create',
        dependencies: [{ modId: 'radium', mandatory: true, type: 'incompatible' }],
      },
    ]);
    assert.equal(g.nodes.some((n) => n.id === 'radium'), false);
    assert.equal(g.edges.length, 0);
  });

  it('buildPackGraph treats nested jar ids as installed', () => {
    const g = buildPackGraph([
      {
        id: 'create',
        display_name: 'Create',
        nested_mod_ids: ['flywheel', 'ponder'],
        jar_in_jar: [
          { id: 'flywheel', display_name: 'Flywheel' },
          { id: 'ponder', display_name: 'Ponder' },
        ],
        dependencies: [
          { modId: 'flywheel', mandatory: true },
          { modId: 'ponder', mandatory: true },
        ],
      },
      { id: 'railways', display_name: 'Railways', dependencies: [{ modId: 'create', mandatory: true }] },
    ]);
    const flywheel = g.nodes.find((n) => n.id === 'flywheel');
    assert.ok(flywheel);
    assert.equal(flywheel!.ghost, false);
    assert.ok(g.edges.some((e) => e.from === 'create' && e.to === 'flywheel'));
  });

  it('buildPackGraph does not plate unreferenced nested jars', () => {
    const g = buildPackGraph([
      {
        id: 'create',
        display_name: 'Create',
        nested_mod_ids: ['mixinextras', 'flywheel'],
        jar_in_jar: [
          { id: 'mixinextras', display_name: 'MixinExtras' },
          { id: 'flywheel', display_name: 'Flywheel' },
        ],
        dependencies: [{ modId: 'flywheel', mandatory: true }],
      },
    ]);
    assert.equal(g.nodes.some((n) => n.id === 'mixinextras'), false);
    assert.ok(g.nodes.some((n) => n.id === 'flywheel' && !n.ghost));
  });

  it('buildPackGraph does not plate nested jars only referenced as optional', () => {
    const g = buildPackGraph([
      {
        id: 'sable',
        display_name: 'Sable',
        jar_in_jar: [{ id: 'veil', display_name: 'Veil' }],
        dependencies: [{ modId: 'veil', mandatory: false, type: 'optional' }],
      },
    ]);
    assert.equal(g.nodes.some((n) => n.id === 'veil'), false);
  });
});

describe('pack-tree graph icon + category fields', () => {
  it('copies logo fields and Modrinth categories onto nodes', () => {
    const g = buildPackGraph([
      { id: 'create', display_name: 'Create', logo_path: 'logo.png', logo_w: 128, logo_h: 128, modrinth_categories: ['technology'] },
    ]);
    const n = g.nodes.find((x) => x.id === 'create')!;
    assert.equal(n.logo_path, 'logo.png');
    assert.equal(n.logo_w, 128);
    assert.equal(n.logo_h, 128);
    assert.deepEqual(n.modrinth_categories, ['technology']);
  });
});
