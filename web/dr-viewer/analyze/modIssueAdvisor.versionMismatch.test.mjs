// AMP pack, defect 6: the advice for a version mismatch names the installed parent mod.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { analyzeModIssues } from './modIssueAdvisor.js';

const here = dirname(fileURLToPath(import.meta.url));
const book = JSON.parse(gunzipSync(readFileSync(join(here, '..', 'rulebook', 'builtin.json.gz'))).toString('utf8'));

const row = { mod_id: 'thirstcanteen', total: 13, boot_only: true, by_category: { mod_version_mismatch: 12, logger_error: 1 } };

test('names the parent mod and its version when it is installed', () => {
  const optional = {
    mods: [{ id: 'thirst', name: 'Thirst Was Taken', version: '1.21.1-2.1.5' }, { id: 'create', version: '6.0' }],
    mod_log_errors: [row],
  };
  const rec = analyzeModIssues(optional, undefined, book).recommendations[0];
  assert.equal(rec.category, 'mod_version_mismatch');
  const all = JSON.stringify(rec);
  assert.ok(all.includes('Thirst Was Taken') && all.includes('1.21.1-2.1.5'), all);
  assert.ok(!all.toLowerCase().includes('corrupt'), all);
  assert.equal(rec.parent_mod, 'Thirst Was Taken');
});

test('still gives advice when no parent is installed', () => {
  const rec = analyzeModIssues({ mods: [{ id: 'create', version: '6.0' }], mod_log_errors: [row] }, undefined, book)
    .recommendations[0];
  assert.ok(rec.fix.length > 10);
  assert.equal(rec.parent_mod, undefined);
});

// LL2 #1: a boot-only version mismatch alone is info, not a failed mod. (The DR viewer has no blocking field.)
test('a boot-only version mismatch alone is info and not severe', () => {
  const alone = { mod_id: 'pride', total: 1, boot_only: true, by_category: { mod_version_mismatch: 1 } };
  const res = analyzeModIssues({ mod_log_errors: [alone] }, undefined, book);
  assert.equal(res.recommendations[0].severity, 'info');
  assert.equal(res.severeIssues.length, 0);
});

// LL4 #2: the line alone carries no action and no remove-the-mod steps. Twin of AccessTransformerQuietTest.
test('a version mismatch alone has no action and quiet steps, and says it keeps loading', () => {
  for (const bootOnly of [false, true]) {
    const alone = { mod_id: 'examplemod', total: 1, boot_only: bootOnly, by_category: { mod_version_mismatch: 1 } };
    const rec = analyzeModIssues({ mod_log_errors: [alone] }, undefined, book).recommendations[0];
    assert.equal(rec.action, undefined, JSON.stringify(rec));
    assert.equal(rec.action_detail, undefined);
    // LL4 task 14: the steps of the issue row.
    assert.deepEqual(rec.fix_steps, ['If the server runs and nothing is missing in play, you do not have to do anything.',
      'Do not remove examplemod because of this line.', 'If examplemod fails later, tell its author.']);
    assert.equal(rec.severity, 'info');
    assert.ok(/access transformer/.test(rec.why) && /keeps loading/.test(rec.why + rec.fix), rec.why + rec.fix);
    assert.ok(/tell its author/.test(rec.fix), rec.fix);
  }
});

test('a version mismatch with other errors from the same mod needs a look and says no update and no remove', () => {
  const row2 = { mod_id: 'examplemod', total: 13, by_category: { mod_version_mismatch: 12, logger_error: 1 } };
  const rec = analyzeModIssues({ mod_log_errors: [row2] }, undefined, book).recommendations[0];
  assert.equal(rec.action, undefined);
  assert.equal(rec.action_needed, true);
  assert.doesNotMatch(JSON.stringify(rec), /[Rr]emove/);
  const failed = { mod_id: 'examplemod', total: 4, by_category: { mod_version_mismatch: 1, mod_load_failed: 3 } };
  // LL4 task 14: a failed load stays severe; the line does not say that an update is the fix.
  const res = analyzeModIssues({ mod_log_errors: [failed] }, undefined, book);
  assert.equal(res.recommendations[0].action, undefined);
  assert.equal(res.severeIssues.length, 1);
});

// LL4 #2 at boot: the DR startup scan treats the access transformer line as quiet.
import { scanStartupProfile } from './startupProfileScanner.js';

const AT_BOOT = '[12:00:01] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access transformer file META-INF/accesstransformer.cfg provided by mod examplemod does not exist!';
const START_BOOT = '[12:00:00] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21';
const LOAD_BOOT = '[12:00:02] [main/ERROR] [net.neoforged.fml.loading.ModSorter/]: Mod loading has failed: Mod (examplemod) requires othermod 2.0 or above';

test('boot: the access transformer line alone is mod_version_mismatch and not blocking', () => {
  const errors = scanStartupProfile([START_BOOT, AT_BOOT]).errors;
  assert.equal(errors.length, 1);
  assert.equal(errors[0].kind, 'mod_version_mismatch');
  assert.equal(errors[0].blocking, false);
});

test('boot: a load failure from the same mod stays blocking', () => {
  const errors = scanStartupProfile([START_BOOT, AT_BOOT, LOAD_BOOT]).errors;
  const failed = errors.find((e) => e.kind === 'mod_load_failed');
  assert.ok(failed);
  assert.equal(failed.blocking, true);
});

test('boot: one row per mod, the worse kind wins in either order', () => {
  for (const lines of [[START_BOOT, AT_BOOT, LOAD_BOOT], [START_BOOT, LOAD_BOOT, AT_BOOT]]) {
    const errors = scanStartupProfile(lines).errors;
    assert.equal(errors.length, 1, JSON.stringify(errors));
    assert.equal(errors[0].kind, 'mod_load_failed');
    assert.equal(errors[0].blocking, true);
  }
});

test('a quiet row says action_needed false, a severe one true', () => {
  const run = (total, cats) => analyzeModIssues(
    { mod_log_errors: [{ mod_id: 'examplemod', total, by_category: cats, sample_line: 'x' }] }, undefined, book,
  ).recommendations[0];
  assert.equal(run(1, { mod_version_mismatch: 1 }).action_needed, false);
  assert.equal(run(13, { mod_version_mismatch: 12, logger_error: 1 }).action_needed, true);
});
