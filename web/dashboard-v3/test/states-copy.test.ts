import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ApiError } from '../src/api/client';
import { errorText } from '../src/kit/format';
import { TITLES, isStaleChunk, noAccessBody, roleLabel, suggestPages, timeOfDay } from '../src/screens/states-copy';

test('isStaleChunk: both browser messages and ChunkLoadError', () => {
  assert.equal(isStaleChunk(new TypeError('Failed to fetch dynamically imported module: /assets/Live-1a2b.js')), true);
  assert.equal(isStaleChunk(new TypeError('Importing a module script failed.')), true);
  const chunk = new Error('Loading chunk 4 failed');
  chunk.name = 'ChunkLoadError';
  assert.equal(isStaleChunk(chunk), true);
});

test('isStaleChunk: Vite preload failures and the Firefox message', () => {
  assert.equal(isStaleChunk(new Error('Unable to preload CSS for /assets/StorageProblem-9f8e7d.css')), true);
  assert.equal(isStaleChunk(new Error('Unable to preload dependency for /assets/Live-1a2b.js')), true);
  assert.equal(isStaleChunk(new TypeError('error loading dynamically imported module: https://x/assets/Live-1a2b.js')), true);
  const event = Object.assign(new Error('Vite preload failed'), { name: 'vite:preloadError' });
  assert.equal(isStaleChunk(event), true);
});

test('noAccessBody: the role reads right mid-sentence', () => {
  assert.equal(noAccessBody('ella', 'owner'), "You're signed in as ella, who is an owner. Ask an owner if you need access.");
  assert.match(noAccessBody('marlowe', 'admin'), /who is an admin\./);
  assert.match(noAccessBody('sam', 'viewer'), /who is a viewer\./);
  assert.match(noAccessBody(undefined, 'viewer'), /^You're signed in as a viewer\./);
  assert.doesNotMatch(noAccessBody('ella', 'owner'), /Owner|Unknown/);
});

test('isStaleChunk: a plain TypeError or a non-error is not stale', () => {
  assert.equal(isStaleChunk(new TypeError("Cannot read properties of undefined (reading 'phase')")), false);
  assert.equal(isStaleChunk('Failed to fetch dynamically imported module'), false);
  assert.equal(isStaleChunk(undefined), false);
});

test('roleLabel', () => {
  assert.equal(roleLabel('owner'), 'Owner');
  assert.equal(roleLabel('admin'), 'Admin');
  assert.equal(roleLabel('viewer'), 'Viewer');
  assert.equal(roleLabel('guest'), 'Unknown role');
  assert.equal(roleLabel(undefined), 'Unknown role');
});

test('suggestPages gives exact results for typos', () => {
  assert.deepEqual(suggestPages('isues'), ['issues']);
  assert.deepEqual(suggestPages('crsh'), ['crashes']);
  assert.deepEqual(suggestPages('zzz'), []);
  assert.deepEqual(suggestPages(''), []);
  assert.deepEqual(suggestPages('mod'), ['mods']); // Mod tree has no screen yet, so it is never suggested
  assert.ok(suggestPages('backup-history').includes('backups'));
});

test('suggestPages never returns more than three', () => {
  for (const q of ['c', 'a', 'e', 's', 'o', 'mo', 'in']) assert.ok(suggestPages(q).length <= 3, q);
});

test('every state title ends with WatchTower', () => {
  for (const t of Object.values(TITLES)) assert.ok(t.endsWith('WatchTower'), t);
});

test('timeOfDay is local 24-hour HH:MM:SS', () => {
  assert.equal(timeOfDay(new Date(2026, 9, 31, 9, 5, 7)), '09:05:07');
});

test('errorText: unknown error and non-JSON 200 (M4)', () => {
  assert.equal(errorText(new TypeError('x')).title, 'WatchTower hit an error it did not expect.');
  assert.equal(errorText(new ApiError(200, '/api/live', '<html>')).title, "WatchTower sent something it couldn't read.");
  assert.equal(errorText(new ApiError(0, '/api/live')).title, "WatchTower isn't answering.");
});

test('lost connection copy follows DeskErrors', async () => {
  const { LOST } = await import('../src/screens/states-copy');
  assert.equal(LOST.title, 'Can’t reach WatchTower');
  assert.equal(LOST.tag, 'No connection');
  assert.equal(LOST.note, 'Offline');
  assert.equal(LOST.recoveryLead, 'Server won’t start at all?');
  assert.equal(LOST.recoveryLink, 'Use the recovery tool');
  assert.equal(LOST.recoveryTail, 'It works without the server.');
  assert.ok(!/[\u2013\u2014]/.test(JSON.stringify(LOST)));
});

test('not found copy follows DeskErrors', async () => {
  const { NOT_FOUND } = await import('../src/screens/states-copy');
  assert.equal(NOT_FOUND.title, 'Page not found');
  assert.equal(NOT_FOUND.answer, 'There’s no page at this address.');
});
