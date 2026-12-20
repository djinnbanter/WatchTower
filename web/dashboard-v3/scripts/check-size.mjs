import { readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

const FIRST_LOAD_BUDGET = 150 * 1024;
// 2,200 KB from beta.4 (15 Dec 2026, maintainer): search, display settings, Modrinth text and the new Mods views added ~136 KB that loads per page.
const TOTAL_BUDGET = 2200 * 1024;

function walk(dir, base = dir) {
  const out = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...walk(full, base));
    else out.push(path.relative(base, full).split(path.sep).join('/'));
  }
  return out;
}

function resolveRef(from, ref) {
  return path.posix.normalize(path.posix.join(path.posix.dirname(from), ref));
}

// Static imports only: `import(` is a lazy chunk and stays out of first load.
function staticImports(code) {
  const re = /(?:^|[;{}\s])(?:import|export)\s*(?:[^'"()=;]*?\s*from\s*)?["']([^"']+\.js)["']/g;
  return [...code.matchAll(re)].map((m) => m[1]);
}

export function firstLoadScripts(dir) {
  const html = readFileSync(path.join(dir, 'index.html'), 'utf8');
  const seeds = [];
  for (const tag of html.matchAll(/<script\b[^>]*>/gi)) {
    const src = /\bsrc=["']([^"']+)["']/i.exec(tag[0]);
    if (src) seeds.push(src[1]);
  }
  for (const tag of html.matchAll(/<link\b[^>]*>/gi)) {
    if (!/rel=["']modulepreload["']/i.test(tag[0])) continue;
    const href = /\bhref=["']([^"']+)["']/i.exec(tag[0]);
    if (href) seeds.push(href[1]);
  }
  const seen = new Set();
  const queue = seeds.map((s) => resolveRef('index.html', s));
  while (queue.length) {
    const name = queue.shift();
    if (seen.has(name)) continue;
    let code;
    try {
      code = readFileSync(path.join(dir, name), 'utf8');
    } catch {
      continue;
    }
    seen.add(name);
    for (const ref of staticImports(code)) queue.push(resolveRef(name, ref));
  }
  return seen;
}

export function measureDist(dir) {
  const files = walk(dir)
    .filter((n) => !n.endsWith('.woff2') && !path.posix.basename(n).startsWith('Docs-'))
    .map((name) => {
      const buf = readFileSync(path.join(dir, name));
      return { name, bytes: buf.length, gzip: gzipSync(buf).length };
    });
  const byName = new Map(files.map((f) => [f.name, f]));
  let firstLoadGzip = 0;
  for (const name of firstLoadScripts(dir)) firstLoadGzip += byName.get(name)?.gzip ?? 0;
  const total = files.reduce((sum, f) => sum + f.bytes, 0);
  return { firstLoadGzip, total, files };
}

const kb = (n) => (n / 1024).toFixed(1);

function main() {
  const dir = path.resolve(process.argv[2] ?? 'dist');
  if (!statSync(dir, { throwIfNoEntry: false })?.isDirectory()) {
    console.error(`No build output at ${dir}. Run npm run build first.`);
    process.exit(1);
  }
  const m = measureDist(dir);
  const css = m.files.filter((f) => f.name.endsWith('.css')).reduce((s, f) => s + f.gzip, 0);
  const firstOk = m.firstLoadGzip <= FIRST_LOAD_BUDGET;
  const totalOk = m.total <= TOTAL_BUDGET;
  console.log(`First load JS (gzip): ${kb(m.firstLoadGzip)} KB of ${kb(FIRST_LOAD_BUDGET)} KB ${firstOk ? 'ok' : 'OVER'}`);
  console.log(`Total on disk (no fonts, no Docs): ${kb(m.total)} KB of ${kb(TOTAL_BUDGET)} KB ${totalOk ? 'ok' : 'OVER'}`);
  console.log(`CSS (gzip, not budgeted): ${kb(css)} KB`);
  if (!firstOk || !totalOk) process.exit(1);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
