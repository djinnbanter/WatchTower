import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { writeBrief } from './briefWriter.js';

const here = dirname(fileURLToPath(import.meta.url));
const table = JSON.parse(readFileSync(join(here, '..', '..', '..', 'samples', 'fixtures', 'brief-order', 'cases.json'), 'utf8'));

for (const c of table.cases) {
  test(`brief order: ${c.name}`, () => {
    const issues = c.input.map((i) => ({ ...i, message: `msg ${i.id}` }));
    const brief = writeBrief({ health: { status: 'ok' }, issues });
    const got = [...brief.matchAll(/^ {2}\[[^\]]*\] (\S+): msg/gm)].map((m) => m[1]);
    assert.deepEqual(got, c.expected);
  });
}
