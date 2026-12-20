import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const styles = resolve(import.meta.dirname, '../src/styles');
const read = (f: string) => readFileSync(resolve(styles, f), 'utf8');

function faceWeight(css: string, family: string): string | undefined {
  const blocks = css.match(/@font-face\s*\{[^}]*\}/g) ?? [];
  const hit = blocks.find((b) => b.includes(`font-family: '${family}'`));
  return hit?.match(/font-weight:\s*([^;]+);/)?.[1].trim();
}

function decls(css: string, selector: string): Record<string, string> {
  const esc = selector.split('.').join('\\.');
  css = css.split('/*').map((p, i) => (i === 0 ? p : p.slice(p.indexOf('*/') + 2))).join('');
  const m = css.match(new RegExp('(?:^|\\})\\s*' + esc + '\\s*\\{([^}]*)\\}'));
  assert.ok(m, `rule ${selector} missing`);
  const out: Record<string, string> = {};
  for (const part of m[1].split(';')) {
    const i = part.indexOf(':');
    if (i > 0) out[part.slice(0, i).trim()] = part.slice(i + 1).trim().replace(/\s+/g, ' ');
  }
  return out;
}

test('fonts.css weights follow the boards', () => {
  const css = read('fonts.css');
  assert.equal(faceWeight(css, 'Archivo Variable'), '700 900');
  assert.equal(faceWeight(css, 'JetBrains Mono Variable'), '400 700');
  assert.equal(faceWeight(css, 'Inter Variable'), '400 700');
});

test('fonts.css is self hosted', () => {
  const css = read('fonts.css');
  assert.ok(!/http/i.test(css), 'no http string');
  const urls = [...css.matchAll(/src:\s*url\('([^']+)'\)/g)].map((m) => m[1]);
  assert.ok(urls.length >= 4);
  for (const u of urls) assert.match(u, /node_modules\/@fontsource/);
});

test('type.css defines the six shared classes with board values', () => {
  const css = read('type.css');
  const title = decls(css, '.t-title');
  assert.equal(title['font-family'], 'var(--font-display)');
  assert.equal(title['font-weight'], '900');
  assert.equal(title['font-size'], '32px');
  assert.equal(title['line-height'], '1');
  assert.equal(title['letter-spacing'], '-0.025em');
  assert.equal(title['text-transform'], 'uppercase');
  assert.equal(title['font-stretch'], '100%');
  assert.equal(title['margin'], '0');
  assert.equal(title['color'], 'var(--ink)');

  const head = decls(css, '.t-head');
  assert.equal(head['display'], 'flex');
  assert.equal(head['flex-wrap'], 'wrap');
  assert.equal(head['align-items'], 'flex-end');
  assert.equal(head['justify-content'], 'space-between');
  assert.equal(head['gap'], '16px 32px');

  const sub = decls(css, '.t-sub');
  assert.equal(sub['font-family'], 'var(--font-body)');
  assert.equal(sub['font-weight'], '400');
  assert.equal(sub['font-size'], '17px');
  assert.equal(sub['line-height'], '1.55');
  assert.equal(sub['color'], 'var(--body)');
  assert.equal(sub['margin'], '12px 0 0');
  assert.equal(sub['max-width'], '46em');

  const answer = decls(css, '.t-answer');
  assert.equal(answer['font-family'], 'var(--font-display)');
  assert.equal(answer['font-weight'], '800');
  assert.equal(answer['font-size'], 'var(--answer-size, 38px)');
  assert.equal(answer['line-height'], '1.08');
  assert.equal(answer['letter-spacing'], '-0.02em');
  assert.equal(answer['text-wrap'], 'balance');
  assert.equal(answer['color'], 'var(--ink)');
  assert.equal(answer['margin'], '0');

  const section = decls(css, '.t-section');
  assert.equal(section['font-weight'], '800');
  assert.equal(section['font-size'], '26px');
  assert.equal(section['line-height'], '1.1');
  assert.equal(section['letter-spacing'], '-0.02em');
  assert.equal(section['color'], 'var(--ink)');
  assert.equal(section['margin'], '0');

  const card = decls(css, '.t-card');
  assert.equal(card['font-weight'], '800');
  assert.equal(card['font-size'], '28px');
  assert.equal(card['line-height'], '1.12');
  assert.equal(card['letter-spacing'], '-0.02em');
  assert.equal(card['text-wrap'], 'balance');
  assert.equal(card['color'], 'var(--ink)');
});

test('base.css root values', () => {
  const css = read('base.css');
  assert.match(css, /line-height:\s*1\.55/);
  assert.match(css, /font-variant-numeric:\s*tabular-nums/);
  assert.match(css, /text-rendering:\s*optimizeLegibility/);
  assert.match(css, /scroll-padding-top:\s*64px/);
  assert.match(css, /min-height:\s*44px/);
});

test('no em or en dash in the type files', () => {
  for (const f of ['type.css', 'fonts.css', 'base.css']) {
    const text = read(f);
    assert.ok(!text.includes(String.fromCharCode(0x2013)), f);
    assert.ok(!text.includes(String.fromCharCode(0x2014)), f);
  }
});
