import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { ROUTES, routeAccess } from '../src/api/routes.gen';
import type { AuthSession } from '../src/auth/types';

const root = path.resolve(import.meta.dirname, '..');

test('route table has every dashboard route', () => {
  // POST /api/modrinth/cache/clear and GET /api/mods/log-lines.
  // GET /api/mods/modrinth-text (descriptions leave the polled ops-cache).
  // GET /api/mods/history, GET /api/settings/data-kept, POST /api/settings/data-kept/preview.
  // POST /api/mods/updates/plan, GET /api/storage/browse.
  assert.equal(ROUTES.length, 143);
});

test('overview meta is a GET route', () => {
  const r = ROUTES.find((x) => x.path === '/api/overview/meta');
  assert.ok(r);
  assert.ok((r.methods as readonly string[]).includes('GET'));
});

test('accounts is owner only', () => {
  assert.equal(routeAccess('/api/accounts'), 'ROLE_OWNER');
});

const GEN_WIRE = path.join(root, '../../tools/gen-wire-types.mjs');

test('generated files match a fresh run (drift check)', { skip: fs.existsSync(GEN_WIRE) ? false : 'the wire generator lives in tools/, which the public export leaves out' }, () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'wt-v3-gen-'));
  try {
    const wire = path.join(tmp, 'wire.gen.ts');
    const routes = path.join(tmp, 'routes.gen.ts');
    execFileSync(process.execPath, [GEN_WIRE, '--out', wire], { cwd: root });
    execFileSync(process.execPath, [path.join(root, 'scripts/gen-routes.mjs'), '--out', routes], { cwd: root });
    assert.ok(fs.readFileSync(wire).equals(fs.readFileSync(path.join(root, 'src/api/wire.gen.ts'))), 'wire.gen.ts drifted');
    assert.ok(fs.readFileSync(routes).equals(fs.readFileSync(path.join(root, 'src/api/routes.gen.ts'))), 'routes.gen.ts drifted');
  } finally {
    fs.rmSync(tmp, { recursive: true, force: true });
  }
});

test('AuthSession carries the account appearance and Minecraft link fields', () => {
  const s: AuthSession = {
    auth_required: true, authenticated: true, bind_exposed: false, dashboard_bind_host: '127.0.0.1', security_update: false,
    ui_timezone: 'Europe/London', ui_theme: 'dark', ui_accent: 'lantern', minecraft_name: 'Alex', minecraft_uuid: 'abc',
  };
  assert.equal(s.ui_timezone, 'Europe/London');
  assert.equal(s.minecraft_name, 'Alex');
  const raw = fs.readFileSync(path.join(root, 'src/auth/types.ts'), 'utf8');
  assert.ok(!raw.includes('ui_timezone'), 'the hand type is gone: ui_timezone comes from wire.gen');
  const gen = fs.readFileSync(path.join(root, 'src/api/wire.gen.ts'), 'utf8');
  for (const f of ['ui_timezone', 'ui_theme', 'ui_accent', 'minecraft_name', 'minecraft_uuid']) assert.ok(gen.includes(f), f);
});
