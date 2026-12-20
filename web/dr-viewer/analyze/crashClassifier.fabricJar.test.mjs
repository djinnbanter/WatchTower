// AMP pack, 25 Nov 2026: one crash lists a client-only failure and a Fabric jar. Both get advice.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { classifyMissingDependency } from './crashClassifier.js';
import { installHintText } from './hintText.js';

const here = dirname(fileURLToPath(import.meta.url));
const book = JSON.parse(gunzipSync(readFileSync(join(here, '..', 'rulebook', 'builtin.json.gz'))).toString('utf8'));
installHintText(book.text);

const CRASH = [
  '-- Mod loading issue for: smartblockplacement --',
  '\tFailure message: File /srv/mods/SmartBlockPlacement-2.0.jar is a Fabric mod and cannot be loaded',
  '-- Mod loading issue for: flerovium --',
  '\tFailure message: Mod flerovium requires sodium 0.6.9 or above',
  '\tCurrently, sodium is not installed',
].join('\n');

test('a Fabric jar in the same crash gets its own hint', () => {
  const c = classifyMissingDependency(CRASH, 'flerovium', null);
  assert.ok(c, 'classifies');
  const all = JSON.stringify(c);
  assert.ok(all.includes('SmartBlockPlacement-2.0.jar'), all);
});

test('no Fabric hint without a Fabric jar line', () => {
  const c = classifyMissingDependency(CRASH.split('\n').slice(2).join('\n'), 'flerovium', null);
  assert.ok(!JSON.stringify(c).includes('SmartBlockPlacement'));
});
