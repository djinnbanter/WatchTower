import assert from 'node:assert/strict';
import { OWNER_ONLY_SWITCH_TEXT } from '../src/pages/settings/rulebookView';
import { test } from 'node:test';
import {
  NO_ROLLBACK_TIP,
  ROLLBACK_NOTE,
  pinView,
  shownActions,
  actionBody,
  buttonStates,
  plateLines,
  parseUpdate,
  pinProblem,
  resultWord,
  rulebookErrorLine,
  rulebookTurnOnPayload,
  sourceWord,
  statusLine,
} from '../src/pages/settings/rulebookView';

const FULL = {
  updates_enabled: true,
  source: 'official',
  pin: '1.4.0',
  loaded_version: '1.3.2',
  loaded_at: '2026-12-10T08:00:00Z',
  current_version: '1.3.2',
  previous_version: '1.3.1',
  last_check_at: '2026-12-11T09:00:00Z',
  last_result: 'ok',
  last_reason: 'Already on the newest rulebook.',
  import_result: 'failed',
  import_reason: 'The file was not signed.',
};

test('result words: ok, skipped, failed, and any other word as sent', () => {
  assert.equal(resultWord('ok'), 'Worked');
  assert.equal(resultWord('skipped'), 'Skipped');
  assert.equal(resultWord('failed'), 'Failed');
  assert.equal(resultWord('rolled_back'), 'rolled_back');
});

test('Advanced facts say only what the card lead does not: built-in and previous versions, the reason, a failed drop-in', () => {
  const lines = plateLines(parseUpdate(FULL), '2026.12.16');
  assert.deepEqual(lines, [
    { label: 'Built in', value: '2026.12.16' },
    { label: 'Previous', value: '1.3.1' },
    { label: 'Server said', value: 'Already on the newest rulebook.' },
    { label: 'Dropped-in file', value: 'Failed. The file was not signed.' },
  ]);
  assert.ok(!lines.some((l) => ['Updates', 'Pinned to', 'Source', 'Downloaded', 'Last check'].includes(l.label)));
});

test('Advanced facts from a stripped update, an odd source, and a failure the lead already shows', () => {
  assert.deepEqual(plateLines(parseUpdate({ updates_enabled: false, source: 'builtin', pin: null, last_result: null, import_result: 'ok' }), null), [
    { label: 'Built in', value: 'Unknown' },
    { label: 'Previous', value: 'None yet' },
  ]);
  assert.equal(plateLines(parseUpdate('nope'), '2026.12.16').length, 2);
  assert.equal(plateLines(parseUpdate({ source: 'file:/srv/rulebook' }), '2026.12.16').find((l) => l.label === 'From')?.value, 'file:/srv/rulebook');
  assert.ok(!plateLines(parseUpdate({ last_result: 'failed', last_reason: 'The signature did not match.' }), '2026.12.16').some((l) => l.label === 'Server said'));
  assert.equal(plateLines(parseUpdate({ last_result: 'failed', last_reason: 'Server answered 404.' }), '2026.12.16').find((l) => l.label === 'Server said')?.value, 'Server answered 404.');
  assert.equal(plateLines(parseUpdate({ import_result: 'failed' }), '1').find((l) => l.label === 'Dropped-in file')?.value, 'Failed.');
});

test('source word: the reply wins, a missing settings source reads official', () => {
  assert.equal(sourceWord('official', undefined), 'official');
  assert.equal(sourceWord('builtin', 'official'), 'builtin');
  assert.equal(sourceWord(undefined, undefined), 'official');
  assert.equal(sourceWord(undefined, ''), 'official');
  assert.equal(sourceWord(undefined, 'BuiltIn'), 'builtin');
  assert.equal(sourceWord(undefined, 'builtin'), 'builtin');
  assert.equal(sourceWord(null, 'file:/x'), 'official');
});

test('pin check: empty clears, valid passes, 65 chars and bad characters are problems', () => {
  assert.equal(pinProblem(''), null);
  assert.equal(pinProblem('   '), null);
  assert.equal(pinProblem('1.4.0-rc.1+build_5'), null);
  assert.equal(pinProblem('a'.repeat(64)), null);
  assert.match(pinProblem('a'.repeat(65)) ?? '', /64/);
  assert.match(pinProblem('1.4 0') ?? '', /letters, numbers/);
  assert.match(pinProblem('v/1') ?? '', /letters, numbers/);
});

test('buttons: viewer sees all disabled', () => {
  const b = buttonStates(parseUpdate(FULL), 'official', 'viewer', '');
  assert.deepEqual(b, { check: false, builtin: false, official: false, rollback: false, pin: false });
});

test('buttons: admin and owner can press, each by its own rule', () => {
  for (const role of ['admin', 'owner']) {
    const official = buttonStates(parseUpdate(FULL), 'official', role, '');
    assert.deepEqual(official, { check: true, builtin: true, official: false, rollback: true, pin: true });
    const builtin = buttonStates(parseUpdate({ ...FULL, source: 'builtin' }), 'builtin', role, '');
    assert.equal(builtin.builtin, false);
    assert.equal(builtin.official, true);
    const noPrev = buttonStates(parseUpdate({ ...FULL, previous_version: null }), 'official', role, '');
    assert.equal(noPrev.rollback, false);
    const badPin = buttonStates(parseUpdate(FULL), 'official', role, 'no good!');
    assert.equal(badPin.pin, false);
  }
  assert.equal(buttonStates(parseUpdate(FULL), 'official', undefined, '').check, false);
});

test('rollback copy', () => {
  assert.equal(ROLLBACK_NOTE, 'Rolling back also pins updates to that version.');
  assert.match(NO_ROLLBACK_TIP, /previous/i);
});

test('action bodies', () => {
  assert.deepEqual(actionBody('check'), { action: 'check' });
  assert.deepEqual(actionBody('rollback'), { action: 'rollback' });
  assert.deepEqual(actionBody('pin', ' 1.4.0 '), { action: 'pin', version: '1.4.0' });
  assert.deepEqual(actionBody('pin', ''), { action: 'pin', version: '' });
});

test('status line after a press: ok, skipped, failed', () => {
  assert.equal(statusLine('check', { result: 'ok', applied: true }), 'A new rulebook was installed and is now in use.');
  assert.equal(statusLine('check', { result: 'ok', applied: false }), 'You already have the newest rulebook.');
  assert.equal(statusLine('check', { result: 'skipped', last_reason: 'Updates are off.' }), 'Updates are off.');
  assert.equal(statusLine('check', { result: 'skipped' }), 'The check was skipped.');
  assert.equal(statusLine('check', { result: 'failed', last_reason: 'Could not reach the host.' }), 'Could not reach the host.');
  assert.equal(statusLine('check', { result: 'failed' }), 'The check did not finish.');
  assert.equal(statusLine('rollback', { result: 'ok', applied: true }), 'Rolled back. Updates are pinned to this version.');
  assert.equal(statusLine('rollback', { result: 'failed' }), 'The rollback did not finish.');
  assert.equal(statusLine('builtin', { result: 'ok' }), 'Now using the built-in rulebook.');
  assert.equal(statusLine('official', { result: 'ok' }), 'Now using the official rulebook.');
  assert.equal(statusLine('pin', { pin: '1.4.0' }), 'Updates are pinned to 1.4.0.');
  assert.equal(statusLine('pin', { pin: null }), 'Pin removed.');
  assert.equal(statusLine('check', {}), 'The check did not finish.');
});

test('error lines: the server sentence as sent, view-only, anything else', () => {
  const bad = 'A pinned version can only use letters, numbers, dots, dashes, plus signs and underscores.';
  const conf = 'WatchTower could not save watchtower.conf. Nothing was changed.';
  assert.equal(rulebookErrorLine({ status: 400, body: JSON.stringify({ error: bad }) }), bad);
  assert.equal(rulebookErrorLine({ status: 500, body: JSON.stringify({ error: conf }) }), conf);
  assert.equal(rulebookErrorLine({ status: 500, body: JSON.stringify({ error: 'server_error', message: conf }) }), conf);
  assert.match(rulebookErrorLine({ status: 403, body: JSON.stringify({ error: 'read_only_account' }) }), /view/i);
  assert.match(rulebookErrorLine({ status: 403, body: '' }), /view/i);
  assert.match(rulebookErrorLine(new Error('x')), /Nothing was changed/);
  assert.match(rulebookErrorLine(null), /Nothing was changed/);
});

test('pin field: a set pin shows with Clear pin; no pin shows the box and Pin, pressable only with a good version', () => {
  assert.deepEqual(pinView(parseUpdate(FULL), 'owner', ''), { pinned: '1.4.0', button: 'Clear pin', canPress: true });
  assert.deepEqual(pinView(parseUpdate({ ...FULL, pin: null }), 'admin', ''), { pinned: null, button: 'Pin', canPress: false });
  assert.deepEqual(pinView(parseUpdate({ ...FULL, pin: null }), 'admin', '2026.12.15'), { pinned: null, button: 'Pin', canPress: true });
  assert.equal(pinView(parseUpdate({ ...FULL, pin: null }), 'owner', 'a b').canPress, false);
  assert.equal(pinView(parseUpdate(FULL), 'viewer', '').canPress, false);
  const noPin = parseUpdate({ ...FULL, pin: null });
  assert.equal(buttonStates(noPin, 'official', 'owner', '').pin, false);
  assert.equal(buttonStates(parseUpdate(FULL), 'official', 'owner', '').pin, true);
  assert.equal(buttonStates(noPin, 'official', 'owner', '1.0').pin, true);
});

test('turning rulebook updates on: source is sent when missing, builtin or official, not when custom', () => {
  const on = { RULEBOOK_UPDATES: true };
  const base = { internetUse: { RULEBOOK_UPDATES: true } };
  const off = { rulebook_updates: false };
  assert.deepEqual(rulebookTurnOnPayload(on, { ...off }), { ...base, rulebookSource: 'official' });
  assert.deepEqual(rulebookTurnOnPayload(on, { ...off, rulebook_source: 'builtin' }), { ...base, rulebookSource: 'official' });
  assert.deepEqual(rulebookTurnOnPayload(on, { ...off, rulebook_source: 'official' }), { ...base, rulebookSource: 'official' });
  assert.deepEqual(rulebookTurnOnPayload(on, { ...off, rulebook_source: 'file:/rb/custom' }), base);
});

test('turning it on does nothing extra when it is already on, off, other switches, or settings are unknown', () => {
  assert.deepEqual(rulebookTurnOnPayload({ RULEBOOK_UPDATES: true }, { rulebook_updates: true }), { internetUse: { RULEBOOK_UPDATES: true } });
  assert.deepEqual(rulebookTurnOnPayload({ RULEBOOK_UPDATES: false }, { rulebook_updates: true }), { internetUse: { RULEBOOK_UPDATES: false } });
  assert.deepEqual(rulebookTurnOnPayload({ MODRINTH_LOOKUP: true }, { rulebook_updates: false }), { internetUse: { MODRINTH_LOOKUP: true } });
  assert.deepEqual(rulebookTurnOnPayload({ RULEBOOK_UPDATES: true }, undefined), { internetUse: { RULEBOOK_UPDATES: true } });
});

test('owner-only switch line is plain and says who may flip it', () => {
  assert.match(OWNER_ONLY_SWITCH_TEXT, /owner/);
  assert.doesNotMatch(OWNER_ONLY_SWITCH_TEXT, /[\u2013\u2014]/);
});

// ---- 1.7 / 6.4: the one rulebook line ----
import { rulebookLine, isNotPublished } from '../src/pages/settings/rulebookView';

const NOW = new Date('2026-12-16T12:00:00Z');
const upd = (over: Record<string, unknown>) => parseUpdate({ updates_enabled: true, source: 'official', ...over });

test('rulebookLine: built in, checked today, nothing newer, with the time', () => {
  const l = rulebookLine(upd({ last_check_at: '2026-12-16T08:00:00Z', last_result: 'ok' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(l, { text: 'Built-in rulebook 2026.12.16, checked today at 08:00, nothing newer.', tone: 'normal' });
});

test('rulebookLine: the check that downloaded a book names the download time', () => {
  const today = rulebookLine(upd({ loaded_version: '2026.12.16', loaded_at: '2026-12-16T10:32:00Z', last_check_at: '2026-12-16T10:32:04Z', last_result: 'ok' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(today, { text: 'Rulebook 2026.12.16, downloaded today at 10:32.', tone: 'normal' });
  const older = rulebookLine(upd({ loaded_version: '2026.12.20', loaded_at: '2026-12-13T09:00:00Z', last_result: 'ok' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.equal(older.text, 'Rulebook 2026.12.20, downloaded on Sun 13 Dec at 09:00.');
});

test('rulebookLine: a later check with nothing new names the check, not the download', () => {
  const l = rulebookLine(upd({ loaded_version: '2026.12.16', loaded_at: '2026-12-14T10:32:00Z', last_check_at: '2026-12-16T01:00:00Z', last_result: 'ok' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.equal(l.text, 'Rulebook 2026.12.16, checked today at 01:00, nothing newer.');
});

test('rulebookLine: a 404 reads as not published, in a muted line, by code or by sentence, with the check time', () => {
  const words = 'Built-in rulebook 2026.12.16, checked today at 01:00, none published for this version yet.';
  const at = { last_check_at: '2026-12-16T01:00:00Z' };
  const byCode = rulebookLine(upd({ ...at, last_result: 'failed', last_reason: 'Server answered 404.', last_reason_code: 'not_published' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(byCode, { text: words, tone: 'muted' });
  const bySentence = rulebookLine(upd({ ...at, last_result: 'failed', last_reason: 'Server answered 404.' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(bySentence, { text: words, tone: 'muted' });
  assert.equal(isNotPublished(upd({ last_result: 'failed', last_reason: 'Server answered 500.' })), false);
});

test('rulebookLine: another failure is serious and keeps its reason', () => {
  const l = rulebookLine(upd({ last_check_at: '2026-12-16T01:00:00Z', last_result: 'failed', last_reason: 'The signature did not match.' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(l, { text: 'The rulebook check today at 01:00 failed. The signature did not match.', tone: 'serious' });
  assert.equal(rulebookLine(upd({ last_result: 'failed' }), 'official', '2026.12.16', NOW, 'UTC').text, 'The last rulebook check failed.');
});

test('rulebookLine: pinned, staying on built-in, updates off, never checked, older check', () => {
  assert.equal(
    rulebookLine(
      upd({ pin: '2026.12.15', loaded_version: '2026.12.15', loaded_at: '2026-12-10T09:00:00Z', last_check_at: '2026-12-16T10:32:00Z', last_result: 'ok' }),
      'official',
      '2026.12.16',
      NOW,
      'UTC',
    ).text,
    'Rulebook 2026.12.15, pinned, last checked today at 10:32.',
  );
  assert.equal(rulebookLine(upd({}), 'builtin', '2026.12.16', NOW, 'UTC').text, 'Staying on the built-in rulebook 2026.12.16.');
  assert.equal(rulebookLine(parseUpdate({ updates_enabled: false }), 'official', '2026.12.16', NOW, 'UTC').text, 'Built-in rulebook 2026.12.16, with updates off.');
  assert.equal(rulebookLine(upd({}), 'official', '2026.12.16', NOW, 'UTC').text, 'Built-in rulebook 2026.12.16, not checked yet.');
  assert.equal(
    rulebookLine(upd({ last_check_at: '2026-12-13T09:00:00Z', last_result: 'ok' }), 'official', '2026.12.16', NOW, 'UTC').text,
    'Built-in rulebook 2026.12.16, checked on Sun 13 Dec at 09:00, nothing newer.',
  );
  assert.equal(rulebookLine(upd({}), 'official', null, NOW, 'UTC').text, 'The built-in rulebook, not checked yet.');
});

test('the Advanced fold shows only the source button that would change something, and Roll back only with an older book', () => {
  assert.deepEqual(shownActions(upd({}), 'official'), ['builtin']);
  assert.deepEqual(shownActions(upd({}), 'builtin'), ['official']);
  assert.deepEqual(shownActions(upd({ previous_version: '2026.12.10' }), 'official'), ['builtin', 'rollback']);
});

import { dimReason } from '../src/pages/settings/rulebookView';

test('dimReason: each dimmed control says why, and an enabled one says nothing', () => {
  const u = (over: Record<string, unknown> = {}) => parseUpdate({ updates_enabled: true, source: 'official', ...over });
  assert.equal(dimReason('builtin', u(), 'builtin', 'owner', ''), 'Already using the built-in rulebook.');
  assert.equal(dimReason('builtin', u(), 'official', 'owner', ''), null);
  assert.equal(dimReason('official', u(), 'official', 'owner', ''), 'Already using the official rulebook.');
  assert.equal(dimReason('rollback', u(), 'official', 'owner', ''), 'There is no older rulebook to go back to yet.');
  assert.equal(dimReason('rollback', u({ previous_version: '2026.12.10' }), 'official', 'owner', ''), null);
  assert.equal(dimReason('pin', u(), 'official', 'owner', ''), 'Type a version first.');
  assert.equal(dimReason('pin', u(), 'official', 'owner', 'a b'), 'Use only letters, numbers and . _ + - in a version.');
  assert.equal(dimReason('pin', u({ pin: '2026.12.10' }), 'official', 'owner', ''), null);
  assert.equal(dimReason('builtin', u(), 'official', 'viewer', ''), 'Only admins and the owner can change this.');
});

import { ACTION_HELP, actionLabel, rulebookHead } from '../src/pages/settings/rulebookView';

test('card lead: the version in use, then one meta line, by state', () => {
  const down = rulebookHead(upd({ loaded_version: '2026.12.16', loaded_at: '2026-12-16T10:32:00Z', last_check_at: '2026-12-16T10:32:04Z', last_result: 'ok' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(down, { version: '2026.12.16', meta: 'Official · downloaded today 10:32 · last check worked', tone: 'normal', detail: null });
  const later = rulebookHead(upd({ loaded_version: '2026.12.16', loaded_at: '2026-12-14T10:32:00Z', last_check_at: '2026-12-16T01:00:00Z', last_result: 'ok' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.equal(later.meta, 'Official · downloaded Mon 14 Dec 10:32 · checked today 01:00, nothing newer');
  const missing = rulebookHead(upd({ last_check_at: '2026-12-16T01:00:00Z', last_result: 'failed', last_reason: 'Server answered 404.' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(missing, { version: '2026.12.16', meta: 'Built-in · checked today 01:00, none published for this version yet', tone: 'muted', detail: null });
  const bad = rulebookHead(upd({ last_check_at: '2026-12-16T01:00:00Z', last_result: 'failed', last_reason: 'The signature did not match.' }), 'official', '2026.12.16', NOW, 'UTC');
  assert.deepEqual(bad, { version: '2026.12.16', meta: 'Built-in · check failed today 01:00', tone: 'serious', detail: 'The signature did not match.' });
  const pinned = rulebookHead(
    upd({ pin: '2026.12.15', loaded_version: '2026.12.15', loaded_at: '2026-12-16T09:12:00Z', last_check_at: '2026-12-16T10:32:04Z', last_result: 'ok' }),
    'official',
    '2026.12.16',
    NOW,
    'UTC',
  );
  assert.equal(pinned.version, '2026.12.15');
  assert.equal(pinned.meta, 'Official · pinned · downloaded today 09:12 · checked today 10:32, nothing newer');
  assert.equal(rulebookHead(upd({ loaded_version: '2026.12.16' }), 'builtin', '2026.12.10', NOW, 'UTC').version, '2026.12.10');
  assert.equal(rulebookHead(upd({}), 'builtin', '2026.12.10', NOW, 'UTC').meta, 'Built-in, by choice · not checked yet');
  assert.equal(rulebookHead(parseUpdate({ updates_enabled: false }), 'official', '2026.12.10', NOW, 'UTC').meta, 'Built-in · updates off');
  assert.equal(rulebookHead(parseUpdate({ updates_enabled: false }), 'official', '2026.12.10', NOW, 'UTC', true).meta, 'Built-in · updates off. Turn on updates to check.');
  assert.equal(rulebookHead(down404(), 'official', '2026.12.16', NOW, 'UTC', true).meta, 'Built-in · checked today 01:00, none published for this version yet');
});

test('actions name the version they move to and say what they do', () => {
  assert.equal(actionLabel('builtin', upd({}), '2026.12.16'), 'Use built-in 2026.12.16');
  assert.equal(actionLabel('builtin', upd({}), null), 'Stay on built-in');
  assert.equal(actionLabel('rollback', upd({ previous_version: '2026.12.15' }), null), 'Roll back to 2026.12.15');
  assert.equal(actionLabel('rollback', upd({}), null), 'Roll back to previous');
  assert.equal(actionLabel('official', upd({}), null), 'Use official');
  assert.equal(ACTION_HELP.rollback, ROLLBACK_NOTE);
});

function down404() {
  return upd({ last_check_at: '2026-12-16T01:00:00Z', last_result: 'failed', last_reason: 'Server answered 404.' });
}
