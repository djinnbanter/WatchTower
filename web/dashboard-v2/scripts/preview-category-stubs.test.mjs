import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  applyPreviewModrinthCategoryStubs,
  PREVIEW_MODRINTH_CATEGORIES,
} from './preview-category-stubs.mjs';

describe('preview-category-stubs', () => {
  it('stamps known leftover ids and skips unknown', () => {
    const mods = [
      { id: 'farmersdelight', display_name: "Farmer's Delight" },
      { id: 'totally_unknown_mod' },
    ];
    applyPreviewModrinthCategoryStubs(mods);
    assert.deepEqual(mods[0].modrinth_categories, PREVIEW_MODRINTH_CATEGORIES.farmersdelight);
    assert.equal(mods[0].modrinth_project_id, 'preview-stub-farmersdelight');
    assert.equal(mods[1].modrinth_categories, undefined);
  });

  it('does not overwrite non-empty categories from a real scan', () => {
    const mods = [{ id: 'jei', modrinth_categories: ['utility', 'magic'], modrinth_project_id: 'real' }];
    applyPreviewModrinthCategoryStubs(mods);
    assert.deepEqual(mods[0].modrinth_categories, ['utility', 'magic']);
    assert.equal(mods[0].modrinth_project_id, 'real');
  });
});
