import assert from 'node:assert/strict';
import { test } from 'node:test';
import { buildVersion, formatBuildVersion, parseModVersion } from '../src/screens/version';

test('formatBuildVersion keeps the full string, dev suffix included', () => {
  assert.equal(formatBuildVersion('1.0.0-alpha.3+dev.ab12cd'), '1.0.0-alpha.3+dev.ab12cd');
  assert.equal(formatBuildVersion(' 1.0.0 '), '1.0.0');
});

test('formatBuildVersion: missing or empty gives undefined', () => {
  assert.equal(formatBuildVersion(undefined), undefined);
  assert.equal(formatBuildVersion(''), undefined);
  assert.equal(formatBuildVersion('   '), undefined);
});

test('parseModVersion reads mod_version and ignores comments', () => {
  const text = ['# mod_version=9.9.9', '! mod_version=8.8.8', 'org.gradle.jvmargs=-Xmx2g', 'mod_version=1.0.0-alpha.2', 'other=1'].join('\r\n');
  assert.equal(parseModVersion(text), '1.0.0-alpha.2');
});

test('parseModVersion: spaces around the equals sign, and no line at all', () => {
  assert.equal(parseModVersion('mod_version = 1.2.3'), '1.2.3');
  assert.equal(parseModVersion('mod_version_other=1.2.3'), undefined);
  assert.equal(parseModVersion('mod_version='), undefined);
  assert.equal(parseModVersion(''), undefined);
});

test('buildVersion is undefined when no build constant exists (never a made up number)', () => {
  assert.equal(buildVersion(), undefined);
});
