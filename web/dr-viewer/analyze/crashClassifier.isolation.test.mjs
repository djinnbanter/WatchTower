import { test } from 'node:test';
import assert from 'node:assert/strict';
import { check, senseCrash, classifyClientOnServer } from './crashClassifier.js';
import * as MixinConfigIndex from './mixinConfigIndex.js';

// Java twin: CrashSenseChecksTest. One check that throws gives the rules no answer for itself only.
test('a check that throws gives no answer and never throws', () => {
  assert.equal(check('broken-a', () => { throw new Error('odd crash row'); }), null);
  assert.equal(check('fine', () => 7), 7);
});

test('one throwing check leaves the later checks answering', () => {
  const mods = [{ get id() { throw new Error('odd mod row'); } }];
  const crash = {
    description: 'Mod loading failed',
    exception: 'java.lang.IllegalStateException: boom',
    log_excerpt: '\tat com.examplevendor.examplemod.Tile.tick(Tile.java:12)',
  };
  const sensed = senseCrash(crash, { mods, mixinIndex: MixinConfigIndex.empty() });
  assert.ok(sensed.candidates['crash.loader.failed'], 'the loader check still answers');
  assert.ok(sensed.candidates['crash.other.unknown'], 'the fallback is kept');
});

// Java: details stay null when no mod list is confirmed client-only (only a list of two or more sets them).
test('client-on-server details are null when nothing is confirmed, like the Java check', () => {
  const c = classifyClientOnServer('\tat com.examplemod.X.y(X.java:1)', { mods: [{ id: 'examplemod' }] }, 'examplemod');
  assert.ok(c);
  assert.equal(c.details, null);
});
