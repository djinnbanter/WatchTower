import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { gunzipSync } from 'node:zlib';
import { describe, it } from 'node:test';

const dir = path.join(fileURLToPath(new URL('.', import.meta.url)), '..', '..', '..', 'data', 'spark-trees');
const gz = fs.readFileSync(path.join(dir, 'h5bvv4annz.tree.json.gz'));
const tree = JSON.parse(gunzipSync(gz).toString('utf8')) as {
  threads?: { name?: string; children?: unknown[] }[];
  nodes_emitted?: number;
};

describe('spark fixture tree', () => {
  it('gunzips to threads with children, not an empty mock', () => {
    assert.ok(Array.isArray(tree.threads) && tree.threads.length >= 1);
    const first = tree.threads[0];
    assert.ok(first && Array.isArray(first.children) && first.children.length >= 1);
    assert.ok((tree.nodes_emitted ?? 0) > 100);
  });
});
