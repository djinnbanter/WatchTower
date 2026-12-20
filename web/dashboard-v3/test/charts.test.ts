import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { createElement } from 'react';
import { renderToString } from 'react-dom/server';
import { build } from 'vite';
// @ts-expect-error plain .mjs script, no type declarations
import { firstLoadScripts } from '../scripts/check-size.mjs';
import { BarChart, ChartFrame, LineChart, useFirstDraw } from '../src/kit/charts/index';
import { ChartTable } from '../src/kit/charts/ChartTable';
import { AXIS, CHANNEL, axisCaption, axisFloor, budgetAria, domainLow, shouldAnimate } from '../src/kit/charts/theme';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const chartsIndex = path.join(root, 'src/kit/charts/index.ts').split(path.sep).join('/');

test('axisFloor lifts a tight band far from zero and leaves wide data at zero', () => {
  assert.equal(axisFloor([19.4, 19.6, 19.8]), 18);
  assert.equal(axisFloor([0, 41, 52]), 0);
  assert.equal(axisFloor([]), 0);
  assert.equal(axisFloor([30, 60]), 0);
  assert.equal(axisFloor([48, 49, 50], { minSpan: 4 }), 44);
});

test('axisCaption names the floor, and says nothing when the axis starts at zero', () => {
  assert.equal(axisCaption(18, 'TPS'), 'Axis starts at 18 TPS');
  assert.equal(axisCaption(0, 'TPS'), null);
});

test('domainLow: a pinned floor wins, negatives go auto, otherwise the data floor', () => {
  assert.equal(domainLow([19.4, 19.8]), 18);
  assert.equal(domainLow([19.4, 19.8], 17), 17);
  assert.equal(domainLow([0, 41, 52]), 0);
  assert.equal(domainLow([-3, 5]), 'auto');
  assert.equal(domainLow([-3, 5], 10), 10);
});

test('shouldAnimate: first draw only, never under reduced motion', () => {
  const a = [1, 2];
  const b = [1, 3];
  assert.equal(shouldAnimate({ reducedMotion: false, firstData: null, data: a, ended: false }), true);
  assert.equal(shouldAnimate({ reducedMotion: false, firstData: a, data: a, ended: false }), true);
  assert.equal(shouldAnimate({ reducedMotion: false, firstData: a, data: b, ended: false }), false);
  assert.equal(shouldAnimate({ reducedMotion: false, firstData: a, data: a, ended: true }), false);
  assert.equal(shouldAnimate({ reducedMotion: true, firstData: null, data: a, ended: false }), false);
});

test('shouldAnimate: an empty first render does not use up the first draw', () => {
  const empty: number[] = [];
  const loaded = [1, 2];
  assert.equal(shouldAnimate({ reducedMotion: false, firstData: null, data: empty, ended: false }), true);
  assert.equal(shouldAnimate({ reducedMotion: false, firstData: null, data: loaded, ended: false }), true);
});

test('budgetAria never doubles a full stop', () => {
  assert.equal(budgetAria('Tick time is 52 ms.', { label: '50 ms budget' }), 'Tick time is 52 ms. 50 ms budget.');
  assert.equal(budgetAria('Tick time is 52 ms', { label: '50 ms budget.' }), 'Tick time is 52 ms. 50 ms budget.');
});

test('the budget line is drawn in --mute', () => {
  assert.equal(AXIS.budget, 'var(--mute)');
});

test('every channel is a --ch token and none is a status colour', () => {
  const tokens = readFileSync(path.join(root, 'src/styles/tokens.css'), 'utf8');
  const banned = ['var(--amber)', 'var(--amber-hover)', 'var(--needs)', 'var(--serious)', 'var(--good)'];
  assert.deepEqual(Object.keys(CHANNEL).sort(), ['cpu', 'disk', 'heap', 'players', 'tps']);
  for (const [name, value] of Object.entries(CHANNEL)) {
    assert.equal(value, `var(--ch-${name})`);
    assert.match(tokens, new RegExp(`--ch-${name}:`));
    assert.ok(!banned.includes(value));
  }
});

const tableProps = {
  caption: 'TPS, last hour',
  columns: [
    { key: 't', header: 'Time' },
    { key: 'v', header: 'TPS', numeric: true },
  ],
  rows: [
    { t: '20:00', v: 19.8 },
    { t: '20:05', v: 19.4 },
  ],
};

test('ChartTable hides the table until asked, then shows real table markup', () => {
  const closed = renderToString(createElement(ChartTable, tableProps));
  assert.match(closed, /Show as table/);
  assert.ok(!closed.includes('<table'));
  const open = renderToString(createElement(ChartTable, { ...tableProps, defaultOpen: true }));
  assert.match(open, /<table/);
  assert.match(open, /<caption>TPS, last hour<\/caption>/);
  assert.match(open, /19\.4/);
});

test('the toggle points at the table it reveals', () => {
  const html = renderToString(createElement(ChartTable, { ...tableProps, defaultOpen: true }));
  const controls = /aria-controls="([^"]+)"/.exec(html);
  assert.ok(controls, 'aria-controls present');
  assert.ok(html.includes(`id="${controls[1]}"`));
});

test('a bar chart over a tight TPS band starts at a floor and says so', () => {
  const data = [
    { t: '20:00', tps: 19.8 },
    { t: '20:05', tps: 19.4 },
  ];
  const base = { data, x: 't', y: 'tps', channel: 'tps' as const, unit: 'TPS', ariaLabel: 'TPS per five minutes' };
  assert.match(renderToString(createElement(BarChart, base)), /Axis starts at 18 TPS/);
  assert.match(renderToString(createElement(BarChart, { ...base, floor: 17 })), /Axis starts at 17 TPS/);
  const wide = renderToString(createElement(BarChart, { ...base, data: [{ t: 'a', tps: 0 }, { t: 'b', tps: 41 }] }));
  assert.ok(!wide.includes('Axis starts'));
});

test('the table names the x column with xLabel', () => {
  const html = renderToString(
    createElement(BarChart, {
      data: [{ t: '20:00', tps: 19.8 }],
      x: 't',
      xLabel: 'Time',
      y: 'tps',
      channel: 'tps',
      unit: 'TPS',
      ariaLabel: 'TPS',
    }),
  );
  assert.ok(html.includes('Show as table'));
  const open = renderToString(createElement(ChartTable, { ...tableProps, defaultOpen: true }));
  assert.match(open, />Time</);
});

async function probeBuild(entrySource: string) {
  const dir = mkdtempSync(path.join(tmpdir(), 'wt-probe-'));
  try {
    writeFileSync(
      path.join(dir, 'index.html'),
      '<!doctype html><html><body><div id="root"></div><script type="module" src="./entry.ts"></script></body></html>',
    );
    writeFileSync(path.join(dir, 'entry.ts'), entrySource.replaceAll('__CHARTS__', chartsIndex));
    const out = path.join(dir, 'out');
    mkdirSync(out);
    await build({
      root: dir,
      configFile: path.join(root, 'vite.config.ts'),
      logLevel: 'silent',
      resolve: { alias: [{ find: /^(react|react-dom|wouter)(\/.*)?$/, replacement: path.join(root, 'node_modules') + '/$1$2' }] },
      build: { outDir: out, emptyOutDir: true, rollupOptions: { input: path.join(dir, 'index.html') } },
    });
    const first = [...(firstLoadScripts(out) as Set<string>)];
    const hasRecharts = (name: string) => readFileSync(path.join(out, name), 'utf8').includes('recharts-');
    const firstWithRecharts = first.filter((n) => hasRecharts(n));
    const assets = readdirSync(path.join(out, 'assets'));
    return { first, firstWithRecharts, assets };
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

test('a page that lazy-loads charts keeps Recharts out of first load', { timeout: 180_000 }, async () => {
  const { first, firstWithRecharts, assets } = await probeBuild(
    `const load = () => import('__CHARTS__');\nconsole.log(load);\n`,
  );
  assert.ok(first.length > 0);
  assert.deepEqual(firstWithRecharts, []);
  assert.deepEqual(first.filter((n) => /vendor-charts/.test(n)), []);
  assert.ok(assets.some((n) => /^vendor-charts/.test(n)), 'vendor-charts chunk exists');
});

test('the detector fires when the entry imports charts statically', { timeout: 180_000 }, async () => {
  const { firstWithRecharts } = await probeBuild(`import { LineChart } from '__CHARTS__';\nconsole.log(LineChart);\n`);
  assert.ok(firstWithRecharts.length > 0);
});

test('an entry that uses wouter and lazy-loads charts keeps vendor-charts out of first load', { timeout: 180_000 }, async () => {
  const { first, firstWithRecharts, assets } = await probeBuild(
    `import { useLocation } from 'wouter';\nconst load = () => import('__CHARTS__');\nconsole.log(useLocation, load);\n`,
  );
  assert.deepEqual(first.filter((n) => /vendor-charts/.test(n)), []);
  assert.deepEqual(firstWithRecharts, []);
  assert.ok(assets.some((n) => /^vendor-charts/.test(n)), 'vendor-charts chunk exists');
});

test('Stage 5 kit chart exports: ChartFrame, useFirstDraw, LineChart multi-series + animate=false, BarChart stacked + barColor', () => {
  assert.equal(typeof ChartFrame, 'function');
  assert.equal(typeof useFirstDraw, 'function');

  const multiLine = renderToString(
    createElement(LineChart, {
      data: [
        { t: '21:40', write: 18.2, read: 4.1 },
        { t: '21:45', write: 21.0, read: 5.5 },
      ],
      x: 't',
      xLabel: 'Time',
      y: 'write',
      channel: 'disk',
      unit: 'MB/s',
      ariaLabel: 'Disk read and write',
      animate: false,
      showTooltip: true,
      series: [
        { key: 'write', label: 'Writes (MB/s)', color: 'var(--ch-disk)' },
        { key: 'read', label: 'Reads (MB/s)', color: 'var(--mute)', dotted: true },
      ],
    }),
  );
  assert.match(multiLine, /role="img"/);
  assert.match(multiLine, /Show as table/);

  const stackedBar = renderToString(
    createElement(BarChart, {
      data: [
        { label: 'Boot 1', construct: 6.2, registry_freeze: 8.1, server_start: 4.5 },
        { label: 'Boot 2', construct: 7.0, registry_freeze: 9.0, server_start: 5.0 },
      ],
      x: 'label',
      xLabel: 'Boot',
      y: 'construct',
      channel: 'tps',
      unit: 's',
      ariaLabel: 'Last 12 starts',
      animate: false,
      showTooltip: true,
      series: [
        { key: 'construct', label: 'Construct', color: 'var(--ch-tps)', stackId: 'boot', activeKey: 'construct' },
        { key: 'registry_freeze', label: 'Registry', color: 'var(--ch-heap)', stackId: 'boot' },
        { key: 'server_start', label: 'Server start', color: 'var(--ch-cpu)', stackId: 'boot' },
      ],
      onBarClick: () => {},
    }),
  );
  assert.match(stackedBar, /role="img"/);

  const coloredBar = renderToString(
    createElement(BarChart, {
      data: [
        { t: '21:40', mspt: 38 },
        { t: '21:45', mspt: 55 },
      ],
      x: 't',
      y: 'mspt',
      channel: 'tps',
      unit: 'ms',
      ariaLabel: 'Tick time',
      animate: false,
      barColor: (row) => (Number(row.mspt) > 50 ? 'var(--needs)' : 'var(--ch-tps)'),
    }),
  );
  assert.match(coloredBar, /role="img"/);
});

// F1-9: charts read tokens, so both themes work with no JS theme object.
import { CURSOR, TOOLTIP } from '../src/kit/charts/theme';
import { parseTokens, ratio } from './support/contrast';

const tokenString = /^(var\(--[a-z0-9-]+\)|rgb\(var\(--[a-z0-9-]+\) \/ [0-9.]+\))$/;
const tokensCss = readFileSync(path.join(root, 'src/styles/tokens.css'), 'utf8');

test('every colour string the chart theme produces is a token reference, never a hex', () => {
  const strings: string[] = [
    ...Object.values(CHANNEL),
    AXIS.tick.fill,
    AXIS.grid,
    AXIS.baseline,
    AXIS.budget,
    TOOLTIP.background,
    TOOLTIP.color,
    CURSOR.line.stroke,
    CURSOR.bar.fill,
  ];
  for (const s of strings) assert.match(s, tokenString, s);
  assert.match(TOOLTIP.border, /^1px solid var\(--[a-z-]+\)$/);
});

test('CHANNEL keys are unchanged', () => {
  assert.deepEqual(Object.keys(CHANNEL), ['tps', 'players', 'heap', 'cpu', 'disk']);
});

test('tooltip surface is --s2 with a --line border', () => {
  assert.equal(TOOLTIP.background, 'var(--s2)');
  assert.equal(TOOLTIP.border, '1px solid var(--line)');
});

test('channel colours meet 3:1 on --s1 in dark and light, and differ from each other', () => {
  const T = parseTokens(tokensCss);
  const names = Object.values(CHANNEL).map((v) => v.slice(4, -1));
  for (const n of names) {
    assert.ok(ratio(T.root[n], T.root['--s1']) >= 3, `dark ${n}`);
    assert.ok(ratio(T.light[n], T.light['--s1']) >= 3, `light ${n}`);
  }
  for (const set of [T.root, T.light]) {
    const hexes = names.map((n) => set[n].toLowerCase());
    assert.equal(new Set(hexes).size, hexes.length);
  }
});
