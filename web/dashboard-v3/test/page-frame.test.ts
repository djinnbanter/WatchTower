import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = (p: string) => readFileSync(path.join(ROOT, p), 'utf8');
const PAGE = read('src/styles/page.css');
const SHELL = read('src/styles/shell.css');

function walk(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const full = path.join(dir, name);
    if (statSync(full).isDirectory()) walk(full, out);
    else out.push(full);
  }
  return out;
}

function ruleBody(css: string, selector: string): string {
  for (const block of css.split('}')) {
    const open = block.indexOf('{');
    if (open < 0) continue;
    const head = block.slice(0, open).trim().split('\n').pop()?.trim() ?? '';
    if (head === selector) return block.slice(open + 1);
  }
  throw new Error(`missing rule ${selector}`);
}

// DeskOverview main inline style: padding 44px 40px 64px, gap 40px, max-width 1180 (border-box).
test('shell content padding and page gap match the board', () => {
  assert.match(ruleBody(SHELL, '.shell-content'), /padding:\s*44px 40px 64px/);
  const page = ruleBody(PAGE, '.page');
  assert.match(page, /gap:\s*40px/);
  assert.match(page, /max-width:\s*1100px/);
});

test('wide screen breakpoints: padding 48 and 56, content 1464 and 1848', () => {
  assert.match(PAGE, /@media \(min-width: 1800px\)/);
  assert.match(PAGE, /@media \(min-width: 2300px\)/);
  assert.match(PAGE, /@media \(min-width: 3200px\)/);
  assert.match(PAGE, /max-width:\s*1464px/);
  assert.match(PAGE, /max-width:\s*1848px/);
  assert.match(PAGE, /padding-left:\s*48px/);
  assert.match(PAGE, /padding-left:\s*56px/);
  assert.match(PAGE, /zoom:\s*1\.5/);
});

test('page enter is 420ms with the board easing and has a reduced motion block', () => {
  assert.match(PAGE, /animation:\s*pg-enter 420ms cubic-bezier\(0\.2, 0\.8, 0\.2, 1\) both/);
  assert.match(PAGE, /@keyframes pg-enter/);
  const reduce = PAGE.slice(PAGE.indexOf('prefers-reduced-motion'));
  assert.match(reduce, /animation:\s*none/);
});

test('the top bar sticks and the style files do not use the colour scheme query', () => {
  assert.match(ruleBody(SHELL, '.topbar'), /position:\s*sticky/);
  assert.ok(!PAGE.includes('prefers-color-scheme'));
});

const PAGE_DIRS = ['activity', 'backups', 'crashes', 'insights', 'issues', 'live', 'logs', 'mods', 'overview', 'sources', 'spark', 'startup'];
const ALLOWED_H1 = new Set(['Placeholder.tsx']);

test('every h1 on a built page uses t-title', () => {
  const files = walk(path.join(ROOT, 'src/pages')).filter((f) => f.endsWith('.tsx'));
  let seen = 0;
  for (const f of files) {
    const src = readFileSync(f, 'utf8');
    for (const m of src.matchAll(/<h1\b[^>]*>/g)) {
      seen++;
      if (ALLOWED_H1.has(path.basename(f))) continue;
      assert.ok(m[0].includes('t-title'), `${path.relative(ROOT, f)}: ${m[0]}`);
    }
  }
  assert.ok(seen >= 12);
});

test('page roots use .page and the per page title, answer and root rules are gone', () => {
  const stale = [/\.(ac|bk|cr|in|is|lv|lg|mp|ov|sr|sp|su)-h1(?![\w-])/, /\.(ac|bk|cr|in|is|lv|lg|mp|ov|sr|sp|su)-page(?![\w-])/];
  for (const dir of PAGE_DIRS) {
    for (const f of walk(path.join(ROOT, 'src/pages', dir))) {
      if (f.endsWith('.css')) {
        const css = readFileSync(f, 'utf8');
        for (const re of stale) assert.ok(!re.test(css), `${path.relative(ROOT, f)} still has ${re}`);
      }
      if (f.endsWith('.tsx')) {
        const src = readFileSync(f, 'utf8');
        assert.ok(!/className="(ac|bk|cr|in|is|lv|lg|mp|ov|sr|sp|su)-(h1|page)"/.test(src), `${path.relative(ROOT, f)} still uses a per page title or root`);
      }
    }
  }
});

test('no page stylesheet sets the display font for an h1', () => {
  for (const f of walk(path.join(ROOT, 'src/pages')).filter((x) => x.endsWith('.css'))) {
    const css = readFileSync(f, 'utf8');
    for (const block of css.split('}')) {
      const open = block.indexOf('{');
      if (open < 0) continue;
      const head = block.slice(0, open);
      if (/\bh1\b|-h1\b/.test(head)) assert.ok(!/font-family:\s*var\(--font-display\)/.test(block.slice(open)), `${path.relative(ROOT, f)}: ${head.trim()}`);
    }
  }
});

test('the shared files hold no dash characters', () => {
  const bad = [String.fromCharCode(0x2013), String.fromCharCode(0x2014)];
  for (const src of [PAGE, SHELL, read('src/styles/type.css'), read('src/kit/kit.css')]) {
    for (const ch of bad) assert.ok(!src.includes(ch));
  }
});

test('no selected chip on a page is a solid ink block (unreadable in the light theme)', () => {
  for (const f of walk(path.join(ROOT, 'src/pages')).filter((x) => x.endsWith('.css'))) {
    for (const block of readFileSync(f, 'utf8').split('}')) {
      const open = block.indexOf('{');
      if (open < 0) continue;
      const head = block.slice(0, open);
      if (/chip/.test(head) && head.includes("[aria-pressed='true']")) {
        assert.ok(!/background:\s*var\(--ink\)/.test(block), `${path.relative(ROOT, f)}: ${head.trim()}`);
      }
    }
  }
});
