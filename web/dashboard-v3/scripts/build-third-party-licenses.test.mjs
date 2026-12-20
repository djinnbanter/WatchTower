import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const script = path.join(path.dirname(fileURLToPath(import.meta.url)), 'build-third-party-licenses.mjs');

function pkg(root, dir, json, licence) {
  const d = path.join(root, dir);
  fs.mkdirSync(d, { recursive: true });
  fs.writeFileSync(path.join(d, 'package.json'), JSON.stringify(json));
  if (licence !== undefined) fs.writeFileSync(path.join(d, licence.file ?? 'LICENSE'), licence.text);
}

function fakeTree(withoutDeltaLicence = false) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'wt-lic-'));
  fs.writeFileSync(
    path.join(root, 'package.json'),
    JSON.stringify({
      name: 'app',
      dependencies: { alpha: '^1', beta: '^1' },
      devDependencies: { devonly: '^1' },
    }),
  );
  const nm = 'node_modules';
  pkg(root, `${nm}/alpha`, { name: 'alpha', version: '1.0.0', license: 'MIT', repository: { url: 'git+https://example.com/alpha.git' }, dependencies: { gamma: '^1' } }, { text: 'ALPHA LICENCE TEXT\n' });
  pkg(root, `${nm}/beta`, { name: 'beta', version: '2.0.0', license: 'OFL-1.1', peerDependencies: { gamma: '^1', opt: '^1' }, peerDependenciesMeta: { opt: { optional: true } } }, { file: 'license.txt', text: 'BETA OFL TEXT\r\n' });
  pkg(root, `${nm}/gamma`, { name: 'gamma', version: '1.2.3', license: 'ISC' }, { file: 'COPYING', text: 'GAMMA TEXT\n' });
  pkg(root, `${nm}/devonly`, { name: 'devonly', version: '1.0.0', license: 'MIT' }, { text: 'DEV ONLY TEXT\n' });
  pkg(root, `${nm}/opt`, { name: 'opt', version: '1.0.0', license: 'MIT' }, { text: 'OPT TEXT\n' });
  // Duplicate gamma@1.2.3 nested under alpha, same version: listed once.
  pkg(root, `${nm}/alpha/node_modules/gamma`, { name: 'gamma', version: '1.2.3', license: 'ISC' }, { file: 'COPYING', text: 'GAMMA TEXT\n' });
  // Nested delta with no licence file, reached through gamma.
  const g = JSON.parse(fs.readFileSync(path.join(root, nm, 'gamma', 'package.json'), 'utf8'));
  g.dependencies = { delta: '^1' };
  fs.writeFileSync(path.join(root, nm, 'gamma', 'package.json'), JSON.stringify(g));
  pkg(root, `${nm}/delta`, { name: 'delta', version: '0.1.0', license: 'BSD-3-Clause' }, withoutDeltaLicence ? undefined : { text: 'DELTA TEXT\n' });
  return root;
}

function run(root, ...args) {
  const out = path.join(root, 'out', 'third-party-licenses.txt');
  const r = spawnSync(process.execPath, [script, '--root', root, '--out', out, ...args], { encoding: 'utf8' });
  return { ...r, out };
}

test('lists prod deps and nested deps, skips dev and optional peers, dedupes', () => {
  const root = fakeTree();
  const r = run(root);
  assert.equal(r.status, 0, r.stderr);
  const text = fs.readFileSync(r.out, 'utf8');
  for (const n of ['alpha 1.0.0', 'beta 2.0.0', 'gamma 1.2.3', 'delta 0.1.0']) assert.ok(text.includes(n), n);
  assert.ok(!text.includes('devonly'));
  assert.ok(!text.includes('OPT TEXT'));
  assert.equal(text.split('gamma 1.2.3').length - 1, 1);
  assert.ok(text.includes('ALPHA LICENCE TEXT'));
  assert.ok(text.includes('BETA OFL TEXT'));
  assert.ok(text.includes('https://example.com/alpha'));
  assert.ok(!text.includes('\r'));
  assert.ok(text.indexOf('alpha 1.0.0') < text.indexOf('beta 2.0.0'));
});

test('package without licence file and without override fails, normal and --check', () => {
  const root = fakeTree(true);
  for (const extra of [[], ['--check']]) {
    const r = run(root, ...extra);
    assert.notEqual(r.status, 0, extra.join(' '));
    assert.match(r.stderr, /delta@0\.1\.0/);
    assert.match(r.stderr, /no licence file/);
  }
  assert.ok(!fs.existsSync(path.join(root, 'out', 'third-party-licenses.txt')));
});

test('override text is used when the package has no licence file', () => {
  const root = fakeTree(true);
  const ov = path.join(root, 'overrides');
  fs.mkdirSync(ov);
  fs.writeFileSync(path.join(ov, 'delta@0.1.0.txt'), 'Source: https://example.com/delta/blob/v0.1.0/LICENSE\n\nDELTA OVERRIDE TEXT\r\n');
  const r = run(root, '--overrides', ov);
  assert.equal(r.status, 0, r.stderr);
  const text = fs.readFileSync(r.out, 'utf8');
  assert.ok(text.includes('DELTA OVERRIDE TEXT'));
  assert.ok(text.includes('https://example.com/delta/blob/v0.1.0/LICENSE'));
  assert.ok(!text.includes('\r'));
  assert.equal(run(root, '--check', '--overrides', ov).status, 0);
});

test('a package licence file wins over an override', () => {
  const root = fakeTree();
  const ov = path.join(root, 'overrides');
  fs.mkdirSync(ov);
  fs.writeFileSync(path.join(ov, 'delta@0.1.0.txt'), 'SHOULD NOT APPEAR\n');
  const r = run(root, '--overrides', ov);
  assert.equal(r.status, 0, r.stderr);
  const text = fs.readFileSync(r.out, 'utf8');
  assert.ok(text.includes('DELTA TEXT'));
  assert.ok(!text.includes('SHOULD NOT APPEAR'));
});

test('--check passes when fresh, fails after a change, and never writes', () => {
  const root = fakeTree();
  const built = run(root);
  assert.equal(built.status, 0);
  const before = fs.readFileSync(built.out, 'utf8');
  assert.equal(run(root, '--check').status, 0);
  fs.writeFileSync(path.join(root, 'node_modules', 'alpha', 'LICENSE'), 'CHANGED\n');
  const stale = run(root, '--check');
  assert.equal(stale.status, 1);
  assert.equal(fs.readFileSync(built.out, 'utf8'), before);
  fs.rmSync(built.out);
  const missing = run(root, '--check');
  assert.equal(missing.status, 1);
  assert.ok(!fs.existsSync(built.out));
});

test('output is deterministic', () => {
  const root = fakeTree();
  const a = run(root);
  const first = fs.readFileSync(a.out, 'utf8');
  run(root);
  assert.equal(fs.readFileSync(a.out, 'utf8'), first);
});
