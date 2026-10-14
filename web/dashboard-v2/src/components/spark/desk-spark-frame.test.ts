import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const src = readFileSync(
  join(dirname(fileURLToPath(import.meta.url)), 'DeskSparkFrame.tsx'),
  'utf8',
);

describe('DeskSparkFrame', () => {
  it('exports a headline + 3:2 main/aside grid without spark.css', () => {
    assert.match(src, /export function DeskSparkFrame/);
    assert.match(src, /export function SparkVital/);
    assert.match(src, /lg:grid-cols-\[minmax\(0,3fr\)_minmax\(0,2fr\)\]/);
    assert.match(src, /text-xl/);
    assert.match(src, /text-3xl/);
    assert.doesNotMatch(src, /spark\.css/);
    assert.doesNotMatch(src, /from ['"]@\/features\/spark\/tabs/);
  });
});
