#!/usr/bin/env node
/**
 * Static demo build: the Desk as it ships, with its API answered from recorded files (see src/api/demo.ts).
 *
 *   node scripts/build-demo.mjs            -> dist-demo/
 *   node scripts/build-demo.mjs --sync     -> also replaces ../marketing/public/demo-app/
 *
 * Built in Vite mode "preview" so the pages use the same pinned clock as the preview server.
 */
import { spawnSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, readdirSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const dist = join(root, 'dist-demo');
const sync = process.argv.includes('--sync');

function run(cmd, args, env = {}) {
  console.log(`> ${cmd} ${args.join(' ')}`);
  const r = spawnSync(cmd, args, { stdio: 'inherit', shell: true, cwd: root, env: { ...process.env, ...env } });
  if ((r.status ?? 1) !== 0) process.exit(r.status ?? 1);
}

run('node', ['scripts/build-wiki.mjs']);
run('npx', ['vite', 'build', '--mode', 'preview', '--outDir', 'dist-demo'], { VITE_STATIC_DEMO: '1' });

mkdirSync(join(dist, 'assets'), { recursive: true });
const brand = join(root, 'assets');
if (existsSync(brand)) for (const name of readdirSync(brand)) cpSync(join(brand, name), join(dist, 'assets', name), { recursive: true });
if (existsSync(join(root, 'favicon.ico'))) cpSync(join(root, 'favicon.ico'), join(dist, 'favicon.ico'));

run('npx', ['tsx', 'scripts/bake-demo.ts', join(dist, 'demo-api-v3')]);

if (sync) {
  const target = join(root, '..', 'marketing', 'public', 'demo-app');
  rmSync(target, { recursive: true, force: true });
  cpSync(dist, target, { recursive: true });
  console.log(`build-demo: synced to ${target}`);
}
