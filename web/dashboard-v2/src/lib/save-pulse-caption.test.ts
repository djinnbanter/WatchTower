import assert from 'node:assert/strict';
import test from 'node:test';
import { lowTpsCaptions } from './save-pulse-caption.ts';

test('save pulses get their own caption and are not called lag', () => {
  const captions = lowTpsCaptions(4, 2);
  assert.equal(captions.some((c) => c.label === 'Save pulses' && c.value === '2 min'), true);
  assert.equal(captions.some((c) => /lag/i.test(c.label)), false);
});

test('zero save pulses add no caption', () => {
  const captions = lowTpsCaptions(null, 0);
  assert.equal(captions.length, 1);
  assert.equal(captions[0]?.label, 'Window');
});
