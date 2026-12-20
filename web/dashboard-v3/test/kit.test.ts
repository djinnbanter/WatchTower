import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { ApiError } from '../src/api/client';
import { errorText, formatAgo, formatBytes, formatValue } from '../src/kit/format';
import { createElement } from 'react';
import { renderToString } from 'react-dom/server';
import { ErrorState } from '../src/kit/States';
import { nextTabIndex } from '../src/kit/tabkeys';
import { toneColor } from '../src/kit/Tag';
import type { Tone } from '../src/kit/Tag';
import { formatVital, meterPercent } from '../src/kit/vitalFormat';
import { EMPTY_TOASTS, shouldTick, toastLife, toastReducer, TOAST_LIFE_MS, TOAST_UNDO_LIFE_MS } from '../src/kit/toastState';
import type { ToastAction, ToastState } from '../src/kit/toastState';

const TONES: Tone[] = ['neutral', 'needs', 'serious', 'good', 'alpha'];

test('only the needs tone is yellow', () => {
  assert.equal(toneColor('needs'), 'var(--needs)');
  for (const t of TONES.filter((x) => x !== 'needs')) assert.notEqual(toneColor(t), 'var(--needs)');
});

test('alpha reads as neutral', () => {
  assert.equal(toneColor('alpha'), toneColor('neutral'));
});

test('nextTabIndex wraps and jumps', () => {
  assert.equal(nextTabIndex(2, 'ArrowRight', 3), 0);
  assert.equal(nextTabIndex(0, 'ArrowLeft', 3), 2);
  assert.equal(nextTabIndex(1, 'End', 3), 2);
  assert.equal(nextTabIndex(2, 'Home', 3), 0);
  assert.equal(nextTabIndex(1, 'a', 3), 1);
});

test('formatValue says when it does not know', () => {
  assert.equal(formatValue(undefined), 'Not known yet');
  assert.equal(formatValue(null), 'Not known yet');
  assert.equal(formatValue(19.84, 'TPS'), '19.8 TPS');
  assert.equal(formatValue(42, '%'), '42%');
  assert.equal(formatValue(0), '0');
  assert.equal(formatValue(''), 'Not known yet');
  assert.equal(formatValue(NaN), 'Not known yet');
  assert.equal(formatValue({}), 'Not known yet');
  assert.equal(formatValue('ok'), 'ok');
});

test('formatBytes uses GB or MB with one decimal, and whole KB under half a megabyte', () => {
  assert.equal(formatBytes(14 * 1024 ** 3), '14.0 GB');
  assert.equal(formatBytes(512 * 1024 ** 2), '512.0 MB');
  assert.equal(formatBytes(0), '0.0 MB');
  assert.equal(formatBytes(1024 ** 3 - 1), '1.0 GB');
  assert.equal(formatBytes(4321), '4 KB');
  assert.equal(formatBytes(100), '1 KB');
  assert.equal(formatBytes(1024 ** 2 - 1), '1.0 MB');
  for (const bad of [NaN, Infinity, -Infinity, -5]) assert.equal(formatBytes(bad), 'Not known yet');
});

test('formatAgo counts down in plain units', () => {
  const now = new Date('2026-11-17T12:00:00Z');
  assert.equal(formatAgo('2026-11-17T11:58:30Z', now), '1 min ago');
  assert.equal(formatAgo('2026-11-17T11:59:50Z', now), 'just now');
  assert.equal(formatAgo('2026-11-17T09:00:00Z', now), '3 h ago');
  assert.equal(formatAgo('2026-11-15T12:00:00Z', now), '2 days ago');
  assert.equal(formatAgo('nope', now), 'Not known yet');
  assert.equal(formatAgo('2026-11-17T11:59:01Z', now), 'just now');
  assert.equal(formatAgo('2026-11-17T11:59:00Z', now), '1 min ago');
  assert.equal(formatAgo('2026-11-17T11:00:01Z', now), '59 min ago');
  assert.equal(formatAgo('2026-11-17T11:00:00Z', now), '1 h ago');
  assert.equal(formatAgo('2026-11-16T12:00:00Z', now), '1 day ago');
  assert.equal(formatAgo('2026-11-17T12:05:00Z', now), 'just now');
});

test('errorText names the cause', () => {
  assert.equal(errorText(new ApiError(403, '/api/x')).title, "Your role can't see this.");
  assert.equal(errorText(new ApiError(0, '/api/x')).title, "WatchTower isn't answering.");
  assert.equal(errorText(new TypeError('fetch failed')).title, 'Something went wrong.');
  assert.match(errorText(new ApiError(500, '/api/status')).detail, /500.*\/api\/status/);
});

function sourceFiles(dir: string): string[] {
  const out: string[] = [];
  for (const e of readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, e.name);
    if (e.isDirectory()) out.push(...sourceFiles(full));
    else if (/\.(ts|tsx|css)$/.test(e.name)) out.push(full);
  }
  return out;
}

test('no source file under src has an em or en dash', () => {
  const src = fileURLToPath(new URL('../src', import.meta.url));
  const files = sourceFiles(src);
  assert.ok(files.length > 10, 'scan found the source files');
  const bad = files.filter((f) => /[–—]/.test(readFileSync(f, 'utf8')));
  assert.deepEqual(bad, []);
});

test('a 403 role denial is neutral, with the role copy', () => {
  for (const code of [undefined, 'forbidden', 'owner_required', 'read_only_account']) {
    const t = errorText(new ApiError(403, '/api/x', '', code));
    assert.equal(t.title, "Your role can't see this.", String(code));
    assert.equal(t.tone, 'neutral');
  }
});

test('a 403 that is not about the role says what it is about', () => {
  const cross = errorText(new ApiError(403, '/api/x', '', 'cross_site'));
  assert.equal(cross.title, "This address doesn't match the one WatchTower runs on.");
  assert.equal(cross.detail, 'Open WatchTower at its own address. If you use a proxy, check that it passes the Host header.');
  const pw = errorText(new ApiError(403, '/api/x', '', 'password_change_required'));
  assert.equal(pw.title, 'Change your password first.');
  const totp = errorText(new ApiError(403, '/api/x', '', 'totp_required'));
  assert.equal(totp.title, 'Enter your authenticator code.');
  for (const t of [cross, pw, totp]) {
    assert.notEqual(t.title, "Your role can't see this.");
    assert.equal(t.tone, 'neutral');
    assert.ok(!/Ask an owner/.test(t.detail));
  }
});

test('not answering and server errors stay serious', () => {
  assert.equal(errorText(new ApiError(0, '/api/x')).tone, 'serious');
  assert.equal(errorText(new ApiError(500, '/api/x')).tone, 'serious');
});

test('ErrorState marks the tone so a 403 is not drawn in the serious colour', () => {
  const quiet = renderToString(createElement(ErrorState, { error: new ApiError(403, '/api/x') }));
  assert.ok(!quiet.includes('k-state-serious'));
  const loud = renderToString(createElement(ErrorState, { error: new ApiError(0, '/api/x') }));
  assert.ok(loud.includes('k-state-serious'));
  const css = readFileSync(fileURLToPath(new URL('../src/kit/kit.css', import.meta.url)), 'utf8');
  assert.ok(!/\.k-state-error \.k-state-title\s*\{[^}]*--serious/.test(css));
  assert.match(css, /\.k-state-serious \.k-state-title\s*\{[^}]*--serious/);
});

test('the kit sheet shows only real WatchTower actions and the sample story', () => {
  const src = readFileSync(fileURLToPath(new URL('../src/pages/KitSheet.tsx', import.meta.url)), 'utf8');
  for (const invented of ['Delete backup', 'Restore backup', 'Quark', 'automatically', 'Tell me when a crash']) {
    assert.ok(!src.includes(invented), `KitSheet must not contain "${invented}"`);
  }
  assert.ok(src.includes('Disable mod'), 'danger example is Disable mod');
  assert.ok(src.includes('I understand this jar is high world-risk'), 'world-risk confirm is shown');
  assert.ok(src.includes("2026-10-31T21:46:00Z"), 'sample clock is 21:46');
  assert.ok(/Create[^\n]*Crash reviewed/.test(src), 'Create row carries the reviewed crash');
});

test('meterPercent clamps and says null when unknown', () => {
  assert.equal(meterPercent(5, 0), null);
  assert.equal(meterPercent(150, 100), 100);
  assert.equal(meterPercent(-4, 100), 0);
  assert.equal(meterPercent(undefined, 10), null);
  assert.equal(meterPercent(5, null), null);
  assert.equal(meterPercent(NaN, 10), null);
  assert.equal(meterPercent(5, NaN), null);
  assert.equal(meterPercent(5, Infinity), null);
  assert.equal(meterPercent(5, -10), null);
  assert.equal(meterPercent(Infinity, 10), null);
  assert.equal(meterPercent(13.6, 14), (13.6 / 14) * 100);
});

test('formatVital prints each kind and admits when a value is missing', () => {
  assert.equal(formatVital('tps', 18.84), '18.8');
  assert.equal(formatVital('tps', 18.86), '18.9');
  assert.equal(formatVital('tps', -0.04), '0.0');
  assert.equal(formatVital('percent', -0.4), '0%');
  assert.equal(formatVital('mspt', 52.3), '52 ms');
  assert.equal(formatVital('mspt', 52.6), '53 ms');
  assert.equal(formatVital('players', 6.6), '7');
  assert.equal(formatVital('players', 6), '6');
  assert.equal(formatVital('heap', 13.64), '13.6 GB');
  assert.equal(formatVital('percent', 63.5), '64%');
  for (const kind of ['tps', 'mspt', 'players', 'heap', 'percent'] as const) {
    assert.equal(formatVital(kind, null), 'Not reported');
    assert.equal(formatVital(kind, undefined), 'Not reported');
    assert.equal(formatVital(kind, NaN), 'Not reported');
  }
});

const show = (id: string, now: number, s: ToastState, undo?: () => void) =>
  toastReducer(s, { type: 'show', toast: { id, text: id, undo }, now });
const ids = (s: ToastState) => s.items.map((t) => t.id);

test('toasts keep the newest three', () => {
  let s = EMPTY_TOASTS;
  for (const [i, id] of ['a', 'b', 'c', 'd'].entries()) s = show(id, i, s);
  assert.deepEqual(ids(s), ['b', 'c', 'd']);
});

test('a plain toast lives 6 s and an undoable one 10 s', () => {
  assert.equal(TOAST_LIFE_MS, 6000);
  assert.equal(TOAST_UNDO_LIFE_MS, 10000);
  assert.equal(toastLife({ id: 'a', text: 'a' }), 6000);
  assert.equal(toastLife({ id: 'a', text: 'a', undo: () => {} }), 10000);
  const s = show('u', 1000, show('p', 1000, EMPTY_TOASTS), () => {});
  assert.equal(s.items[0].expiresAt, 7000);
  assert.equal(s.items[1].expiresAt, 11000);
});

test('a toast expires on time and the others stay', () => {
  let s = show('a', 0, EMPTY_TOASTS);
  s = show('b', 4000, s);
  assert.equal(toastReducer(s, { type: 'expire', now: 5999 }).items.length, 2);
  assert.deepEqual(ids(toastReducer(s, { type: 'expire', now: 6000 })), ['b']);
  assert.deepEqual(ids(toastReducer(s, { type: 'expire', now: 10000 })), []);
});

test('dismiss removes one toast and leaves the others alone', () => {
  const s = show('b', 0, show('a', 0, EMPTY_TOASTS));
  assert.deepEqual(ids(toastReducer(s, { type: 'dismiss', id: 'a' })), ['b']);
  assert.deepEqual(ids(toastReducer(s, { type: 'dismiss', id: 'zzz' })), ['a', 'b']);
});

test('showing the same id again replaces it', () => {
  const s = show('a', 3000, show('a', 0, EMPTY_TOASTS));
  assert.equal(s.items.length, 1);
  assert.equal(s.items[0].expiresAt, 9000);
});

test('a held toast does not expire, and release restarts the clock', () => {
  let s = toastReducer(show('a', 0, EMPTY_TOASTS), { type: 'hold' });
  assert.equal(shouldTick(s), false);
  assert.deepEqual(ids(toastReducer(s, { type: 'expire', now: 99000 })), ['a']);
  s = toastReducer(s, { type: 'release', now: 20000 });
  assert.equal(shouldTick(s), true);
  assert.equal(s.items[0].expiresAt, 26000);
  assert.deepEqual(ids(toastReducer(s, { type: 'expire', now: 26000 })), []);
});

test('release gives an undoable toast its 10 s again', () => {
  const s = toastReducer(show('u', 0, EMPTY_TOASTS, () => {}), { type: 'release', now: 5000 });
  assert.equal(s.items[0].expiresAt, 15000);
});

test('dismissing a held toast clears the hold so the next toast still expires', () => {
  let s = toastReducer(show('a', 0, EMPTY_TOASTS), { type: 'hold' });
  s = toastReducer(s, { type: 'dismiss', id: 'a' });
  assert.equal(s.held, false);
  s = show('b', 1000, s);
  assert.equal(shouldTick(s), true);
  assert.deepEqual(ids(toastReducer(s, { type: 'expire', now: 7000 })), []);
});

test('hold on an empty list does nothing and an empty list never ticks', () => {
  assert.equal(toastReducer(EMPTY_TOASTS, { type: 'hold' }).held, false);
  assert.equal(shouldTick(EMPTY_TOASTS), false);
});

test('an unknown action leaves the state alone', () => {
  const s = show('a', 0, EMPTY_TOASTS);
  assert.equal(toastReducer(s, { type: 'nope' } as unknown as ToastAction), s);
});

test('the undo action survives in the toast', () => {
  let called = 0;
  const s = show('u', 0, EMPTY_TOASTS, () => { called += 1; });
  s.items[0].undo?.();
  assert.equal(called, 1);
});

test('extra: the new kit parts keep their accessibility hooks in source', () => {
  const dir = fileURLToPath(new URL('../src/kit/', import.meta.url));
  const disc = readFileSync(dir + 'Disclosure.tsx', 'utf8');
  assert.match(disc, /aria-expanded/);
  const toast = readFileSync(dir + 'Toast.tsx', 'utf8');
  assert.match(toast, /role="status"/);
  assert.match(toast, /aria-live="polite"/);
  assert.ok(!/\.focus\(/.test(toast), 'a toast never moves focus');
  const meter = readFileSync(dir + 'Meter.tsx', 'utf8');
  assert.match(meter, /aria-label=\{label\}/);
  for (const f of ['Vital.tsx', 'Meter.tsx', 'Toast.tsx', 'Disclosure.tsx']) {
    assert.ok(!/recharts/.test(readFileSync(dir + f, 'utf8')), `${f} must not pull Recharts`);
  }
});

// F1-5: kit primitives. Values come from the Concept 9 desktop boards (see f1-5-report.md).
const KIT_CSS = readFileSync(path.join(path.dirname(fileURLToPath(import.meta.url)), '../src/kit/kit.css'), 'utf8');

function rule(css: string, selector: string): string {
  const blocks = css.split('}');
  for (const block of blocks) {
    const open = block.indexOf('{');
    if (open < 0) continue;
    const head = block.slice(0, open).trim().split('\n').pop()?.trim() ?? '';
    if (head === selector) return block.slice(open + 1);
  }
  throw new Error(`missing rule ${selector}`);
}

test('tag has an ink tone', () => {
  assert.equal(toneColor('ink' as Tone), 'var(--ink)');
  assert.match(KIT_CSS, /\.k-tag-ink\s*\{[^}]*var\(--ink\)/);
});

test('buttons: 2px radius, 40px small, disabled primary has no opacity', () => {
  assert.match(rule(KIT_CSS, '.k-btn'), /border-radius:\s*var\(--radius-ctl\)/);
  assert.match(rule(KIT_CSS, '.k-btn-small'), /min-height:\s*40px/);
  const dis = KIT_CSS.match(/\.k-btn-primary:disabled\s*\{([^}]*)\}/);
  assert.ok(dis, 'missing primary disabled rule');
  assert.ok(!/opacity/.test(dis[1]));
  assert.match(dis[1], /var\(--s2\)/);
});

test('tag padding, meter track, segmented height, skeleton timing', () => {
  assert.match(rule(KIT_CSS, '.k-tag'), /padding:\s*2px 8px/);
  const track = rule(KIT_CSS, '.k-meter-track');
  assert.match(track, /height:\s*8px/);
  assert.ok(!/(^|[\s;])border\s*:/.test(track));
  assert.match(rule(KIT_CSS, '.k-seg-btn'), /min-height:\s*40px/);
  assert.match(KIT_CSS, /animation:\s*k-shim 1\.8s/);
  assert.match(rule(KIT_CSS, '.k-panel'), /overflow:\s*hidden/);
  assert.match(rule(KIT_CSS, '.k-table td'), /padding:\s*9px 10px 9px 0/);
});

test('selected filter chip is a faint fill with an ink border, not a solid block', () => {
  const sel = rule(KIT_CSS, ".k-chip[aria-pressed='true']");
  assert.match(sel, /rgb\(var\(--ink-rgb\) \/ 0?\.08\)/);
  assert.match(sel, /border-color:\s*var\(--ink\)/);
  assert.ok(!/background:\s*var\(--ink\)/.test(sel));
});

test('kit.css has no literal colour', () => {
  assert.ok(!/#[0-9a-fA-F]{3,8}\b/.test(KIT_CSS));
  assert.ok(!/rgba?\((?!var)/.test(KIT_CSS));
});

test('meterAxisLabels formats the age bar axis', async () => {
  const { meterAxisLabels } = await import('../src/kit/vitalFormat');
  assert.deepEqual(meterAxisLabels('03:00', '21:46', '03:00'), ['03:00 made', 'now 21:46', 'late 03:00']);
  assert.deepEqual(meterAxisLabels(), []);
  assert.deepEqual(meterAxisLabels(null, '21:46', undefined), ['now 21:46']);
});

test('detailsLine names the request and never the body', async () => {
  const { detailsLine } = await import('../src/kit/errorDetails');
  assert.equal(detailsLine(new ApiError(500, '/api/backups/scan', 'secret-token-123')), 'GET /api/backups/scan returned 500');
  const other = detailsLine(new Error('boom secret'));
  assert.ok(!other.includes('secret'));
  assert.ok(other.length > 0);
  assert.ok(!detailsLine(new ApiError(500, '/api/x', 'SECRETBODY')).includes('SECRETBODY'));
  const line = detailsLine(new ApiError(0, '/api/x'));
  assert.ok(!line.includes(String.fromCharCode(0x2013)) && !line.includes(String.fromCharCode(0x2014)) && !line.includes(String.fromCharCode(0x2192)));
});

import { Tip } from '../src/kit/Tip';

test('Tip renders its text once, as a tooltip the child points at with aria-describedby', () => {
  const html = renderToString(createElement(Tip, { text: 'Crashes, 1 crash, 8 reports to look at', children: createElement('a', { href: '/x' }, 'Crashes') }));
  const m = /aria-describedby="([^"]+)"/.exec(html);
  assert.ok(m, 'child has aria-describedby');
  assert.match(html, new RegExp(`id="${m![1]!.replace(/[:]/g, '\\:')}"[^>]*role="tooltip"|role="tooltip"[^>]*id="${m![1]!.replace(/[:]/g, '\\:')}"`));
  assert.equal(html.split('Crashes, 1 crash, 8 reports to look at').length - 1, 1);
});

test('Tip with describes=false leaves the child alone (it already has the same aria-label)', () => {
  const html = renderToString(createElement(Tip, { text: 'Issues, 5 open', describes: false, children: createElement('a', { href: '/x', 'aria-label': 'Issues, 5 open' }, 'Issues') }));
  assert.equal(html.includes('aria-describedby'), false);
});
