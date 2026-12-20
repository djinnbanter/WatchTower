import assert from 'node:assert/strict';
import test from 'node:test';
import { flattenBrowseRows, type StorageBrowseResponse } from '../src/pages/storage/browseView';

test('flattenBrowseRows expands arbitrary folder depths cleanly', () => {
  const root: StorageBrowseResponse = {
    path: '',
    total_bytes: 1000,
    breadcrumbs: [{ label: 'Server folder', path: '' }],
    entries: [{ name: 'world', path: 'world', kind: 'dir', bytes: 900, files: 10, has_children: true }],
  };
  const world: StorageBrowseResponse = {
    path: 'world',
    total_bytes: 900,
    breadcrumbs: [{ label: 'Server folder', path: '' }, { label: 'world', path: 'world' }],
    entries: [{ name: 'dimensions', path: 'world/dimensions', kind: 'dir', bytes: 500, files: 4, has_children: true }],
  };
  const dims: StorageBrowseResponse = {
    path: 'world/dimensions',
    total_bytes: 500,
    breadcrumbs: [
      { label: 'Server folder', path: '' },
      { label: 'world', path: 'world' },
      { label: 'dimensions', path: 'world/dimensions' },
    ],
    entries: [{ name: 'twilightforest', path: 'world/dimensions/twilightforest', kind: 'dir', bytes: 500, files: 4, has_children: true }],
  };
  const tf: StorageBrowseResponse = {
    path: 'world/dimensions/twilightforest',
    total_bytes: 500,
    breadcrumbs: [],
    entries: [{ name: 'r.0.0.mca', path: 'world/dimensions/twilightforest/r.0.0.mca', kind: 'file', bytes: 500, files: 1, has_children: false }],
  };

  const rows = flattenBrowseRows(
    root,
    { world, 'world/dimensions': dims, 'world/dimensions/twilightforest': tf },
    { world: true, 'world/dimensions': true, 'world/dimensions/twilightforest': true },
  );

  assert.deepEqual(
    rows.map((r) => [r.depth, r.entry.path]),
    [
      [0, 'world'],
      [1, 'world/dimensions'],
      [2, 'world/dimensions/twilightforest'],
      [3, 'world/dimensions/twilightforest/r.0.0.mca'],
    ],
  );
});
