import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { buildPackGraph } from './graph.ts';
import { neighborIds } from './select.ts';

describe('pack-tree select', () => {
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

  const g = buildPackGraph(mods);

  it('neighborIds for create includes direct neighbors only', () => {
    const { nodes } = neighborIds(g, 'create');
    const expected = ['create', 'flywheel', 'railways', 'ponder', 'addon'];
    for (const id of expected) {
      assert.ok(nodes.has(id), `expected neighbor ${id}`);
    }
    assert.equal(nodes.has('minecraft'), false);
    assert.equal(nodes.has('neoforge'), false);
  });

  it('neighborIds for missing_lib includes addon and self', () => {
    const { nodes } = neighborIds(g, 'missing_lib');
    assert.ok(nodes.has('missing_lib'));
    assert.ok(nodes.has('addon'));
    assert.equal(nodes.size, 2);
  });
});
