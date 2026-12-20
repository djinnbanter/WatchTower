import assert from 'node:assert/strict';
import test from 'node:test';
import { iconLetter, iconSources, pickIconSource, problemCountLabel } from '../src/pages/mods/icon';

test('icon sources: Modrinth first, then the jar route', () => {
  const s = iconSources({ id: 'create', modrinthIconUrl: 'https://cdn.modrinth.com/data/x/icon.png' });
  assert.deepEqual(s, ['https://cdn.modrinth.com/data/x/icon.png', '/api/mods/icon?id=create']);
});

test('icon sources: ignores non-https urls and encodes the id', () => {
  assert.deepEqual(iconSources({ id: 'a b', modrinthIconUrl: 'http://evil.test/i.png' }), ['/api/mods/icon?id=a%20b']);
});

test('pickIconSource walks the list then gives null', () => {
  const s = ['a', 'b'];
  assert.equal(pickIconSource(s, 0), 'a');
  assert.equal(pickIconSource(s, 1), 'b');
  assert.equal(pickIconSource(s, 2), null);
});

test('iconLetter and problemCountLabel', () => {
  assert.equal(iconLetter('  create'), 'C');
  assert.equal(iconLetter('???'), '?');
  assert.equal(problemCountLabel(1), '1 problem');
  assert.equal(problemCountLabel(3), '3 problems');
});

test('icon sources: lookup off gives no source, so the letter tile shows', () => {
  assert.deepEqual(iconSources({ id: 'create', modrinthIconUrl: 'https://cdn.modrinth.com/data/x/icon.png' }, { lookupOn: false }), []);
  assert.deepEqual(iconSources({ id: 'create' }, { lookupOn: true }), ['/api/mods/icon?id=create']);
});
