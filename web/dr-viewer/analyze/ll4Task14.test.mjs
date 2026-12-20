// LL4 task 14: a data file error says the file and what the log proves. Shared cases with Ll4Task14Test.java.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { aggregateModLogErrors } from './modErrorCategory.js';
import { analyzeModIssues } from './modIssueAdvisor.js';
import { classifyServerConfig, classifyUnsupportedClassVersion } from './crashClassifier.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

const SHARED = JSON.parse(fs.readFileSync(new URL('../../../samples/rulebook-conformance/ll4-task14.json', import.meta.url), 'utf8'));
const book = await loadBuiltinBundle();

function advice(c) {
  const rows = aggregateModLogErrors(c.lines, c.installed.length ? new Set(c.installed) : null);
  return analyzeModIssues({ mod_log_errors: rows }, book.text, book).recommendations.find((r) => r.mod_id === c.mod);
}

for (const c of SHARED.cases) {
  test(`data cause: ${c.id}`, () => {
    const rec = advice(c);
    assert.ok(rec, 'a row of the mod');
    if (c.advice_severity) {
      assert.equal(rec.severity, c.advice_severity);
      assert.notEqual(rec.action_needed, true);
    }
    if (c.why === null) {
      assert.doesNotMatch(`${rec.why} ${rec.fix}`, /The game could not load/);
      return;
    }
    assert.equal(rec.why, c.why);
    assert.deepEqual(rec.fix_steps, c.steps);
    assert.equal(rec.fix, c.fix ?? (/^Back up the server first./.test(c.steps[0]) ? `${c.steps[0]} ${c.steps[1]}` : c.steps[1]));
    for (const k of ['install_hint', 'action', 'action_detail']) assert.equal(k in rec, false, k);
  });
}

for (const c of SHARED.row_cases) {
  test(`rows of one mod: ${c.id}`, () => {
    for (const rows of [c.rows, [...c.rows].reverse()]) {
      const out = analyzeModIssues({ mod_log_errors: rows }, book.text, book);
      assert.equal(out.recommendations.length, 1);
      const rec = out.recommendations[0];
      assert.equal(rec.why, c.why);
      assert.deepEqual(rec.fix_steps, c.steps);
      assert.equal(rec.count, c.total);
      assert.equal(out.severeIssues.length, 1);
    }
  });
}

test('a lone error line of a mod asks for no update', () => {
  const rec = advice({ lines: ['[01Dec2026 10:00:00.000] [Server thread/ERROR] [alphamod/]: Something broke'], installed: ['alphamod'], mod: 'alphamod' });
  assert.doesNotMatch(`${rec.why} ${rec.fix} ${rec.install_hint}`, /[Uu]pdate|[Rr]emove/);
});

test('a crash row shows no config path that leaves the server folder', () => {
  const of = (p) => classifyServerConfig(`net.neoforged.fml.config.ConfigTracker$ConfigLoadingException: Failed loading config file ${p} of type SERVER for modid alphamod\nCaused by: com.electronwill.nightconfig.core.io.ParsingException: x\n`, null);
  for (const p of ['../../x/alpha.toml', 'a/../../x.toml', '/etc/x/alpha.toml', 'C:/Users/x/alpha.toml', 'C:\\x\\alpha.toml', '..\\x\\alpha.toml']) {
    const c = JSON.stringify(of(p));
    assert.doesNotMatch(c, /alpha\.toml|x\.toml|move it/);
    assert.match(c, /Back up the server first\./);
  }
  assert.match(JSON.stringify(of('alphamod-server.toml')), /alphamod-server.toml.*move it/);
});

const RECREATE = 'java.lang.RuntimeException: Failed to recreate config file supplementaries-common.toml of type COMMON for modid supplementaries\nCaused by: java.nio.file.AccessDeniedException: config/supplementaries-common.toml';
const CREATE_DEFAULT = 'java.lang.RuntimeException: Failed to create default config file examplemod-server.toml of type SERVER for modid examplemod\nCaused by: java.io.IOException: No space left on device';
const RECREATE_WARN = "[22Sep2026 15:52:01.227] [modloading-worker-0/WARN] [net.neoforged.fml.config.ConfigTracker/CONFIG]: Failed to load config supplementaries-common.toml: com.electronwill.nightconfig.core.io.ParsingException: Invalid bare key: '='. Attempting to recreate";

test('neoForgeRecreateFailureIsNarrated', () => {
  const c = classifyServerConfig(RECREATE, null, new Set(['supplementaries']));
  assert.ok(c);
  assert.equal(c.details.config_file, 'supplementaries-common.toml');
  assert.equal(c.details.config_type, 'COMMON');
  assert.doesNotMatch(JSON.stringify(c.fix_hints), /ParsingException/);
});

test('neoForgeCreateDefaultFailureIsNarrated', () => {
  const c = classifyServerConfig(CREATE_DEFAULT, null, new Set(['examplemod']));
  assert.ok(c);
  assert.equal(c.details.config_file, 'examplemod-server.toml');
  assert.equal(c.details.config_type, 'SERVER');
});

test('recreateWarnLineIsNotNarrated', () => {
  assert.equal(classifyServerConfig(RECREATE_WARN, null, new Set(['supplementaries'])), null);
});

test('forgeClientTypeIsRead', () => {
  const c = classifyServerConfig('net.minecraftforge.fml.config.ConfigFileTypeHandler$ConfigLoadingException: Failed loading config file modelfix-client.toml of type CLIENT for modid modelfix\nCaused by: com.electronwill.nightconfig.core.io.ParsingException: x\n', null, new Set(['modelfix']));
  assert.ok(c);
  assert.equal(c.details.config_type, 'CLIENT');
});

test('moduleDescriptorVersionIsJavaTooOld', () => {
  const c = classifyUnsupportedClassVersion('Caused by: java.lang.module.InvalidModuleDescriptorException: Unsupported major.minor version 65.0', null);
  assert.ok(c);
  assert.equal(c.failure_kind, 'platform_mismatch');
  assert.equal(c.details.java_mismatch.compiled_java, 21);
  assert.deepEqual(c.fix_hints, ['text.crash.hint.java_version_module']);
  assert.equal(classifyUnsupportedClassVersion('Caused by: java.lang.module.InvalidModuleDescriptorException: Unsupported major.minor version 52.0', null), null);
});
