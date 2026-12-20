import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  ACCENT_CHOICES,
  FONT_CHOICES,
  THEME_CHOICES,
  appearanceAttrs,
  fontAttr,
  normalizeAccent,
  normalizeFont,
  normalizeTheme,
  pickAppearance,
  resolveTheme,
} from '../src/app/appearance';

const JAVA_THEMES = ['light', 'dark', 'black', 'system'];
const JAVA_ACCENTS = ['signal', 'amber', 'teal', 'violet', 'rose', 'green', 'coral', 'slate'];

test('normalizeTheme accepts exactly the Java set', () => {
  for (const t of JAVA_THEMES) assert.equal(normalizeTheme(t), t);
  for (const bad of ['Light', ' dark', '', undefined, null, 'blue', 4]) {
    assert.equal(normalizeTheme(bad), undefined);
  }
});

test('normalizeAccent accepts exactly the Java set', () => {
  for (const a of JAVA_ACCENTS) assert.equal(normalizeAccent(a), a);
  for (const bad of ['Amber', ' teal', '', undefined, null, 'blue', 7]) {
    assert.equal(normalizeAccent(bad), undefined);
  }
});

test('resolveTheme', () => {
  assert.equal(resolveTheme('system', true), 'light');
  assert.equal(resolveTheme('system', false), 'dark');
  for (const flag of [true, false]) {
    assert.equal(resolveTheme('dark', flag), 'dark');
    assert.equal(resolveTheme('black', flag), 'black');
    assert.equal(resolveTheme('light', flag), 'light');
  }
});

test('pickAppearance order: session, cache, default', () => {
  assert.deepEqual(pickAppearance({ session: { theme: 'light', accent: 'teal' }, cache: { theme: 'black', accent: 'rose' } }), {
    theme: 'light',
    accent: 'teal',
    font: 'watchtower',
    spacing: 'normal',
    motion: 'system',
    density: 'comfortable',
  });
  assert.deepEqual(pickAppearance({ session: { theme: 'nope', accent: undefined }, cache: { theme: 'black', accent: 'rose' } }), {
    theme: 'black',
    accent: 'rose',
    font: 'watchtower',
    spacing: 'normal',
    motion: 'system',
    density: 'comfortable',
  });
  assert.deepEqual(pickAppearance({ session: undefined, cache: undefined }), { theme: 'dark', accent: 'amber', font: 'watchtower', spacing: 'normal', motion: 'system', density: 'comfortable' });
  assert.deepEqual(pickAppearance({ session: { theme: 'system' }, cache: { accent: 'slate' } }), {
    theme: 'system',
    accent: 'slate',
    font: 'watchtower',
    spacing: 'normal',
    motion: 'system',
    density: 'comfortable',
  });
});

test('appearanceAttrs for every theme and accent', () => {
  for (const theme of JAVA_THEMES as Array<'light' | 'dark' | 'black' | 'system'>) {
    for (const accent of JAVA_ACCENTS as Array<'amber'>) {
      for (const flag of [true, false]) {
        const got = appearanceAttrs(theme, accent, flag);
        assert.equal(got['data-accent'], accent);
        assert.equal(got['data-theme'], resolveTheme(theme, flag));
      }
    }
  }
});

test('THEME_CHOICES follow the Account board', () => {
  assert.deepEqual(
    THEME_CHOICES.map((t) => t.id),
    ['dark', 'black', 'light', 'system'],
  );
  const by = Object.fromEntries(THEME_CHOICES.map((t) => [t.id, t]));
  assert.equal(by.dark.sub, 'The default');
  assert.equal(by.black.sub, 'Pure black, for OLED screens');
  assert.equal(by.light.sub, 'For bright rooms');
  assert.equal(by.system.sub, 'Follows your computer');
  assert.equal(by.dark.setupSub, 'Slate grey');
  assert.equal(by.black.setupSub, 'For OLED screens');
  assert.equal(by.light.setupSub, 'Paper white');
  assert.equal(by.system.setupSub, 'Match my computer');
  assert.deepEqual([by.black.previewBg, by.black.previewCard, by.black.previewInk], ['#000000', '#0E0E0F', '#F4EFE4']);
  assert.deepEqual([by.light.previewBg, by.light.previewCard, by.light.previewInk], ['#F2ECDF', '#FFFFFF', '#0A0A0B']);
  assert.equal(by.system.previewBg, 'linear-gradient(90deg, #121214 50%, #F2ECDF 50%)');
});

test('ACCENT_CHOICES ids and hexes follow the Account board', () => {
  assert.deepEqual(ACCENT_CHOICES.map((a) => a.id).sort(), [...JAVA_ACCENTS].sort());
  const hex = Object.fromEntries(ACCENT_CHOICES.map((a) => [a.id, a.hex]));
  assert.deepEqual(hex, {
    amber: '#F5A524',
    signal: '#4C8DFF',
    teal: '#2DD4BF',
    violet: '#A78BFA',
    rose: '#FB7185',
    green: '#4ADE80',
    coral: '#FB923C',
    slate: '#94A3B8',
  });
});

// Audit M2: the swatch hexes in appearance.ts are copies; they must equal the dark accent block in tokens.css.
test('each accent swatch hex equals --accent-ink of that accent in the dark token block', async () => {
  const { readFileSync } = await import('node:fs');
  const { parseTokens } = await import('./support/contrast');
  const T = parseTokens(readFileSync(new URL('../src/styles/tokens.css', import.meta.url), 'utf8'));
  for (const a of ACCENT_CHOICES) {
    assert.equal(a.hex.toUpperCase(), String(T.accents.dark[a.id]['--accent-ink']).toUpperCase(), `${a.id} swatch drifted from tokens.css`);
  }
});

const FONTS = ['watchtower', 'system', 'atkinson', 'opendyslexic'];

test('normalizeFont accepts exactly the four fonts and falls back to the default', () => {
  for (const f of FONTS) assert.equal(normalizeFont(f), f);
  for (const bad of ['Inter', 'OpenDyslexic', ' atkinson', '', undefined, null, 3]) {
    assert.equal(normalizeFont(bad), undefined);
    assert.equal(fontAttr(bad), 'watchtower');
  }
});

test('FONT_CHOICES list the four fonts, default first, each with a sample line', () => {
  assert.deepEqual(FONT_CHOICES.map((f) => f.id), FONTS);
  for (const f of FONT_CHOICES) assert.ok(f.sample.length > 10 && f.label && f.sub, f.id);
});

test('pickAppearance font order: session, cache, default; unknown values fall through', () => {
  assert.equal(pickAppearance({ session: { font: 'atkinson' }, cache: { font: 'system' } }).font, 'atkinson');
  assert.equal(pickAppearance({ session: { font: 'comic' }, cache: { font: 'system' } }).font, 'system');
  assert.equal(pickAppearance({ session: undefined, cache: undefined }).font, 'watchtower');
  assert.equal(pickAppearance({ session: { font: 7 }, cache: { font: null } }).font, 'watchtower');
});

test('font CSS: data-font swaps --font-body only, never the wordmark; each face file loads on its own', async () => {
  const { readFileSync } = await import('node:fs');
  const read = (f: string) => readFileSync(new URL('../src/styles/' + f, import.meta.url), 'utf8');
  const choice = read('font-choice.css');
  assert.ok(!choice.includes('--font-wordmark:'), 'font-choice.css must not touch the wordmark');
  assert.ok(!choice.includes('@font-face'), 'font faces live in their own files');
  for (const id of ['system', 'atkinson', 'opendyslexic']) assert.match(choice, new RegExp("html\\[data-font='" + id + "'\\]\\s*\\{[^}]*--font-body"));
  assert.match(choice, /data-font='opendyslexic'\][^}]*--font-display/);
  assert.ok(!read('fonts.css').match(/Atkinson|OpenDyslexic/), 'fonts.css must not load the optional fonts');
  assert.match(read('font-atkinson.css'), /font-family: 'Atkinson Hyperlegible'/);
  assert.match(read('font-opendyslexic.css'), /font-family: 'OpenDyslexic'/);
  for (const f of ['font-atkinson.css', 'font-opendyslexic.css']) assert.ok(!/http/i.test(read(f)), f + ' is self hosted');
  const tokens = read('tokens.css');
  assert.match(tokens, /--font-wordmark: 'Bungee'/);
});

// Display settings: spacing, motion, row height.
import { DENSITY_CHOICES, MOTION_CHOICES, SPACING_CHOICES, normalizeDensity, normalizeMotion, normalizeSpacing } from '../src/app/appearance';
import { readAppearance, writeAppearance } from '../src/app/appearanceCache';
import { motionReduced } from '../src/app/motion';
import { appearanceBody, densityChoice, motionChoice, sessionWithAppearance, spacingChoice } from '../src/pages/settings/accountView';
import { readFileSync } from 'node:fs';

test('the three display normalizers fall back to the defaults', () => {
  for (const bad of [undefined, null, '', 'Roomy', 'huge', 3]) {
    assert.equal(normalizeSpacing(bad), 'normal');
    assert.equal(normalizeMotion(bad), 'system');
    assert.equal(normalizeDensity(bad), 'comfortable');
  }
  assert.equal(normalizeSpacing('roomy'), 'roomy');
  assert.equal(normalizeMotion('reduce'), 'reduce');
  assert.equal(normalizeDensity('compact'), 'compact');
  assert.deepEqual(SPACING_CHOICES.map((c) => c.id), ['normal', 'roomy']);
  assert.deepEqual(MOTION_CHOICES.map((c) => c.id), ['system', 'reduce']);
  assert.deepEqual(DENSITY_CHOICES.map((c) => c.id), ['comfortable', 'compact']);
});

test('the account wins over the browser cache; an old server leaves the cache or the default', () => {
  const cache = { theme: 'dark', accent: 'amber', spacing: 'roomy', motion: 'reduce', density: 'compact' };
  assert.deepEqual(pickAppearance({ session: { theme: 'light', accent: 'teal', spacing: 'normal', motion: 'system', density: 'comfortable' }, cache }), {
    theme: 'light', accent: 'teal', font: 'watchtower', spacing: 'normal', motion: 'system', density: 'comfortable',
  });
  const painted = pickAppearance({ session: undefined, cache });
  assert.deepEqual([painted.spacing, painted.motion, painted.density], ['roomy', 'reduce', 'compact']);
  const old = pickAppearance({ session: { theme: 'light', accent: 'teal' }, cache: undefined });
  assert.deepEqual([old.spacing, old.motion, old.density], ['normal', 'system', 'comfortable']);
});

test('the browser cache keeps the three for the first paint', () => {
  const mem: Record<string, string> = {};
  const store = { getItem: (k: string) => mem[k] ?? null, setItem: (k: string, v: string) => void (mem[k] = v) };
  writeAppearance(store, { theme: 'dark', accent: 'amber', spacing: 'roomy', motion: 'reduce', density: 'compact' });
  assert.deepEqual(readAppearance(store), { theme: 'dark', accent: 'amber', spacing: 'roomy', motion: 'reduce', density: 'compact' });
  assert.deepEqual(readAppearance({ getItem: () => JSON.stringify({ spacing: 'nope', theme: 'dark' }), setItem: () => {} }), { theme: 'dark', accent: undefined, spacing: 'normal' });
});

test('the panel body carries only known display values, and the session keeps what the server returns', () => {
  assert.deepEqual(appearanceBody({ spacing: 'roomy' }), { spacing: 'roomy' });
  assert.deepEqual(appearanceBody({ motion: 'reduce', density: 'compact' }), { motion: 'reduce', density: 'compact' });
  assert.equal(appearanceBody({ spacing: 'huge' as never }), null);
  const base = { username: 'a' } as never;
  const next = sessionWithAppearance(base, { ok: true, ui_spacing: 'roomy', ui_motion: 'reduce', ui_density: 'compact' });
  assert.deepEqual([spacingChoice(next), motionChoice(next), densityChoice(next)], ['roomy', 'reduce', 'compact']);
  const cleared = sessionWithAppearance(next, { ok: true });
  assert.deepEqual([spacingChoice(cleared), motionChoice(cleared), densityChoice(cleared)], ['normal', 'system', 'comfortable']);
});

test('reduced motion is read from the account or from the computer', () => {
  assert.equal(motionReduced({ getAttribute: (n: string) => (n === 'data-motion' ? 'reduce' : null) }), true);
  assert.equal(motionReduced({ getAttribute: () => 'system' }), false);
});

test('the provider sets the three data attributes, and the CSS answers each one', () => {
  const provider = readFileSync(new URL('../src/app/AppearanceProvider.tsx', import.meta.url), 'utf8');
  for (const a of ["'data-spacing'", "'data-motion'", "'data-density'"]) assert.ok(provider.includes(a), a);
  const base = readFileSync(new URL('../src/styles/base.css', import.meta.url), 'utf8');
  assert.ok(/\[data-spacing='roomy'\][^}]*--lh-long: 1\.75/.test(base));
  assert.ok(base.includes("[data-motion='reduce']") && base.includes('--motion: 0'));
  assert.ok(base.includes("[data-density='compact']"));
  // The panel draws the Appearance rows; the three display rows sit under Font.
  const account = readFileSync(new URL('../src/pages/settings/AccountPanels.tsx', import.meta.url), 'utf8');
  assert.ok(account.includes('<AppearanceRows ui={ui} />'));
  assert.equal(/draftChoice/.test(account), false, 'no layout drafts left');
  const panel = readFileSync(new URL('../src/pages/settings/appearance/AppearanceRows.tsx', import.meta.url), 'utf8');
  assert.ok(panel.indexOf('GROUPS.reading') > panel.indexOf('label="Font"'), 'under Font');
  for (const c of ['<SpacingControl ', '<MotionControl ', '<DensityControl ']) assert.equal(panel.split(c).length - 1, 1, c);
  const parts = readFileSync(new URL('../src/pages/settings/appearance/parts.tsx', import.meta.url), 'utf8');
  // Line spacing, Motion, Row height, and Time zone: one control for all four.
  assert.equal((parts.match(/<Segmented /g) ?? []).length, 4);
});
