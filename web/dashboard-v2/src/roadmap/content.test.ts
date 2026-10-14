import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, it } from 'node:test';
import { ROADMAP } from './content.js';

const root = path.join(fileURLToPath(new URL('.', import.meta.url)), '..', '..', '..', '..');
const md = fs.readFileSync(path.join(root, 'docs', 'ROADMAP.md'), 'utf8');

function comingTitles(): string[] {
  return ROADMAP.comingNext.flatMap((g) => g.items.map((i) => i.title));
}

describe('ROADMAP bake', () => {
  it('includes Live dashboard in works today', () => {
    assert.ok(ROADMAP.worksToday.some((i) => i.title === 'Live dashboard'));
  });

  it('includes Smarter restart advice in works today', () => {
    assert.ok(ROADMAP.worksToday.some((i) => i.title === 'Smarter restart advice'));
  });

  it('does not list Smarter restart advice as coming next', () => {
    assert.equal(comingTitles().includes('Smarter restart advice'), false);
  });

  it('does not put Fabric in coming next', () => {
    assert.equal(
      comingTitles().some((t) => /fabric/i.test(t)),
      false,
    );
  });

  it('coming-next titles all appear in docs/ROADMAP.md Coming next section', () => {
    const idx = md.search(/^## Coming next/m);
    assert.ok(idx >= 0);
    const later = md.search(/^## Later/m);
    const slice = md.slice(idx, later > idx ? later : md.length);
    for (const title of comingTitles()) {
      assert.ok(slice.includes(`**${title}**`), title);
    }
  });

  it('parses not-our-job table rows', () => {
    assert.ok(ROADMAP.notOurJob.length >= 3);
    assert.ok(ROADMAP.notOurJob.some((r) => /Host panels/i.test(r.weDont)));
  });
});
