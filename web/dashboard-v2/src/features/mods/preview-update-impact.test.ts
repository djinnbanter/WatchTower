import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  applyPreviewUpdateImpact,
  attachPackDependencies,
  relatedPairFor,
} from '../../../scripts/preview-update-impact.mjs';

describe('applyPreviewUpdateImpact', () => {
  it('stays unknown when the candidate has no pack-relevant deps', () => {
    const updates = [
      {
        mod_id: 'jei',
        latest_compatible: '1.1',
      },
    ];
    applyPreviewUpdateImpact(
      [{ id: 'jei', display_name: 'JEI', version: '1.0', modrinth_project_id: 'proj-jei' }],
      updates,
      new Map([['jei', { dependencies: [] }]]),
    );
    assert.equal(updates[0].impact_verdict, 'unknown');
    assert.equal((updates[0].blockers as unknown[]).length, 0);
  });

  it('marks missing required dependency as break', () => {
    const updates = [{ mod_id: 'create', latest_compatible: '6.0.1' }];
    applyPreviewUpdateImpact(
      [{ id: 'create', display_name: 'Create', version: '6.0.0', modrinth_project_id: 'proj-create' }],
      updates,
      new Map([
        [
          'create',
          {
            dependencies: [
              {
                project_id: 'flywheelproj',
                version_id: 'flywheelVerAbc',
                dependency_type: 'required',
                slug: 'flywheel',
                title: 'Flywheel',
              },
            ],
          },
        ],
      ]),
    );
    assert.equal(updates[0].impact_verdict, 'break');
    const blockers = updates[0].blockers as Record<string, unknown>[];
    assert.equal(blockers[0].kind, 'need_install');
    assert.equal(blockers[0].mod_id, 'flywheel');
    assert.equal(blockers[0].project_id, 'flywheelproj');
  });

  it('is safe when required deps are in the pack and nothing else flags', () => {
    const updates = [{ mod_id: 'addon', latest_compatible: '2.0' }];
    applyPreviewUpdateImpact(
      [
        {
          id: 'addon',
          display_name: 'Addon',
          version: '1.0',
          modrinth_project_id: 'proj-addon',
        },
        {
          id: 'create',
          display_name: 'Create',
          version: '6.0.0',
          modrinth_project_id: 'proj-create',
        },
      ],
      updates,
      new Map([
        [
          'addon',
          {
            dependencies: [
              { project_id: 'proj-create', dependency_type: 'required', slug: 'create' },
            ],
          },
        ],
      ]),
    );
    assert.equal(updates[0].impact_verdict, 'safe');
  });

  it('ignores minecraft/neoforge platform deps so they do not fake a break', () => {
    const updates = [{ mod_id: 'jei', latest_compatible: '1.1' }];
    applyPreviewUpdateImpact(
      [{ id: 'jei', display_name: 'JEI', version: '1.0', modrinth_project_id: 'proj-jei' }],
      updates,
      new Map([
        [
          'jei',
          {
            dependencies: [
              { project_id: 'minecraft', dependency_type: 'required', slug: 'minecraft' },
              { project_id: 'neoforge', dependency_type: 'required', slug: 'neoforge' },
            ],
          },
        ],
      ]),
    );
    assert.equal(updates[0].impact_verdict, 'unknown');
  });

  it('uses local dependents as caution when Modrinth lists no deps', () => {
    const scanMods = [
      { id: 'create', display_name: 'Create', version: '6.0.0', modrinth_project_id: 'proj-create' },
      {
        id: 'createaddon',
        display_name: 'Create Addon',
        version: '1.0',
        dependencies: [{ modId: 'create', mandatory: true }],
      },
    ];
    const updates = [{ mod_id: 'create', latest_compatible: '6.0.1' }];
    applyPreviewUpdateImpact(scanMods, updates, new Map([['create', { dependencies: [] }]]));
    assert.equal(updates[0].impact_verdict, 'caution');
    const deps = updates[0].dependents as Record<string, unknown>[];
    assert.ok(deps.some((d) => d.mod_id === 'createaddon'));
  });

  it('pairs Create with Flywheel as a co-update', () => {
    const updates = [{ mod_id: 'create', related_pair: 'flywheel', latest_compatible: '6.0.1' }];
    applyPreviewUpdateImpact(
      [
        { id: 'create', display_name: 'Create', version: '6.0.0' },
        { id: 'flywheel', display_name: 'Flywheel', version: '1.0' },
      ],
      updates,
      new Map([['create', { dependencies: [] }]]),
    );
    assert.equal(updates[0].impact_verdict, 'caution');
    const co = updates[0].co_updates as Record<string, unknown>[];
    assert.ok(co.some((c) => c.mod_id === 'flywheel'));
  });
});

describe('attachPackDependencies', () => {
  it('maps installed Modrinth deps onto pack ids', () => {
    const scanMods = [
      { id: 'create', modrinth_project_id: 'proj-create', modrinth_slug: 'create' },
      { id: 'addon', modrinth_project_id: 'proj-addon', modrinth_slug: 'addon' },
    ];
    const installed = new Map([
      [
        'addon',
        {
          dependencies: [
            { project_id: 'proj-create', dependency_type: 'required' },
            { project_id: 'minecraft', dependency_type: 'required', slug: 'minecraft' },
          ],
        },
      ],
    ]);
    attachPackDependencies(scanMods, installed);
    assert.deepEqual(scanMods[1].dependencies, [{ modId: 'create', mandatory: true }]);
  });
});

describe('relatedPairFor', () => {
  it('pairs create and flywheel by id or slug', () => {
    assert.equal(relatedPairFor('create', 'create'), 'flywheel');
    assert.equal(relatedPairFor('something', 'flywheel'), 'create');
    assert.equal(relatedPairFor('jei', 'jei'), null);
  });
});
