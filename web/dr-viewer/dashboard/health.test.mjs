import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

// labels.js and health.js are plain browser scripts (const Labels, const Health); load them into one context.
const here = new URL('.', import.meta.url);
const src = ['labels.js', 'acks.js', 'health.js'].map((f) => fs.readFileSync(new URL(f, here), 'utf8')).join('\n');
const ctx = vm.createContext({
  document: {},
  ClientModIgnores: { hasClientNoiseConcern: () => false, effectiveSummary: () => null },
});
const { Labels, Health } = vm.runInContext(`${src}\n;({ Labels, Health })`, ctx);

test('prideIsNotABrokenJar', () => {
  const facts = { optional: { mod_log_errors: [{ mod_id: 'pride' }] } };
  assert.equal(Health.modDriver(facts, {}), null);
  assert.notEqual(Labels.modAlertTitle('pride', 'other'), 'Broken mod file');
});

test('a corrupt category still gives the mod load driver', () => {
  const facts = { optional: { mod_log_errors: [{ mod_id: 'pride', by_category: { mod_corrupt: 1 } }] } };
  assert.equal(Health.modDriver(facts, {}).id, 'MOD_LOAD_FAILED');
});

// R63 / 23 Nov ruling: every unreviewed crash is Critical in the DR viewer, as on the dashboard.
// A crash from before the last start is no longer called historical.
test('unreviewedCrashIsCriticalEvenIfOld', () => {
  const facts = { optional: { crash_summaries: [{ file: 'crash-reports/crash-2026-06-16_12.00.00-server.txt', historical: true }] } };
  const driver = Health.crashDriver(facts, {});
  assert.equal(driver.severity, 'critical');
  assert.equal(driver.historical, false);
  const item = Health.buildActionQueue(facts, {}, {}).find((i) => i.key === 'crash:unreviewed');
  assert.ok(item, 'the crash item is in the action queue');
  assert.equal(item.severity, 'critical');
  assert.equal(item.tier, 'now');
});

// R15b D45: a Java bundle carries rule ids; the viewer titles them like the rules do.
test('the three rule ids a Java bundle carries have their own titles', () => {
  assert.equal(Labels.issueTitle('issue.server.crash-loop'), 'Crash loop');
  assert.equal(Labels.issueTitle('issue.crash.report-missing'), 'Failure with no crash report');
  assert.equal(Labels.issueTitle('issue.mod.set-changed'), 'Mod set changed');
});
