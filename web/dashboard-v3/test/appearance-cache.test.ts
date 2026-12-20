import assert from 'node:assert/strict';
import { test } from 'node:test';
import { pickAppearance } from '../src/app/appearance';
import { APPEARANCE_CACHE_KEY, readAppearance, writeAppearance, type StorageLike } from '../src/app/appearanceCache';

function fake(initial?: string): StorageLike & { map: Map<string, string> } {
  const map = new Map<string, string>();
  if (initial !== undefined) map.set(APPEARANCE_CACHE_KEY, initial);
  return { map, getItem: (k) => map.get(k) ?? null, setItem: (k, v) => void map.set(k, v) };
}

test('read returns undefined for missing, corrupt and wrong shapes', () => {
  assert.equal(readAppearance(undefined), undefined);
  assert.equal(readAppearance(fake()), undefined);
  assert.equal(readAppearance(fake('{nope')), undefined);
  assert.equal(readAppearance(fake('[]')), undefined);
  assert.equal(readAppearance(fake('"light"')), undefined);
  assert.equal(readAppearance(fake('null')), undefined);
  assert.equal(readAppearance(fake('{"theme":"neon","accent":"pink"}')), undefined);
});

test('read drops an invalid theme but keeps a valid accent', () => {
  assert.deepEqual(readAppearance(fake('{"theme":"neon","accent":"teal"}')), { theme: undefined, accent: 'teal' });
});

test('write then read round trips', () => {
  const s = fake();
  writeAppearance(s, { theme: 'light', accent: 'rose' });
  assert.deepEqual(readAppearance(s), { theme: 'light', accent: 'rose' });
});

test('write never throws when storage throws, and read survives it too', () => {
  const bad: StorageLike = {
    getItem() {
      throw new Error('denied');
    },
    setItem() {
      throw new Error('quota');
    },
  };
  assert.doesNotThrow(() => writeAppearance(bad, { theme: 'dark', accent: 'amber' }));
  assert.equal(readAppearance(bad), undefined);
});

test('write stores only theme and accent, nothing else', () => {
  const s = fake();
  writeAppearance(s, { theme: 'black', accent: 'slate', password: 'x', username: 'ella', token: 't' } as never);
  assert.deepEqual(JSON.parse(s.map.get(APPEARANCE_CACHE_KEY)!), { theme: 'black', accent: 'slate' });
  writeAppearance(s, { theme: 'bogus' as never, accent: 'green' });
  assert.deepEqual(JSON.parse(s.map.get(APPEARANCE_CACHE_KEY)!), { accent: 'green' });
});

test('session beats cache beats default', () => {
  const cache = readAppearance(fake('{"theme":"light","accent":"teal"}'));
  assert.deepEqual(pickAppearance({ session: { theme: 'black', accent: 'rose' }, cache }), { theme: 'black', accent: 'rose', font: 'watchtower', spacing: 'normal', motion: 'system', density: 'comfortable' });
  assert.deepEqual(pickAppearance({ session: {}, cache }), { theme: 'light', accent: 'teal', font: 'watchtower', spacing: 'normal', motion: 'system', density: 'comfortable' });
  assert.deepEqual(pickAppearance({ session: { theme: 'system' }, cache }), { theme: 'system', accent: 'teal', font: 'watchtower', spacing: 'normal', motion: 'system', density: 'comfortable' });
  assert.deepEqual(pickAppearance({ session: undefined, cache: undefined }), { theme: 'dark', accent: 'amber', font: 'watchtower', spacing: 'normal', motion: 'system', density: 'comfortable' });
});

test('normalizers accept exactly the ids in the choice rows', async () => {
  const { ACCENT_CHOICES, THEME_CHOICES, normalizeAccent, normalizeTheme } = await import('../src/app/appearance');
  for (const t of THEME_CHOICES) assert.equal(normalizeTheme(t.id), t.id);
  for (const a of ACCENT_CHOICES) assert.equal(normalizeAccent(a.id), a.id);
  assert.equal(normalizeTheme('auto'), undefined);
  assert.equal(normalizeAccent('pink'), undefined);
});

// Audit M5: write the cache only from a complete appearance.
import { shouldPersistAppearance } from '../src/app/appearance';

test('shouldPersistAppearance: a signed in account or a full session may be stored, a half one may not', () => {
  assert.equal(shouldPersistAppearance(true, { theme: undefined, accent: undefined }), true, 'signed in: missing means default');
  assert.equal(shouldPersistAppearance(false, { theme: 'light', accent: 'teal' }), true);
  assert.equal(shouldPersistAppearance(false, { theme: 'light' }), false);
  assert.equal(shouldPersistAppearance(false, { accent: 'teal' }), false);
  assert.equal(shouldPersistAppearance(false, { theme: 'neon', accent: 'teal' }), false);
  assert.equal(shouldPersistAppearance(false, undefined), false);
});

test('font is cached, and an unknown cached font is dropped', () => {
  const s = fake();
  writeAppearance(s, { theme: 'dark', accent: 'amber', font: 'opendyslexic' });
  assert.equal(readAppearance(s)?.font, 'opendyslexic');
  assert.equal(readAppearance(fake('{"theme":"dark","font":"wingdings"}'))?.font, undefined);
  assert.deepEqual(readAppearance(fake('{"font":"system"}')), { theme: undefined, accent: undefined, font: 'system' });
});
