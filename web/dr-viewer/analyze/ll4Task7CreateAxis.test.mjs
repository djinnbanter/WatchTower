import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { senseCrash } from './crashClassifier.js';
import { installHintText } from './hintText.js';

// LL4 task 7, patch 14. The bundle text is stale until it is rebuilt, so the three new keys are read from the rulebook YAML.
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../..');
const yaml = fs.readFileSync(path.join(root, 'rulebook/text/crash.yaml'), 'utf8');
const text = {};
for (const m of yaml.matchAll(/- name: (text\.crash\.hint\.[\w]+)\n(?:  args: .*\n)?  text: "(.*)"/g)) text[m[1]] = m[2];

const NPE = 'java.lang.NullPointerException: Cannot invoke "com.simibubi.create.content.contraptions.ContraptionCollision.mf()" because "mf.axis" is null';
const frame = (cls) => `\tat TRANSFORMER/create@6.0.10/com.simibubi.create.content.contraptions.${cls}.tick(X.java:42)\n`;
function crash(exception) {
  return {
    exception,
    description: 'Exception ticking world',
    primary_mod_id: 'create',
    light_stack: frame('ContraptionCollision') + frame('ControlledContraptionEntity'),
  };
}
const ctx = (version) => ({ mods: [{ id: 'create', version }] });
const hintsOf = (c, v) => JSON.stringify(Object.values(senseCrash(c, ctx(v)).candidates).map((x) => x.hints ?? x.fix_hints ?? x));

test('null axis crash gets its own text, other contraption crashes keep the old steps', () => {
  installHintText(text);
  const axis = JSON.stringify(senseCrash(crash(NPE), ctx('6.0.10')));
  assert.match(axis, /There is no fixed Create for this yet/);
  assert.match(axis, /Create OBB Collision Crash Fix/);
  assert.match(axis, /Back up the server first/);
  assert.doesNotMatch(axis, /break it to stop the stuck assembly/);
  const other = JSON.stringify(senseCrash(crash('java.lang.IllegalStateException: stuck'), ctx('6.0.10')));
  assert.match(other, /break it to stop the stuck assembly/);
  assert.doesNotMatch(other, /Create OBB Collision Crash Fix/);
  const newer = JSON.stringify(senseCrash(crash(NPE), ctx('6.0.11')));
  assert.match(newer, /reported on Create 6\.0\.10/);
  assert.doesNotMatch(newer, /There is no fixed Create for this yet/);
});

test('an unknown Create version uses the other text', () => {
  installHintText(text);
  const unknown = JSON.stringify(senseCrash(crash(NPE), { mods: [] }));
  assert.match(unknown, /reported on Create 6\.0\.10/);
  assert.doesNotMatch(unknown, /There is no fixed Create for this yet/);
  assert.doesNotMatch(unknown, /made for 6\.0\.10/);
});
