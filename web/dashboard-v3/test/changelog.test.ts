import assert from 'node:assert/strict';
import { test } from 'node:test';
import { cleanChangelog } from '../src/pages/mods/changelog';

test('cleanChangelog turns the Create 6.0.0 shape into plain lines', () => {
  const md = '----\n#### Fixes\n- Fixed [belts](https://x) <b>dupe</b>\n\n\n- Other';
  assert.deepEqual(cleanChangelog(md), ['Fixes', '• Fixed belts dupe', '• Other']);
});

test('cleanChangelog cuts to maxLines', () => {
  const md = '#### Fixes\n- One\n- Two\n- Three';
  assert.deepEqual(cleanChangelog(md, 2), ['Fixes', '• One']);
});

test('cleanChangelog handles star bullets, rules, CRLF and empty input', () => {
  assert.deepEqual(cleanChangelog('===\r\n* A\r\n***\r\n* B\r\n'), ['• A', '• B']);
  assert.deepEqual(cleanChangelog(''), []);
  assert.deepEqual(cleanChangelog('   \n\n'), []);
});

test('cleanChangelog drops image marks but keeps link text', () => {
  assert.deepEqual(cleanChangelog('See [the wiki](https://example.org/w) now ![pic](https://x/p.png)'), ['See the wiki now']);
});
