import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const kit = readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'Kit.tsx'), 'utf8');

describe('Kit chart catalog', () => {
  it('demos DeskPieChart and DeskBarChart on Kit.tsx without Spark', () => {
    assert.match(kit, /id="kit-desk-pie"/);
    assert.match(kit, /id="kit-bars"/);
    assert.match(kit, /DeskPieChart/);
    assert.match(kit, /DeskBarChart/);
    assert.doesNotMatch(kit, /smp-saturday-peak/);
    assert.doesNotMatch(kit, /28\.4/);
    assert.doesNotMatch(kit, /chunky-pregen-surge/);
    assert.doesNotMatch(kit, /morning-baseline/);
    assert.doesNotMatch(kit, /from ['"]@\/features\/spark/);
    assert.doesNotMatch(kit, /features\/spark/);
    assert.match(kit, /showLegend/);
    assert.match(kit, /title="Typical tick"/);
    assert.match(kit, /yUnit="ms"/);
    assert.match(kit, /--wt-ch-heap/);
    assert.match(kit, /max-h-\[220px\]/);
    assert.match(kit, /id="kit-series"/);
  });
});
