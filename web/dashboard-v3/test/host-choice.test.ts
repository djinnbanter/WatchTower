import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { createMockHandler } from '../scripts/mock-api';
import { HOST_CHOICES, hostFor } from '../scripts/mock-stage7-data';
import { aboutFacts, hostPanelLine } from '../src/pages/settings/pageModel';
import { fieldsFor } from '../src/pages/settings/fields';
import { HOST_COPY, hostChoicesOf, hostLine, hostOf, hostOptionGroups } from '../src/pages/settings/hostChoice';
import { EDITABLE_KEYS, diffForm, formFromSettings, toSettingsWritePayload } from '../src/pages/settings/settingsView';
import { hostRowView, reviewRows } from '../src/pages/setup/setupView';

const here = path.dirname(fileURLToPath(import.meta.url));

const JAVA = fs.readFileSync(path.join(here, '..', '..', '..', 'watchtower-core', 'src', 'main', 'java', 'dev', 'mcstatus', 'watchtower', 'core', 'panel', 'HostChoices.java'), 'utf8');
const KIND: Record<string, string> = { KIND_PANEL: 'panel', KIND_HOST: 'host', KIND_NONE: 'none' };

test('the mock copy of the host list matches HostChoices.java (ids, kinds, names, order)', () => {
  const java = [...JAVA.matchAll(/new Entry\("([^"]+)", (KIND_\w+), "([^"]+)"\)/g)].map((m) => ({ id: m[1]!, kind: KIND[m[2]!]!, name: m[3]! }));
  assert.equal(java.length, 29);
  assert.deepEqual(HOST_CHOICES, java);
});

const CHOICES = HOST_CHOICES;

test('options group into panels, providers and other, with Find it for me first', () => {
  const { auto, groups } = hostOptionGroups(CHOICES);
  assert.deepEqual(auto, { value: 'auto', label: 'Find it for me' });
  assert.deepEqual(groups.map((g) => g.label), ['Self-hosted panels', 'Hosting providers', 'Other']);
  assert.equal(groups[0]!.options.length, 12);
  assert.equal(groups[0]!.options[0]!.value, 'amp');
  assert.equal(groups[1]!.options.length, 15);
  assert.ok(!groups[1]!.options.some((o) => o.value === 'other-host'), 'other-host is not a provider');
  assert.deepEqual(groups[2]!.options.map((o) => o.value), ['self', 'other-host']);
  assert.equal(groups.reduce((n, g) => n + g.options.length, 0), 29);
  assert.deepEqual(hostOptionGroups([]).groups, []);
  assert.deepEqual(hostChoicesOf('nope'), []);
});

test('the Welcome row reads found, you chose, and not found', () => {
  assert.deepEqual(hostRowView({ id: 'self', kind: 'none', name: 'No panel (start script or service)', source: 'detected' }), { k: 'Where it runs', v: 'No panel (start script or service)', how: 'found' });
  assert.deepEqual(hostRowView({ id: 'shockbyte', kind: 'host', name: 'Shockbyte', source: 'owner' }), { k: 'Where it runs', v: 'Shockbyte', how: 'you chose' });
  assert.deepEqual(hostRowView(undefined), { k: 'Where it runs', v: 'Not found', how: '' });
  assert.deepEqual(hostRowView(null), { k: 'Where it runs', v: 'Not found', how: '' });
  assert.equal(hostOf({ name: ' ' }), null);
  assert.equal(hostLine(null), 'Not found');
  assert.equal(hostLine(hostOf({ id: 'amp', kind: 'panel', name: 'CubeCoders AMP', source: 'owner' })), 'CubeCoders AMP (you chose)');
});

test('the Review step has a Where it runs row that edits Welcome', () => {
  const c = { theme: 'dark', accent: 'amber', timeLabel: 'UTC', days: 7, engine: 'json', issues: 0, sparkLoaded: true, sparkOn: true, sparkAuto: false, internet: [], backup: '', tfa: false, codes: 0 } as Parameters<typeof reviewRows>[1];
  const none = reviewRows({}, c).find((r) => r.k === 'Where it runs')!;
  assert.equal(none.v, 'Not found');
  assert.equal(none.step, 'welcome');
  const found = reviewRows({}, { ...c, host: { id: 'pelican', kind: 'panel', name: 'Pelican', source: 'detected' } }).find((r) => r.k === 'Where it runs')!;
  assert.equal(found.v, 'Pelican, detected');
});

test('host_choice is saved as hostChoice, defaults to auto, and an undo sends the old value', () => {
  assert.ok((EDITABLE_KEYS as readonly string[]).includes('host_choice'));
  const base = formFromSettings({ host_choice: 'auto', host_choices: CHOICES } as never);
  assert.equal(base.host_choice, 'auto');
  assert.equal((base.host_choices as unknown[]).length, 29);
  assert.equal(formFromSettings({} as never).host_choice, 'auto', 'an older server sends nothing');
  const form = { ...base, host_choice: 'pterodactyl' };
  assert.deepEqual(diffForm(base, form), ['host_choice']);
  assert.deepEqual(toSettingsWritePayload(form, ['host_choice']), { hostChoice: 'pterodactyl' });
  assert.deepEqual(toSettingsWritePayload({ ...form, host_choice: base.host_choice }, ['host_choice']), { hostChoice: 'auto' }, 'undo');
  assert.ok(fieldsFor('general').some((f) => f.key === 'host_choice' && f.kind === 'select' && f.label === HOST_COPY.label));
});

test('the About fact reads host; the Backups panel block still reads detection only', () => {
  const owner = { id: 'shockbyte', kind: 'host', name: 'Shockbyte', source: 'owner' };
  const found = { id: 'crafty', kind: 'panel', name: 'Crafty Controller', source: 'detected' };
  assert.match(hostPanelLine('none', 'None'), /No panel was found on this server\./);
  assert.match(hostPanelLine('crafty', 'Crafty'), /WatchTower found Crafty\./);
  const f = (s: object) => aboutFacts({ settings: s as never }).find((x) => x.k === 'Host panel')!.v;
  assert.equal(f({ host: owner }), 'Shockbyte (you chose)');
  assert.equal(f({ host: found }), 'Crafty Controller, detected');
  assert.equal(f({ panel: 'none' }), 'None found');
  assert.equal(f({ panel: 'x', panel_display_name: 'Pterodactyl' }), 'Pterodactyl');
});

type Out = { status: number; body: Record<string, any> };
async function call(h: ReturnType<typeof createMockHandler>, method: string, url: string, body?: unknown): Promise<Out> {
  const out = { status: 0, text: '' };
  const res = { statusCode: 0, setHeader() {}, end(b?: string) { out.status = res.statusCode; out.text = b ?? ''; } };
  const raw = body === undefined ? [] : [Buffer.from(JSON.stringify(body))];
  const req = { method, url, headers: { referer: 'http://127.0.0.1:5174/?as=ella' }, [Symbol.asyncIterator]: async function* () { yield* raw; } };
  await h(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
  let parsed: Record<string, any> = {};
  try { parsed = JSON.parse(out.text); } catch { /* none */ }
  return { status: out.status, body: parsed };
}

test('mock: GET sends the host fields; a good POST recomputes host; a bad one is a 400 and changes nothing', async () => {
  const h = createMockHandler();
  const g = await call(h, 'GET', '/api/settings');
  assert.equal(g.body.host_choice, 'auto');
  assert.deepEqual(g.body.host, { id: 'self', kind: 'none', name: 'No panel (start script or service)', source: 'detected' });
  assert.equal(g.body.host_choices.length, 29);
  const ok = await call(h, 'POST', '/api/settings', { hostChoice: ' Pterodactyl ' });
  assert.equal(ok.status, 200);
  const a = await call(h, 'GET', '/api/settings');
  assert.equal(a.body.host_choice, 'pterodactyl');
  assert.deepEqual(a.body.host, { id: 'pterodactyl', kind: 'panel', name: 'Pterodactyl', source: 'owner' });
  for (const bad of ['nonsense', '', 7]) {
    const r = await call(h, 'POST', '/api/settings', { hostChoice: bad });
    assert.equal(r.status, 400, JSON.stringify(bad));
    assert.match(String(r.body.error), /not a setup WatchTower knows/);
  }
  assert.equal((await call(h, 'GET', '/api/settings')).body.host_choice, 'pterodactyl');
  const skipped = await call(h, 'POST', '/api/settings', { hostChoice: null });
  assert.equal(skipped.status, 200, 'null is skipped, as the server does');
  assert.equal((await call(h, 'GET', '/api/settings')).body.host_choice, 'pterodactyl');
  const list = await call(h, 'POST', '/api/settings', { hostChoice: ['amp'] });
  assert.match(String(list.body.error), /single value, not a list or an object/);
  await call(h, 'POST', '/api/settings', { hostChoice: 'auto' });
  const back = await call(h, 'GET', '/api/settings');
  assert.equal(back.body.host_choice, 'auto');
  assert.deepEqual(back.body.host, hostFor('auto'));
});

test('host line reads plainly for the catch-all choices and a detected panel', () => {
  assert.equal(hostLine(hostOf({ id: 'self', kind: 'self', name: 'No panel (start script or service)', source: 'detected' })), 'None, started by a script or service');
  assert.equal(hostLine(hostOf({ id: 'pterodactyl', kind: 'panel', name: 'Pterodactyl', source: 'detected' })), 'Pterodactyl, detected');
});
