import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const css = readFileSync(new URL('../src/styles/tokens.css', import.meta.url), 'utf8');

const EXPECTED: Record<string, string> = {
  '--bg': '#0A0A0B',
  '--s1': '#121214',
  '--s2': '#18181B',
  '--ink': '#F4EFE4',
  '--body': '#D9D3C6',
  '--mute': '#A8A297',
  '--faint': '#8C877D',
  '--hair': 'rgba(244,239,228,0.14)',
  '--line': 'rgba(244,239,228,0.28)',
  '--amber': '#F5A524',
  '--amber-hover': '#FFC25C',
  '--needs': '#F2D24B',
  '--needs-line': 'rgba(242,210,75,0.55)',
  '--serious': '#FF7A6B',
  '--good': '#34D399',
  '--cream': '#F2ECDF',
  '--ch-tps': '#4FB286',
  '--ch-players': '#8C877D',
  '--ch-heap': '#7A8470',
  '--ch-cpu': '#B59A72',
  '--ch-disk': '#3F96A6',
  '--font-body': "'Inter Variable'",
  '--font-mono': "'JetBrains Mono Variable'",
  '--font-display': "'Archivo Variable'",
  '--font-wordmark': "'Bungee'",
};

function read(name: string): string | undefined {
  const m = css.match(new RegExp(String.raw`${name}\s*:\s*([^;]+);`));
  return m?.[1].trim();
}

for (const [name, value] of Object.entries(EXPECTED)) {
  test(`token ${name}`, () => {
    const got = read(name);
    assert.ok(got, `${name} missing`);
    assert.ok(got === value || got.startsWith(`${value},`), `${name} is ${got}, want ${value}`);
  });
}

// F1-2: themes, accents, contrast.
import { parseTokens, ratio } from './support/contrast';

const T = parseTokens(css);
const ACCENTS = ['amber', 'signal', 'teal', 'violet', 'rose', 'green', 'coral', 'slate'];

const MUST_OVERRIDE_IN_LIGHT = [
  '--bg', '--rail-bg', '--s1', '--s2', '--ink', '--body', '--mute', '--faint', '--hair', '--line', '--ink-rgb',
  '--needs', '--serious', '--good', '--needs-rgb', '--serious-rgb', '--good-rgb', '--needs-line',
  '--accent-ink', '--accent-rgb', '--ch-tps', '--ch-players', '--ch-heap', '--ch-cpu', '--ch-disk',
  '--act-crash', '--act-problem', '--act-change', '--act-server', '--act-player', '--act-command', '--act-backup',
  '--act-border', '--wash-disk-other', 'color-scheme',
];

test('first block is the dark :root and light overrides every surface, text and status token', () => {
  assert.ok(css.trimStart().startsWith(':root {'));
  for (const name of MUST_OVERRIDE_IN_LIGHT) {
    assert.ok(name in T.root, `${name} missing from :root`);
    assert.ok(name in T.light, `${name} missing from light`);
  }
  assert.equal(T.root['color-scheme'], 'dark');
  assert.equal(T.black['color-scheme'], 'dark');
  assert.equal(T.light['color-scheme'], 'light');
});

test('black theme is pure black with outlined panels', () => {
  assert.equal(T.black['--bg'], '#000000');
  assert.equal(T.black['--rail-bg'], '#000000');
  assert.equal(T.black['--s1'], '#000000');
  assert.equal(T.black['--boot-glow'], '#000000');
  assert.equal(T.black['--s2'], '#0E0E10');
  assert.equal(T.black['--hair'], 'rgba(244,239,228,0.26)');
  assert.equal(T.black['--line'], 'rgba(244,239,228,0.42)');
  // same ink and accent as dark: black must not override them
  for (const n of ['--ink', '--body', '--mute', '--amber', '--accent-ink']) assert.ok(!(n in T.black), n + ' overridden');
  // --line is a meaningful outline (inputs, dialogs): 3:1 on black once blended
  const hex = [244, 239, 228].map((v) => Math.round(v * 0.42).toString(16).padStart(2, '0')).join('');
  assert.ok(ratio('#' + hex, '#000000') >= 3);
  for (const n of ['--ink', '--body', '--mute', '--faint', '--needs', '--serious', '--good']) {
    assert.ok(ratio(T.root[n], '#000000') >= 4.5, n);
  }
});

const SPACING: Record<string, string> = {
  '--sp-gutter': '40px', '--sp-panel-x': '24px', '--sp-head-top': '22px', '--sp-body-top': '18px',
  '--sp-body-bottom': '22px', '--sp-body-big': '24px', '--sp-row-dense': '8px', '--sp-row': '14px',
  '--sp-row-link': '18px', '--sp-ctl-s': '12px', '--sp-ctl-m': '14px', '--sp-ctl-l': '20px',
  '--sp-gap-1': '6px', '--sp-gap-2': '8px', '--sp-gap-3': '12px', '--sp-gap-4': '16px',
};

test('spacing scale tokens exist with the board values', () => {
  for (const [n, v] of Object.entries(SPACING)) assert.equal(T.root[n], v, n);
});

const LIGHT_SURFACES = ['--bg', '--s1', '--s2', '--rail-bg'];

test('light text and status colours reach 4.5:1 on every light surface', () => {
  for (const fg of ['--ink', '--body', '--mute', '--faint', '--needs', '--serious', '--good']) {
    for (const bg of LIGHT_SURFACES) {
      const r = ratio(T.light[fg], T.light[bg]);
      assert.ok(r >= 4.5, `${fg} on ${bg} is ${r.toFixed(2)}`);
    }
  }
});

test('light accent ink reaches 4.5:1 on bg, s1 and rail', () => {
  for (const a of ACCENTS) {
    const ink = T.accents.light[a]['--accent-ink'];
    for (const bg of ['--bg', '--s1', '--rail-bg']) {
      const r = ratio(ink, T.light[bg]);
      assert.ok(r >= 4.5, `${a} ${ink} on ${bg} is ${r.toFixed(2)}`);
    }
  }
});

test('dark accent ink (the fill) reaches 4.5:1 on dark bg and s1', () => {
  for (const a of ACCENTS) {
    const ink = T.accents.dark[a]['--accent-ink'];
    for (const bg of ['--bg', '--s1']) {
      const r = ratio(ink, T.root[bg]);
      assert.ok(r >= 4.5, `${a} on ${bg} is ${r.toFixed(2)}`);
    }
  }
});

test('light chart and category tokens reach 3:1 on light s1', () => {
  const names = [
    '--ch-tps', '--ch-players', '--ch-heap', '--ch-cpu', '--ch-disk',
    '--act-crash', '--act-problem', '--act-change', '--act-server', '--act-border',
  ];
  for (const n of names) {
    const r = ratio(T.light[n], T.light['--s1']);
    assert.ok(r >= 3, `${n} is ${r.toFixed(2)}`);
  }
  for (const n of ['--ph-1', '--ph-2', '--ph-3', '--ph-4', '--ph-5']) {
    const r = ratio(T.root[n], T.light['--s1']);
    assert.ok(r >= 3, `${n} is ${r.toFixed(2)}`);
  }
});

test('--on-fill reaches 4.5:1 on every status and accent fill', () => {
  const on = T.root['--on-fill'];
  for (const n of ['--needs-fill', '--serious-fill', '--good-fill']) {
    assert.ok(ratio(on, T.root[n]) >= 4.5, n);
  }
  for (const a of ACCENTS) {
    for (const set of [T.accents.dark[a], T.accents.light[a]]) {
      assert.ok(ratio(on, set['--amber']) >= 4.5, a);
    }
  }
});

test('default amber hover is pinned and raw amber is not light text', () => {
  assert.equal(T.root['--amber-hover'], '#FFC25C');
  assert.equal(T.accents.dark.amber['--amber-hover'], '#FFC25C');
  assert.ok(ratio('#F5A524', T.light['--bg']) < 3);
});

test('every accent block in both themes lists amber, accent-ink and accent-rgb', () => {
  for (const a of ACCENTS) {
    for (const set of [T.accents.dark[a], T.accents.light[a]]) {
      assert.ok(set, `${a} block missing`);
      for (const n of ['--amber', '--accent-ink', '--accent-rgb']) assert.ok(set[n], `${a} lacks ${n}`);
    }
  }
});

test('tokens.css has no em or en dash', () => {
  assert.ok(!/[–—]/.test(css));
});

// F1-10: text that sits on an --ink fill needs its own token; --on-fill is dark in every theme and vanishes on light ink.
test('--on-ink reaches 4.5:1 on --ink in dark, black and light', () => {
  const dark = T.root['--on-ink'];
  assert.ok(dark, '--on-ink missing from :root');
  assert.ok(ratio(dark, T.root['--ink'] ?? '#F4EFE4') >= 4.5, 'dark');
  assert.ok(ratio(dark, T.black['--ink'] ?? T.root['--ink'] ?? '#F4EFE4') >= 4.5, 'black');
  assert.ok(T.light['--on-ink'], '--on-ink missing from light');
  assert.ok(ratio(T.light['--on-ink'], T.light['--ink']) >= 4.5, 'light');
});

test('light Mod and config change bars are not near black', () => {
  const r = ratio(T.light['--act-change'], '#000000');
  assert.ok(r >= 1.5 && r < 3, `--act-change ${T.light['--act-change']} is ${r.toFixed(2)} from black`);
  assert.ok(ratio(T.light['--act-change'], T.light['--s1']) >= 3);
});

const MARK_FACES = ['1t', '1l', '1r', '2t', '2l', '2r', '3t', '3l', '3r'].map((k) => `--mk-${k}`);

test('the logo mark has its own colours in both themes, and every light face shows on the light rail', () => {
  for (const n of MARK_FACES) {
    assert.ok(n in T.root, `${n} missing from :root`);
    assert.ok(n in T.light, `${n} missing from light`);
    const r = ratio(T.light[n], T.light['--rail-bg']);
    assert.ok(r >= 1.6, `${n} on the light rail is ${r.toFixed(2)}`);
  }
  assert.ok(ratio(T.light['--mk-2r'], T.light['--rail-bg']) >= 9, 'darkest face anchors the shape');
});
