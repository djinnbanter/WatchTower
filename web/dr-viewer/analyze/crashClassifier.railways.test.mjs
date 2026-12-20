import { test } from 'node:test';
import assert from 'node:assert/strict';
import { classifyCreateEcosystem, compareVersions } from './crashClassifier.js';

const mods = (create, railways) => [
  { id: 'create', version: create },
  { id: 'railways', version: railways },
];
const ctx = (m) => ({ mods: m });

test('an unparseable Railways base is not a mismatch, for Create 5 and Create 6', () => {
  for (const create of ['5.1.0', '6.0.4']) {
    assert.equal(classifyCreateEcosystem('boot failed', ctx(mods(create, 'weird')), null), null, `create ${create}`);
  }
});

const CREATE_TRACE = 'java.lang.RuntimeException: boom\n\tat com.simibubi.create.content.Thing.tick(Thing.java:1)';

test('Railways mismatch still shows for parseable versions when the crash names Create code', () => {
  const old6 = classifyCreateEcosystem(CREATE_TRACE, ctx(mods('6.0.4', '1.6.5')), null);
  assert.equal(old6?.details?.ecosystem_issue, 'create_railways_mismatch');
  const new5 = classifyCreateEcosystem(CREATE_TRACE, ctx(mods('5.1.0', '1.6.10')), null);
  assert.equal(new5?.details?.ecosystem_issue, 'create_railways_mismatch');
  assert.equal(classifyCreateEcosystem(CREATE_TRACE, ctx(mods('6.0.4', '1.6.10')), null), null);
});

test('installed versions alone never make a mismatch', () => {
  assert.equal(classifyCreateEcosystem('boot failed', ctx(mods('6.0.4', '1.6.5')), null), null);
});

test('Railways 0.3.x is the current line for Create 6', () => {
  assert.equal(classifyCreateEcosystem(CREATE_TRACE, ctx(mods('6.0.10', '0.3.0-beta.2+neoforge-mc1.21.1')), null), null);
});

test('compareVersions maps an unorderable pair to 0', () => {
  assert.equal(compareVersions('weird', '1.6.10'), 0);
  assert.equal(compareVersions('1.6.5', '1.6.10'), -1);
  assert.equal(compareVersions('1.6.11', '1.6.10'), 1);
});
