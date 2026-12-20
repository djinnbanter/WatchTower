import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { redactLine } from './redactLine.js';

const cases = JSON.parse(readFileSync(
  new URL('../../../samples/fixtures/redactor/setting-user.json', import.meta.url), 'utf8')).cases;

for (const c of cases) {
  test(`redactLine ${c.name}`, () => {
    assert.equal(redactLine(c.input), c.expected);
  });
}

test('redactLine is stable when run twice', () => {
  const once = redactLine(cases[0].input);
  assert.equal(redactLine(once), once);
});
