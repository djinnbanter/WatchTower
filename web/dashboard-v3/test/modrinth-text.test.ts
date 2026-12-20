import assert from 'node:assert/strict';
import { test } from 'node:test';
import { MOCK_MODRINTH_BODIES } from '../scripts/mock-mods-data';
import { aboutLines, parseModrinthText } from '../src/pages/mods/modrinthText';

const plain = (md: string) => parseModrinthText(md).map((b) => b.spans.map((s) => s.text).join(''));

const flat = (md: string, images = true) => parseModrinthText(md, { images }).flatMap((b) => b.spans);

test('an image is an image node with images on and "Image: alt" text with images off', () => {
  const md = '![banner](https://cdn.modrinth.com/x.png)';
  assert.deepEqual(flat(md), [{ text: 'banner', img: 'https://cdn.modrinth.com/x.png' }]);
  assert.deepEqual(flat(md, false), [{ text: 'Image: banner' }]);
  assert.deepEqual(parseModrinthText(md).map((b) => b.spans), [[{ text: 'Image: banner' }]], 'images are off by default');
});

test('an img tag reads the same as Markdown', () => {
  const md = '<img src="https://i.imgur.com/a.png" alt="b">';
  assert.deepEqual(flat(md), [{ text: 'b', img: 'https://i.imgur.com/a.png' }]);
  assert.deepEqual(flat(md, false), [{ text: 'Image: b' }]);
});

test('http, data and javascript image sources are dropped', () => {
  for (const src of ['http://x.example/a.png', 'data:image/png;base64,AAAA', 'javascript:alert(1)', '//x.example/a.png']) {
    assert.deepEqual(parseModrinthText(`![x](${src})`, { images: true }), [], src);
    assert.deepEqual(parseModrinthText(`<img src="${src}">`, { images: true }), [], src);
  }
});

test('a badge link is an image inside a link', () => {
  const [s] = flat('[![build](https://img.shields.io/b.svg)](https://example.com/ci)');
  assert.deepEqual(s, { text: 'build', img: 'https://img.shields.io/b.svg', href: 'https://example.com/ci' });
  assert.deepEqual(flat('[![build](https://img.shields.io/b.svg)](https://example.com/ci)', false), [{ text: 'Image: build', href: 'https://example.com/ci' }]);
});

test('a YouTube iframe becomes a watch link, other iframes link to their https address', () => {
  assert.deepEqual(flat('<iframe src="https://www.youtube.com/embed/abc_123-X" width="560"></iframe>'), [{ text: 'Watch on YouTube', href: 'https://www.youtube.com/watch?v=abc_123-X' }]);
  assert.deepEqual(flat('<iframe src="https://www.youtube-nocookie.com/embed/abc123"></iframe>'), [{ text: 'Watch on YouTube', href: 'https://www.youtube.com/watch?v=abc123' }]);
  assert.deepEqual(flat('<iframe src="https://player.vimeo.com/video/1"></iframe>'), [{ text: 'Open embedded content', href: 'https://player.vimeo.com/video/1' }]);
});

test('an iframe with a javascript, data or http source is dropped and nothing becomes a link', () => {
  for (const src of ['javascript:alert(1)', 'data:text/html,<b>x</b>', 'http://x.example/v']) {
    const spans = flat(`<iframe src="${src}"></iframe>`);
    assert.deepEqual(spans, [], src);
  }
  assert.deepEqual(flat('[click](data:text/html,x) and [me](javascript:alert(1))').filter((s) => s.href), []);
  assert.deepEqual(flat('<a href="javascript:alert(1)">go</a>').filter((s) => s.href), []);
});

test('a table becomes a table block', () => {
  const [t] = parseModrinthText('| A | B |\n| --- | --- |\n| 1 | **two** |\n| 3 | 4 |');
  assert.equal(t!.type, 'table');
  assert.equal(t!.head!.length, 2);
  assert.equal(t!.rows!.length, 2);
  assert.deepEqual(t!.rows![0]![1], [{ text: 'two', bold: true }]);
});

test('fenced code is a code block, with its lines kept', () => {
  const [c] = parseModrinthText('```toml\n[kinetics]\nx = 1\n```');
  assert.equal(c!.type, 'code');
  assert.equal(c!.code, '[kinetics]\nx = 1');
});

test('quotes, rules, nested lists and centre wrappers are kept', () => {
  const blocks = parseModrinthText('> wise words\n---\n- one\n  - nested\n<center>Middle</center>\n<p align="center">Para</p>');
  assert.deepEqual(blocks.map((b) => b.type), ['quote', 'hr', 'li', 'li', 'p', 'p']);
  assert.equal(blocks[2]!.depth, 0);
  assert.equal(blocks[3]!.depth, 1);
  assert.equal(blocks[4]!.spans[0]!.text, 'Middle');
});

test('other html tags keep their text; a script tag is never run', () => {
  assert.deepEqual(plain('<p>Hello <b>there</b></p>'), ['Hello there']);
  assert.deepEqual(plain('<!-- note -->Text'), ['Text']);
  assert.deepEqual(plain('<script>alert(1)</script>'), ['alert(1)']);
});

test('an https link keeps its address; other schemes become plain text', () => {
  const [p] = parseModrinthText('See the [wiki](https://x.example/wiki) now.');
  assert.deepEqual(p!.spans, [
    { text: 'See the ' },
    { text: 'wiki', href: 'https://x.example/wiki' },
    { text: ' now.' },
  ]);
  const [bad] = parseModrinthText('Click [here](javascript:alert(1)).');
  assert.ok(bad!.spans.every((s) => !s.href));
  assert.equal(bad!.spans.map((s) => s.text).join(''), 'Click here.');
  const [http] = parseModrinthText('[old](http://x.example)');
  assert.ok(http!.spans.every((s) => !s.href), 'plain http is not linked');
});

test('headings, bullets, numbered items, bold and italic map to blocks and spans', () => {
  const blocks = parseModrinthText('## Features\n- **Fast** and *calm*\n1. First\nPlain text');
  assert.deepEqual(blocks.map((b) => b.type), ['h', 'li', 'li', 'p']);
  assert.deepEqual(blocks[1]!.spans, [
    { text: 'Fast', bold: true },
    { text: ' and ' },
    { text: 'calm', italic: true },
  ]);
  assert.equal(blocks[0]!.spans[0]!.text, 'Features');
});

test('empty lines are dropped and entities are decoded', () => {
  assert.deepEqual(plain('\n\nTom &amp; Jerry'), ['Tom & Jerry']);
});

test('a 400-line body parses in under 50 ms', () => {
  const md = Array.from({ length: 400 }, (_, i) => `- Item ${i} with **bold**, *it* and [a link](https://x.example/${i}) <b>tag</b>`).join('\n');
  const t = performance.now();
  const blocks = parseModrinthText(md);
  assert.equal(blocks.length, 400);
  assert.ok(performance.now() - t < 50);
});

test('about shows the first six lines and says how many are left', () => {
  const blocks = parseModrinthText(Array.from({ length: 10 }, (_, i) => `Line ${i}`).join('\n'));
  const a = aboutLines(blocks, false);
  assert.equal(a.shown.length, 6);
  assert.equal(a.hidden, 4);
  assert.equal(aboutLines(blocks, true).shown.length, 10);
  assert.equal(aboutLines(blocks.slice(0, 3), false).hidden, 0);
});

test('the mock body for Create has a banner, badges, a table, a YouTube link and a code block', () => {
  const on = parseModrinthText(MOCK_MODRINTH_BODIES.create!, { images: true });
  const spans = on.flatMap((b) => b.spans);
  assert.ok(on.some((b) => b.type === 'h'));
  assert.ok(on.some((b) => b.type === 'li'));
  assert.ok(on.some((b) => b.type === 'table'));
  assert.ok(on.some((b) => b.type === 'code'));
  assert.ok(spans.some((s) => s.img && !s.href), 'banner');
  assert.ok(spans.filter((s) => s.img && s.href).length >= 2, 'badges');
  assert.ok(spans.some((s) => s.text === 'Watch on YouTube' && s.href));
  assert.ok(!parseModrinthText(MOCK_MODRINTH_BODIES.create!).flatMap((b) => b.spans).some((s) => s.img), 'no image with lookup off');
});

test('the mod list no longer carries the page text, and the lookup switch still reads', async () => {
  const { readFileSync } = await import('node:fs');
  const { buildModsWorkspace } = await import('../src/pages/mods/view');
  const read = (n: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${n}`, import.meta.url), 'utf8'));
  const ops = read('ops-cache.json');
  assert.ok(!ops.modrinth_scan.mods.some((m: Record<string, unknown>) => 'modrinth_body' in m), 'the polled mocks hold no page text');
  assert.equal(buildModsWorkspace({ ops, modrinthStatus: read('modrinth-status.json') }).modrinthLookupOn, true);
});

test('aboutTextState: loading, text, fallback, plain', async () => {
  const { aboutTextState } = await import('../src/pages/mods/detailView');
  assert.equal(aboutTextState({ isPending: true, isError: false }), 'loading');
  assert.equal(aboutTextState({ isPending: false, isError: false, body: '## Hello\nText.' }), 'text');
  assert.equal(aboutTextState({ isPending: false, isError: false, body: null }), 'plain');
  assert.equal(aboutTextState({ isPending: false, isError: false, body: '   ' }), 'plain');
  assert.equal(aboutTextState({ isPending: false, isError: true }), 'fallback');
});

// Best of three runs: a busy machine (the gate runs many checks at once) can stall one run, but the
// old quadratic parser took 340-580 ms on every run, so the same 50 ms budget still catches it.
// Each run gets a fresh string so the parse cache cannot answer it.
const bestOfThree = (make: () => string): number => {
  let best = Infinity;
  for (let i = 0; i < 3; i++) {
    const md = make() + ' '.repeat(i);
    const t = performance.now();
    parseModrinthText(md, { images: true });
    best = Math.min(best, performance.now() - t);
  }
  return best;
};

test('hostile 20,000-character lines parse in well under a second each', () => {
  const inputs: Array<[string, () => string]> = [
    ['![', () => '!['.repeat(10_000)],
    ['[![', () => '[!['.repeat(6_600)],
    ['[', () => '['.repeat(20_000)],
    ['<a ', () => '<a '.repeat(6_600)],
    ['<', () => '<'.repeat(20_000)],
    ['many long lines', () => Array.from({ length: 20 }, () => '[!['.repeat(330)).join('\n')],
  ];
  for (const [name, make] of inputs) {
    const ms = bestOfThree(make);
    assert.ok(ms < 50, `${name} took ${ms.toFixed(1)} ms`);
  }
});
