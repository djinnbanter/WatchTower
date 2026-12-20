/**
 * The static demo (VITE_STATIC_DEMO=1). There is no server behind it: every /api/ read is answered from the files
 * scripts/bake-demo.ts wrote to demo-api-v3/, and every write is accepted and forgotten. Times are moved forward the same
 * way the preview server moves them, so "18 hours ago" stays "18 hours ago" whenever the page is opened.
 *
 * The folder name and the hashed file names are new on purpose. The old demo served demo-api/r0001.json with a one hour
 * cache; a browser still holding those would mix them with these answers and fail at start-up.
 */
import { FIXTURE_NOW, shiftDoc, shiftsPath } from '../../scripts/mock-now';
import { demoKeyLadder } from './demo-key';

type Manifest = Record<string, string>;

export function installDemoApi(): void {
  const realFetch = window.fetch.bind(window);
  const base = new URL('demo-api-v3/', document.baseURI).href;
  let manifest: Promise<Manifest> | null = null;
  const loadManifest = () => (manifest ??= realFetch(`${base}manifest.json`).then((r) => r.json() as Promise<Manifest>));

  const json = (status: number, text: string) =>
    new Response(text, { status, headers: { 'Content-Type': 'application/json; charset=utf-8' } });

  window.fetch = async (input, init) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const url = new URL(raw, window.location.href);
    if (!url.pathname.startsWith('/api/') && !raw.startsWith('/api/')) return realFetch(input, init);
    const pathname = raw.startsWith('/api/') ? new URL(raw, 'http://demo.local').pathname : url.pathname;
    const search = raw.startsWith('/api/') ? new URL(raw, 'http://demo.local').search : url.search;
    const method = (init?.method ?? (typeof input === 'object' && 'method' in input ? input.method : 'GET')).toUpperCase();

    if (method !== 'GET') return json(200, JSON.stringify({ ok: true, demo: true }));

    const files = await loadManifest();
    for (const key of demoKeyLadder(pathname, search)) {
      const file = files[key];
      if (!file) continue;
      const res = await realFetch(`${base}${file}`);
      if (!res.ok) continue;
      const text = await res.text();
      return json(200, shiftsPath(pathname) ? shiftDoc(text, Date.now() - FIXTURE_NOW) : text);
    }
    return json(404, JSON.stringify({ error: 'not_in_demo', message: 'This part of the demo is not recorded.' }));
  };
}
