import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { inboxOpenTarget, parseInboxPayload } from './parse';

describe('parseInboxPayload', () => {
  it('reads items', () => {
    const rows = parseInboxPayload({
      items: [
        {
          id: 'crash:abc',
          kind: 'crash_group',
          title: 'Watchdog (2×)',
          body: 'Two unreviewed crashes',
          href: '?tab=crashes&group=abc',
          meta: { fingerprint: 'abc' },
        },
      ],
    });
    assert.equal(rows.length, 1);
    assert.equal(rows[0].id, 'crash:abc');
    assert.equal(rows[0].kind, 'crash_group');
  });

  it('returns empty for missing items', () => {
    assert.deepEqual(parseInboxPayload({}), []);
  });
});

describe('inboxOpenTarget', () => {
  it('opens crashes for crash_group', () => {
    const t = inboxOpenTarget({
      id: 'crash:abc',
      kind: 'crash_group',
      title: 'x',
      body: '',
      meta: { fingerprint: 'abc' },
    });
    assert.deepEqual(t, { kind: 'desk', tab: 'crashes', group: 'abc' });
  });

  it('opens settings about for update_check', () => {
    const t = inboxOpenTarget({
      id: 'update',
      kind: 'update_check',
      title: 'x',
      body: '',
    });
    assert.deepEqual(t, { kind: 'desk', tab: 'settings', panel: 'about' });
  });

  it('opens external http href', () => {
    const t = inboxOpenTarget({
      id: 'mod_update:create',
      kind: 'mod_update',
      title: 'x',
      body: '',
      href: 'https://modrinth.com/mod/create',
    });
    assert.equal(t?.kind, 'external');
    if (t?.kind === 'external') assert.equal(t.url, 'https://modrinth.com/mod/create');
  });
});
