import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { EDITABLE_KEYS, pickEditable, toSettingsWritePayload } from './conf-payload';

describe('toSettingsWritePayload', () => {
  it('emits camelCase write keys from snake form fields', () => {
    const out = toSettingsWritePayload({ tps_warn: 18.5, cpu_display: 'panel' });
    assert.equal(out.tpsWarn, 18.5);
    assert.equal(out.cpuDisplay, 'panel');
    assert.equal('tps_warn' in out, false);
  });

  it('omits keys that were not in the form', () => {
    const out = toSettingsWritePayload({});
    assert.equal(Object.keys(out).length, 0);
  });
});

describe('pickEditable', () => {
  it('keeps only EDITABLE_KEYS', () => {
    const picked = pickEditable({ tps_warn: 19, hostname: 'nope', extra: 1 });
    assert.equal(picked.tps_warn, 19);
    assert.equal('hostname' in picked, false);
    assert.ok(EDITABLE_KEYS.includes('tps_warn'));
  });
});

describe('EDITABLE_KEYS', () => {
  it('does not include lookback — Settings Save stays read-only', () => {
    assert.equal((EDITABLE_KEYS as readonly string[]).includes('lookback_hours'), false);
    assert.equal((EDITABLE_KEYS as readonly string[]).includes('lookbackHours'), false);
  });
});
