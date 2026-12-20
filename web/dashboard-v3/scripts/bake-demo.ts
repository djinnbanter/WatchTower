/**
 * Record the preview server's answers for the static demo.
 *
 *   npx tsx scripts/bake-demo.ts [outDir]     (default dist-demo/demo-api-v3)
 *
 * Starts the mock handler on a local port, signs in as the owner, reads every GET route the Desk uses, then the
 * per-item ones (each crash, log, mod, Spark profile) found in those answers. The files are written as served, with
 * times unmoved; src/api/demo.ts moves them when the page opens.
 */
import http from 'node:http';
import { createHash } from 'node:crypto';
import { mkdirSync, rmSync, writeFileSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createMockHandler } from './mock-api';
import { demoKey } from '../src/api/demo-key';

const root = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const out = path.resolve(process.argv[2] ?? path.join(root, 'dist-demo', 'demo-api-v3'));
const MAX_BYTES = 40 * 1024 * 1024;

rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });

const server = http.createServer(createMockHandler());
await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
const origin = `http://127.0.0.1:${(server.address() as { port: number }).port}`;

async function call(method: string, url: string, body?: unknown) {
  const res = await fetch(origin + url, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  return { status: res.status, text: await res.text() };
}

const login = await call('POST', '/api/auth/login', { username: 'ella', password: 'lantern-2026' });
if (login.status !== 200) throw new Error(`bake: login failed ${login.status} ${login.text}`);
const totp = await call('POST', '/api/auth/totp', { code: '246810' });
if (totp.status !== 200) throw new Error(`bake: 2FA failed ${totp.status} ${totp.text}`);

const manifest: Record<string, string> = {};
/** The same answers under the key without the soft query words, for a request whose numbers differ. First one baked wins. */
const aliases: Record<string, string> = {};
const bodies = new Map<string, unknown>();
let n = 0;
let bytes = 0;
const skipped: string[] = [];

async function bake(url: string): Promise<unknown> {
  const u = new URL(url, 'http://demo.local');
  const key = demoKey(u.pathname, u.search);
  if (key in manifest) return bodies.get(key);
  const r = await call('GET', u.pathname + u.search);
  if (r.status !== 200) {
    skipped.push(`${r.status} ${key}`);
    return undefined;
  }
  n++;
  const file = `${createHash('sha1').update(r.text).digest('hex').slice(0, 12)}.json`;
  bytes += r.text.length;
  if (bytes > MAX_BYTES) throw new Error(`bake: over ${MAX_BYTES} bytes, stop and trim the route list`);
  writeFileSync(path.join(out, file), r.text);
  manifest[key] = file;
  const hard = demoKey(u.pathname, u.search, false);
  if (!(hard in aliases)) aliases[hard] = file;
  let parsed: unknown;
  try {
    parsed = JSON.parse(r.text);
  } catch {
    parsed = undefined;
  }
  bodies.set(key, parsed);
  return parsed;
}

/** Every string under `field` anywhere in the answer. */
function strings(doc: unknown, field: string, test: (s: string) => boolean = () => true): string[] {
  const found = new Set<string>();
  const walk = (v: unknown) => {
    if (Array.isArray(v)) v.forEach(walk);
    else if (v && typeof v === 'object') {
      for (const [k, x] of Object.entries(v)) {
        if (k === field && typeof x === 'string' && test(x)) found.add(x);
        else walk(x);
      }
    }
  };
  walk(doc);
  return [...found];
}

// GET routes with no needed query, from the route table the Desk is generated against.
const routesSrc = readFileSync(path.join(root, 'src', 'api', 'routes.gen.ts'), 'utf8');
const NEEDS_QUERY = /^\/api\/(avatar\/|crashes\/(context|page|report)|fs\/list|incidents\/get|logs\/content|mods\/(configs|icon|log-lines|modrinth-text|mutate\/versions|mutate\/backups|tree)|performance\/export|reports\/get|rules\/get|soft-hang\/dump|spark\/(compare|profile|tree)|support\/bundle|server\/icon)$/;
const paths = [...routesSrc.matchAll(/path: "(\/api\/[^"]+)", methods: \[[^\]]*"GET"[^\]]*\]/g)].map((m) => m[1]!).filter((p) => !NEEDS_QUERY.test(p));
for (const p of paths) await bake(p);

// Query variants the pages ask for.
for (const [m, pts] of [[60, 420], [360, 200], [1440, 180], [10080, 160], [43200, 160], [43200, 10000], [60, 120], [1440, 288]] as const) {
  await bake(`/api/samples?minutes=${m}&max_points=${pts}`);
}
for (const h of [24, 72, 168, 336, 720]) await bake(`/api/activity?hours=${h}`);
for (const w of ['24h', '7d', '30d']) await bake(`/api/performance/dashboard?window=${w}`);
await bake('/api/performance/rollups?hours=336');
await bake('/api/fs/roots');

// One answer per item found in the lists.
const crashes = bodies.get('/api/crashes');
for (const f of strings(crashes, 'file', (s) => s.endsWith('.txt') || s.startsWith('crash-'))) {
  await bake(`/api/crashes/report?file=${encodeURIComponent(f)}`);
  await bake(`/api/crashes/context?file=${encodeURIComponent(f)}&minutes=10`);
}
const logList = bodies.get('/api/logs/list') ?? bodies.get('/api/logs/index');
for (const f of strings(logList, 'name')) await bake(`/api/logs/content?file=${encodeURIComponent(f)}&tail=0`);
const ops = bodies.get('/api/ops-cache') as Record<string, unknown> | undefined;
const modIds = [...new Set([...strings(ops?.mods_inventory, 'mod_id'), ...strings(ops?.mod_issues, 'mod_id'), ...strings(ops?.mod_issues, 'id'), ...strings(ops?.running_mods, 'id').slice(0, 40)])];
for (const id of modIds) {
  const q = encodeURIComponent(id);
  await bake(`/api/mods/tree?mod_id=${q}`);
  await bake(`/api/mods/modrinth-text?mod=${q}`);
  await bake(`/api/mods/mutate/backups?mod_id=${q}`);
  await bake(`/api/mods/log-lines?mod=${q}`);
}
const sparkList = bodies.get('/api/spark/profiles');
for (const p of strings(sparkList, 'source_path', (s) => s.endsWith('.json'))) {
  const q = encodeURIComponent(p);
  await bake(`/api/spark/profile?path=${q}`);
  await bake(`/api/spark/tree?path=${q}&max_nodes=400`);
}
await bake('/api/spark/profile');
await bake('/api/spark/tree');

writeFileSync(path.join(out, 'manifest.json'), JSON.stringify({ ...aliases, ...manifest }, null, 1));
writeFileSync(path.join(out, '_bake-stats.json'), JSON.stringify({ files: n, bytes, skipped, mods: modIds.length }, null, 1));
console.log(`bake-demo: ${n} answers, ${(bytes / 1024 / 1024).toFixed(1)} MB, ${skipped.length} skipped -> ${out}`);
if (skipped.length) console.log('skipped:\n  ' + skipped.join('\n  '));
server.close();
