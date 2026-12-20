import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { after, test } from 'node:test';
// @ts-expect-error plain .mjs script, no type declarations
import { measureDist } from '../scripts/check-size.mjs';

const dirs: string[] = [];
after(() => {
  for (const d of dirs) rmSync(d, { recursive: true, force: true });
});

function noise(bytes: number): string {
  return randomBytes(bytes).toString('base64');
}

function fakeDist(entryBytes: number, lazyBytes = 300_000) {
  const dir = mkdtempSync(path.join(tmpdir(), 'wt-size-'));
  dirs.push(dir);
  mkdirSync(path.join(dir, 'assets'));
  writeFileSync(
    path.join(dir, 'index.html'),
    '<!doctype html><html><head><script type="module" src="./assets/index-a.js"></script>' +
      '<link rel="modulepreload" href="./assets/vendor-b.js"><link rel="stylesheet" href="./assets/index-a.css">' +
      '</head><body></body></html>',
  );
  writeFileSync(
    path.join(dir, 'assets/index-a.js'),
    `import"./vendor-b.js";const lazy=()=>import("./Lazy-c.js");/*${noise(entryBytes)}*/`,
  );
  writeFileSync(path.join(dir, 'assets/vendor-b.js'), 'export const v=1;');
  writeFileSync(path.join(dir, 'assets/Lazy-c.js'), `/*${noise(lazyBytes)}*/`);
  writeFileSync(path.join(dir, 'assets/index-a.css'), 'body{margin:0}');
  writeFileSync(path.join(dir, 'assets/font.woff2'), noise(400_000));
  writeFileSync(path.join(dir, 'assets/Docs-d.js'), noise(400_000));
  return dir;
}

const cli = path.resolve('scripts/check-size.mjs');

test('first load counts the entry and its preloads, not lazy chunks', () => {
  const dir = fakeDist(150_000);
  const m = measureDist(dir);
  const entry = m.files.find((f: { name: string }) => f.name.endsWith('index-a.js'));
  const vendor = m.files.find((f: { name: string }) => f.name.endsWith('vendor-b.js'));
  assert.equal(m.firstLoadGzip, entry.gzip + vendor.gzip);
  assert.ok(m.firstLoadGzip < 300_000 && m.firstLoadGzip > 100_000);
});

test('total skips woff2 and Docs- files', () => {
  const dir = fakeDist(1_000);
  const m = measureDist(dir);
  const names = m.files.map((f: { name: string }) => f.name);
  assert.ok(!names.some((n: string) => n.endsWith('.woff2') || n.includes('Docs-')));
  assert.ok(names.some((n: string) => n.endsWith('Lazy-c.js')));
});

test('CLI exits 1 when first load gzips above 150 KB', () => {
  const dir = fakeDist(200_000);
  const r = spawnSync(process.execPath, [cli, dir], { encoding: 'utf8' });
  assert.equal(r.status, 1);
  assert.match(r.stdout + r.stderr, /KB/);
});

test('CLI exits 0 and prints both numbers when under budget', () => {
  const dir = fakeDist(1_000);
  const r = spawnSync(process.execPath, [cli, dir], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.match(r.stdout, /First load/);
  assert.match(r.stdout, /Total/);
});

test('CLI exits 1 when total on disk exceeds 2000 KB', () => {
  const dir = fakeDist(1_000, 1_700_000);
  const r = spawnSync(process.execPath, [cli, dir], { encoding: 'utf8' });
  assert.equal(r.status, 1);
  assert.match(r.stdout + r.stderr, /OVER/);
});
