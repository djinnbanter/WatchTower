import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseCrashReport, failureDetail } from './crashScanner.js';

const head = '---- Minecraft Crash Report ----\nDescription: Ticking\n\njava.lang.NullPointerException: x\n';

test('block under a failure message gets the lowercase bracket id as prefix', () => {
  const text = head
    + '-- Mod loading issue --\nDetails:\n'
    + '\tFailure message: Example Mod (ExampleMod) has failed to load correctly\n'
    + '\t\tjava.lang.BootstrapMethodError: Attempted to load class net/minecraft/client/gui/Gui\n'
    + '\tMod version: 1.0\n';
  const r = parseCrashReport(text, 'crash.txt', null);
  assert.equal(r.failure_detail,
    'examplemod: java.lang.BootstrapMethodError: Attempted to load class net/minecraft/client/gui/Gui');
});

test('no brackets means no prefix', () => {
  const text = head + '\tFailure message: An uncaught error\n\t\tjava.lang.NullPointerException: boom\n\tMod version: 1\n';
  assert.equal(failureDetail(text), 'java.lang.NullPointerException: boom');
});

test('exception message line is kept without prefix', () => {
  const text = head + '\tException message: java.lang.RuntimeException: bad thing\n';
  assert.equal(failureDetail(text), 'java.lang.RuntimeException: bad thing');
});

test('indented cause lines are kept but the next field is not', () => {
  const text = head
    + '-- Mod loading issue --\nDetails:\n'
    + '\tFailure message: First line\n\t\tdetail one\n\t\tdetail two\n'
    + '\tMod version: nope-not-detail\n';
  const r = parseCrashReport(text, 'crash.txt', null);
  assert.ok(r.failure_detail.includes('detail one') && r.failure_detail.includes('detail two'));
  assert.ok(!r.failure_detail.includes('nope-not-detail'));
  assert.equal(r.failure_message, 'First line');
});

test('a blank line ends the block', () => {
  const text = head + '\tFailure message: X (abc) failed\n\t\tone\n\n\t\ttwo\n';
  assert.equal(failureDetail(text), 'abc: one');
});

test('lines are deduped in first-seen order', () => {
  const text = head + '\tFailure message: X failed\n\t\ta\n\t\tb\n\t\ta\n\tException message: b\n';
  assert.equal(failureDetail(text), 'a\nb');
});

test('caps: 400 chars per line and 60 lines', () => {
  const long = 'x'.repeat(500);
  assert.equal(failureDetail(head + '\tFailure message: F\n\t\t' + long + '\n').length, 400);
  const many = Array.from({ length: 80 }, (_, i) => `\t\tline${i}`).join('\n');
  assert.equal(failureDetail(head + '\tFailure message: F\n' + many + '\n').split('\n').length, 60);
});

test('no detail means no field', () => {
  assert.equal(parseCrashReport(head, 'crash.txt', null).failure_detail, undefined);
});
