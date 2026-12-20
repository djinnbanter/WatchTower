#!/usr/bin/env node
/**
 * Writes public/third-party-licenses.txt: every production dependency of the Desk with its licence text.
 * Vite copies public/ into dist/, so the file ships in the jar's web assets.
 *
 *   node scripts/build-third-party-licenses.mjs            write the file
 *   node scripts/build-third-party-licenses.mjs --check    exit 1 if the file is out of date; writes nothing
 *   --root <dir>  project folder (default: the Desk)   --out <file>  output path
 *   --overrides <dir>  licence texts for packages that ship no licence file, one <name>@<version>.txt each
 *
 * A package with no licence file and no override is an error: the run exits 1 and writes nothing.
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const args = process.argv.slice(2);
const opt = (name) => {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : undefined;
};
const deskRoot = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(opt('--root') ?? deskRoot);
const out = path.resolve(opt('--out') ?? path.join(root, 'public', 'third-party-licenses.txt'));
const overridesDir = path.resolve(opt('--overrides') ?? path.join(path.dirname(fileURLToPath(import.meta.url)), 'third-party-license-overrides'));
const check = args.includes('--check');

const readJson = (file) => JSON.parse(fs.readFileSync(file, 'utf8'));

// Node-style lookup: nearest node_modules/<name> walking up, but not above the project root.
function resolvePackage(name, fromDir) {
  let dir = fromDir;
  for (;;) {
    const candidate = path.join(dir, 'node_modules', name);
    if (fs.existsSync(path.join(candidate, 'package.json'))) return candidate;
    if (dir === root || path.dirname(dir) === dir) return null;
    dir = path.dirname(dir);
  }
}

const LICENCE_FILE = /^(licen[cs]e|copying|unlicense|ofl)([-._].*)?$/i;

function licenceField(json) {
  const l = json.license ?? json.licenses;
  if (typeof l === 'string') return l;
  if (Array.isArray(l)) return l.map((x) => (typeof x === 'string' ? x : x.type)).join(' OR ');
  if (l && l.type) return l.type;
  return 'unknown';
}

function repoUrl(json) {
  const r = json.repository;
  const url = typeof r === 'string' ? r : r && r.url;
  if (!url) return '';
  return url.replace(/^git\+/, '').replace(/^git:\/\//, 'https://').replace(/\.git$/, '');
}

function collect() {
  const rootJson = readJson(path.join(root, 'package.json'));
  const found = new Map(); // name@version -> record
  const seenDirs = new Set();
  const visit = (name, fromDir) => {
    const dir = resolvePackage(name, fromDir);
    if (!dir) return;
    const real = fs.realpathSync(dir);
    if (seenDirs.has(real)) return;
    seenDirs.add(real);
    const json = readJson(path.join(dir, 'package.json'));
    const key = `${json.name ?? name}@${json.version}`;
    if (!found.has(key)) {
      const files = fs
        .readdirSync(dir, { withFileTypes: true })
        .filter((e) => e.isFile() && LICENCE_FILE.test(e.name))
        .map((e) => e.name)
        .sort();
      let text = files
        .map((f) => fs.readFileSync(path.join(dir, f), 'utf8').replace(/\r\n?/g, '\n').trimEnd())
        .join('\n\n');
      if (!text) {
        const ov = path.join(overridesDir, `${json.name ?? name}@${json.version}.txt`);
        if (fs.existsSync(ov)) text = fs.readFileSync(ov, 'utf8').replace(/\r\n?/g, '\n').trimEnd();
      }
      found.set(key, { name: json.name ?? name, version: json.version, licence: licenceField(json), repo: repoUrl(json), text });
    }
    const peerMeta = json.peerDependenciesMeta ?? {};
    const peers = Object.keys(json.peerDependencies ?? {}).filter((p) => !(peerMeta[p] && peerMeta[p].optional));
    for (const dep of [...Object.keys(json.dependencies ?? {}), ...peers]) visit(dep, dir);
  };
  for (const dep of Object.keys(rootJson.dependencies ?? {})) visit(dep, root);
  return [...found.values()].sort((a, b) => a.name.localeCompare(b.name) || a.version.localeCompare(b.version, 'en', { numeric: true }));
}

function render(pkgs) {
  const bar = '='.repeat(72);
  const parts = [
    'WatchTower Desk: third-party licences',
    '',
    'The dashboard bundles the JavaScript libraries and fonts below. Each entry gives the',
    'package, its licence and the licence text shipped with it.',
    '',
    `Packages: ${pkgs.length}`,
  ];
  for (const p of pkgs) {
    parts.push('', bar, `${p.name} ${p.version}`, `Licence: ${p.licence}`);
    if (p.repo) parts.push(`Source: ${p.repo}`);
    parts.push('', p.text || `no licence file in the package; licence field: ${p.licence}`);
  }
  return `${parts.join('\n')}\n`;
}

const pkgs = collect();
const text = render(pkgs);
const missing = pkgs.filter((p) => !p.text);
for (const p of missing) console.error(`error: ${p.name}@${p.version} has no licence file and no override in ${path.relative(process.cwd(), overridesDir)} (licence field: ${p.licence})`);
if (missing.length) process.exit(1);

if (check) {
  let current = null;
  try {
    current = fs.readFileSync(out, 'utf8');
  } catch {
    /* missing counts as stale */
  }
  if (current !== text) {
    console.error(`third-party-licenses: ${path.relative(process.cwd(), out)} is out of date; run node scripts/build-third-party-licenses.mjs`);
    process.exit(1);
  }
  console.log(`third-party-licenses: up to date (${pkgs.length} packages)`);
} else {
  fs.mkdirSync(path.dirname(out), { recursive: true });
  if (!fs.existsSync(out) || fs.readFileSync(out, 'utf8') !== text) fs.writeFileSync(out, text);
  console.log(`third-party-licenses: ${pkgs.length} packages`);
}
