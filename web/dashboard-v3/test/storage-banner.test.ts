import assert from 'node:assert/strict';
import { test } from 'node:test';
import { bannerFor } from '../src/storage/banner';

const since = '2026-11-20T21:12:00Z';
const sameDay = new Date('2026-11-20T22:00:00Z');
const live = (cause: string) => ({ storage: { state: 'degraded', cause, since } });

test('damaged gives the v2 sentence with the time', () => {
  const b = bannerFor(live('damaged'), 'UTC', sameDay);
  assert.equal(
    b?.text,
    'The WatchTower database is damaged and was moved aside at 21:12. WatchTower is still watching, but nothing new is saved. Changes since then are lost when the server restarts.',
  );
  assert.equal(b?.href, '?tab=settings&panel=storage');
});

test('stopped gives the v2 sentence', () => {
  assert.equal(
    bannerFor(live('stopped'), 'UTC', sameDay)?.text,
    'WatchTower stopped saving to its database at 21:12. It is still watching. Changes since then are lost when the server restarts. Check the server log.',
  );
});

test('time uses the given zone in 24 hour form', () => {
  assert.match(bannerFor(live('damaged'), 'Europe/Berlin', sameDay)?.text ?? '', /at 22:12\./);
});

test('a bad zone falls back instead of throwing', () => {
  assert.ok(bannerFor(live('damaged'), 'Not/AZone', sameDay));
});

test('no banner without a degraded state', () => {
  assert.equal(bannerFor(undefined), null);
  assert.equal(bannerFor({}), null);
  assert.equal(bannerFor({ storage: { state: 'ok', cause: 'damaged', since } }), null);
  assert.equal(bannerFor({ storage: { state: 'degraded', cause: 'other', since } }), null);
  assert.equal(bannerFor({ storage: { state: 'degraded', cause: 'damaged' } }), null);
});

test('copy has no em or en dashes', () => {
  for (const c of ['damaged', 'stopped']) assert.doesNotMatch(bannerFor(live(c), 'UTC')?.text ?? '', /[–—]/);
});

test('a time from an earlier day adds the date, as v2 does', () => {
  const later = new Date('2026-11-22T09:00:00Z');
  assert.match(bannerFor(live('damaged'), 'UTC', later)?.text ?? '', /at 21:12 on 20 Nov\./);
  const same = new Date('2026-11-20T23:00:00Z');
  assert.match(bannerFor(live('damaged'), 'UTC', same)?.text ?? '', /at 21:12\./);
});
