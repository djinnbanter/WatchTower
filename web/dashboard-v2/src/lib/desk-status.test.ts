import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { gradeLetter, formatUptime, resolveDeskServerName, scorecardTone } from './desk-status.ts';

describe('resolveDeskServerName', () => {
  it('prefers overview-meta.server_name', () => {
    assert.equal(
      resolveDeskServerName({ server_name: 'alpha' }, { meta: { hostname: 'demo-server' } }),
      'alpha',
    );
  });

  it('uses facts.server.name then facts.meta.hostname', () => {
    assert.equal(
      resolveDeskServerName({}, { server: { name: 'from-server' }, meta: { hostname: 'demo-server' } }),
      'from-server',
    );
    assert.equal(resolveDeskServerName({}, { meta: { hostname: 'demo-server' } }), 'demo-server');
  });

  it('returns empty when nothing is present (never create-smp)', () => {
    assert.equal(resolveDeskServerName({}, {}), '');
  });
});

describe('formatUptime', () => {
  it('formats multi-day and hours like shipping formatDuration', () => {
    assert.equal(formatUptime(136800), '38h 0m');
    assert.equal(formatUptime(86400), '24h 0m');
    assert.equal(formatUptime(90), '1m');
    assert.equal(formatUptime(null), '');
  });
});

describe('scorecardTone', () => {
  it('maps scorecard.grade strings only', () => {
    assert.equal(scorecardTone('critical'), 'danger');
    assert.equal(scorecardTone('warning'), 'warn');
    assert.equal(scorecardTone('ok'), 'ok');
    assert.equal(scorecardTone('good'), 'ok');
    assert.equal(scorecardTone(''), 'default');
  });

  it('maps the words the jar sends', () => {
    assert.equal(scorecardTone('healthy'), 'ok');
    assert.equal(scorecardTone('degraded'), 'warn');
    assert.equal(scorecardTone('Critical'), 'danger');
  });
});

describe('gradeLetter', () => {
  it('derives a letter from the status when the server sends none', () => {
    assert.equal(gradeLetter('', 'critical'), 'F');
    assert.equal(gradeLetter('', 'degraded'), 'C');
    assert.equal(gradeLetter('', 'healthy'), 'A');
  });

  it('keeps a server letter and stays empty for an unknown status', () => {
    assert.equal(gradeLetter('D', 'critical'), 'D');
    assert.equal(gradeLetter('—', 'degraded'), 'C');
    assert.equal(gradeLetter('', ''), '');
  });
});
