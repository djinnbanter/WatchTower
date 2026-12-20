import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ApiError } from '../src/api/client';
import {
  accountChecklist,
  canSubmit,
  changeErrorText,
  checkNewAccount,
  BIND_EXPOSED_TITLE,
  SESSION_NOT_KEPT,
  bootErrorFor,
  codeRejected,
  gateMoved,
  isBadCredentials,
  signInErrorText,
  submitState,
  totpErrorText,
} from '../src/screens/auth-copy';

const err = (status: number, code?: string) => new ApiError(status, '/api/auth/login', '', code);

test('signInErrorText: wrong credentials', () => {
  assert.deepEqual(signInErrorText(err(401, 'invalid_credentials')), {
    title: 'Wrong username or password.',
    detail: 'After 5 wrong tries in 15 minutes, sign-in from this address pauses for 15 minutes.',
  });
});

test('signInErrorText: too many attempts', () => {
  assert.deepEqual(signInErrorText(err(429, 'too_many_attempts')), {
    title: 'Too many sign-in attempts.',
    detail: 'Wait about 15 minutes, then try again.',
  });
});

test('signInErrorText: password file unreadable names the reset command', () => {
  const t = signInErrorText(err(503, 'auth_unavailable'));
  assert.equal(t.title, "WatchTower couldn't read the password file.");
  assert.match(t.detail ?? '', /\/watchtower dashboard reset-password/);
});

test('signInErrorText: cross-site says the address does not match', () => {
  const t = signInErrorText(err(403, 'cross_site'));
  assert.equal(t.title, "This address doesn't match the one WatchTower runs on.");
  assert.match(t.detail ?? '', /Host header/);
});

test('signInErrorText: no answer and everything else', () => {
  assert.equal(signInErrorText(err(0)).title, "WatchTower isn't answering.");
  assert.equal(signInErrorText(err(400)).title, 'Sign-in failed. Check your username and password.');
  assert.equal(signInErrorText(new Error('x')).title, "WatchTower isn't answering.");
});

test('totpErrorText', () => {
  assert.deepEqual(totpErrorText(err(401, 'invalid_code')), {
    title: "That code didn't work.",
    detail: 'Codes change every 30 seconds, so use the one showing now.',
  });
  assert.equal(totpErrorText(err(401, 'session_expired')).backToLogin, true);
  assert.equal(totpErrorText(err(401, 'invalid_code')).backToLogin, undefined);
  assert.deepEqual(totpErrorText(err(429, 'too_many_codes')), {
    title: 'Too many codes tried.',
    detail: 'Wait 15 minutes, then sign in again.',
  });
});

test('checkNewAccount: default name and short password', () => {
  const p = checkNewAccount('watchtower', 'short', 'short');
  assert.equal(p.length, 2);
  assert.match(p[0], /other than/);
  assert.match(p[1], /at least 8/);
});

test('checkNewAccount: only a mismatch', () => {
  assert.deepEqual(checkNewAccount('ella_m', 'lantern-2026', 'lantern-2027'), ["The two passwords don't match."]);
  assert.deepEqual(checkNewAccount('ella_m', 'lantern-2026', 'lantern-2026'), []);
});

test('checkNewAccount: name length and characters', () => {
  assert.ok(checkNewAccount('ab', 'lantern-2026', 'lantern-2026').some((m) => /3 to 32/.test(m)));
  assert.ok(checkNewAccount('x'.repeat(33), 'lantern-2026', 'lantern-2026').some((m) => /3 to 32/.test(m)));
  assert.ok(checkNewAccount('el la', 'lantern-2026', 'lantern-2026').some((m) => /letters, numbers/.test(m)));
  assert.ok(checkNewAccount('WatchTower', 'lantern-2026', 'lantern-2026').some((m) => /other than/.test(m)));
});

test('accountChecklist ticks each rule on its own', () => {
  const c = accountChecklist('ella_m', 'short', 'short');
  assert.deepEqual(c.map((x) => x.ok), [true, false, true]);
  assert.equal(c.length, 3);
});

test('changeErrorText', () => {
  assert.equal(changeErrorText(err(401, 'invalid_password')).title, "That isn't your current password.");
  assert.equal(changeErrorText(err(429, 'too_many_attempts')).title, 'Too many attempts.');
  assert.equal(changeErrorText(err(0)).title, "WatchTower isn't answering.");
});

test('canSubmit is false while pending or a field is empty', () => {
  assert.equal(canSubmit(true, ['a', 'b']), false);
  assert.equal(canSubmit(false, ['a', '']), false);
  assert.equal(canSubmit(false, ['a', 'b']), true);
});

test('accountChecklist: match item is not ticked while the confirm field is empty', () => {
  const items = accountChecklist('', '', '');
  assert.equal(items[2].ok, false);
  assert.equal(accountChecklist('ella_m', 'lantern-2026', 'lantern-2026')[2].ok, true);
  assert.equal(accountChecklist('ella_m', 'lantern-2026', 'lantern-2027')[2].ok, false);
});

test('totpErrorText: no answer, server error and two-step off each get their own line', () => {
  assert.equal(totpErrorText(err(0)).title, "WatchTower isn't answering.");
  assert.equal(totpErrorText(err(500)).title, 'Something went wrong on the server. Try again.');
  assert.equal(totpErrorText(err(503)).title, 'Something went wrong on the server. Try again.');
  const off = totpErrorText(err(400, 'totp_not_enabled'));
  assert.equal(off.title, "Two-step sign-in isn't turned on for this account.");
  assert.equal(off.backToLogin, true);
});

test('submitState: a second submit while pending is ignored', () => {
  const first = submitState('idle', 'submit');
  assert.deepEqual(first, { state: 'pending', send: true });
  assert.deepEqual(submitState(first.state, 'submit'), { state: 'pending', send: false });
});

test('submitState: a failure such as 429 ends pending so the button enables again', () => {
  assert.deepEqual(submitState('pending', 'fail'), { state: 'idle', send: false });
});

test('submitState: success stays pending until the gate moves', () => {
  assert.deepEqual(submitState('pending', 'success'), { state: 'pending', send: false });
});

test('bind warning names no port: the signed-out screen cannot know the server port (v2 fallback)', () => {
  assert.equal(BIND_EXPOSED_TITLE, 'The dashboard port is open on every network this machine is on.');
  assert.doesNotMatch(BIND_EXPOSED_TITLE, /[0-9]/);
});

test('signInErrorText: a server error never blames the password', () => {
  for (const status of [500, 502, 503]) {
    const t = signInErrorText(err(status));
    assert.equal(t.title, 'Something went wrong on the server. Try again.', String(status));
    assert.doesNotMatch(t.title, /username|password/);
  }
});

test('bootErrorFor: a session failure other than no answer shows on the sign-in frame', () => {
  assert.equal(bootErrorFor(undefined, undefined), undefined);
  assert.equal(bootErrorFor(undefined, err(0)), undefined);
  assert.equal(bootErrorFor(undefined, err(401)), undefined);
  assert.equal(bootErrorFor({ authenticated: false } as never, err(503, 'auth_unavailable')), undefined);
  const unavailable = bootErrorFor(undefined, err(503, 'auth_unavailable'));
  assert.equal(unavailable?.title, "WatchTower couldn't read the password file.");
  assert.match(unavailable?.detail ?? '', /reset-password/);
  const proxy = bootErrorFor(undefined, err(502));
  assert.equal(proxy?.title, 'That request failed.');
  assert.match(proxy?.detail ?? '', /502/);
  assert.equal(bootErrorFor(undefined, err(200))?.title, "WatchTower sent something it couldn't read.");
});

test('isBadCredentials: only a wrong username or password marks the fields', () => {
  assert.equal(isBadCredentials(err(401, 'invalid_credentials')), true);
  for (const e of [err(429, 'too_many_attempts'), err(0), err(503, 'auth_unavailable'), err(500), err(403, 'cross_site'), new Error('x')]) {
    assert.equal(isBadCredentials(e), false);
  }
});

test('codeRejected: only a refused code marks the code field', () => {
  assert.equal(codeRejected(err(401, 'invalid_code')), true);
  for (const e of [err(429, 'too_many_codes'), err(0), err(500), err(403, 'cross_site'), err(401, 'session_expired'), new Error('x')]) {
    assert.equal(codeRejected(e), false);
  }
});

test('a sign-in that does not move the gate returns the form to idle with a plain error', () => {
  assert.deepEqual(submitState('pending', 'stuck'), { state: 'idle', send: false });
  assert.equal(SESSION_NOT_KEPT.title, 'Signed in, but the browser did not keep the session. Check that cookies are allowed for this address, then try again.');
  assert.equal(gateMoved('login', undefined), false);
  assert.equal(gateMoved('login', { authenticated: false } as never), false);
  assert.equal(gateMoved('login', { authenticated: true, role: 'owner' } as never), true);
  assert.equal(gateMoved('login', { authenticated: true, totp_required: true, role: 'owner' } as never), true);
  assert.equal(gateMoved('totp', { authenticated: true, totp_required: true, role: 'owner' } as never), false);
  assert.equal(gateMoved('change', { authenticated: true, must_change_password: true, role: 'owner' } as never), false);
  assert.equal(gateMoved('totp', { authenticated: true, role: 'owner' } as never), true);
});
