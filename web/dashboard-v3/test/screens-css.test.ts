import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { test } from 'node:test';

const css = readFileSync(resolve(import.meta.dirname, '../src/screens/screens.css'), 'utf8');

test('hazard stripe matches DeskLoading: 135deg, 14px and 28px, 8px high', () => {
  const rule = css.match(/\.sc-stripe\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(rule, /height:\s*8px/);
  assert.match(rule, /repeating-linear-gradient\(135deg,\s*var\(--hazard-a\) 0 14px,\s*var\(--hazard-b\) 14px 28px\)/);
});

test('boot wordmark keyframes from the board exist', () => {
  for (const name of ['wtw']) assert.match(css, new RegExp(`@keyframes ${name} `));
  assert.match(css, /animation-duration:\s*5\.2s/);
  assert.match(css, /prefers-reduced-motion/);
});

test('version footer values match the board', () => {
  const rule = css.match(/\.sc-version\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(rule, /left:\s*40px/);
  assert.match(rule, /right:\s*40px/);
  assert.match(rule, /bottom:\s*30px/);
  assert.match(rule, /font-size:\s*13px/);
});

test('boot background uses the boot glow token', () => {
  assert.match(css, /radial-gradient\(70% 70% at 50% 40%,\s*var\(--boot-glow\) 0%,\s*var\(--bg\) 70%\)/);
});
