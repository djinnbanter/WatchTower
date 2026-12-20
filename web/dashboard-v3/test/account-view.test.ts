import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  ZONE_DEBOUNCE_MS,
  ZONE_SAVE_FAILED,
  accountError,
  accountQueryKeys,
  APPEARANCE_SAVE_FAILED,
  accountLinks,
  accountTile,
  accentChoice,
  appearanceBody,
  confirmError,
  confirmProblem,
  errorCode,
  mcChange,
  mcSelect,
  offProblem,
  othersLine,
  qrSrc,
  sessionWithAppearance,
  showingIn,
  themeChoice,
  twoStepTag,
  zoneForMode,
  zoneMode,
  appearancePayload,
  canSyncPrefs,
  confirmReady,
  decideZoneEffect,
  decideZoneSync,
  groupKey,
  isLinkableUuid,
  minecraftClearPayload,
  minecraftLinkPayload,
  parseZonePref,
  PASSWORD_DONE,
  passwordCheck,
  playerOptions,
  sessionWithLink,
  sessionWithZone,
  setupReady,
  totpStep,
  twoStepOffReady,
  zoneChoice,
  zoneDebouncer,
  type TotpState,
} from '../src/pages/settings/accountView';
import { SESSION_KEY } from '../src/auth/useSession';
import type { AuthSession } from '../src/auth/types';

const PNG = 'data:image/png;base64,iVBORw0KGgo=';
const DASH = new RegExp('[\u2013\u2014]');

const signedIn = (over: Partial<AuthSession> = {}): AuthSession => ({
  auth_required: true,
  authenticated: true,
  bind_exposed: false,
  dashboard_bind_host: '127.0.0.1',
  security_update: false,
  username: 'ella',
  role: 'owner',
  can_write: true,
  totp_required: false,
  must_change_password: false,
  totp_enabled: true,
  ...over,
});

// ---------- password ----------

test('passwordCheck gives the board sentences in the board order and marks the field', () => {
  assert.deepEqual(passwordCheck('', 'longenough', 'longenough'), { ok: false, problem: 'Type your current password.', field: 0 });
  assert.deepEqual(passwordCheck('old', 'short', 'short'), { ok: false, problem: 'The new password needs at least 8 characters.', field: 1 });
  assert.deepEqual(passwordCheck('longenough', 'longenough', 'longenough'), { ok: false, problem: 'The new password is the same as the current one.', field: 1 });
  assert.deepEqual(passwordCheck('old', 'longenough', ''), { ok: false, problem: 'The two new passwords do not match.', field: 2 });
  assert.deepEqual(passwordCheck('old', 'longenough', 'longenoug'), { ok: false, problem: 'The two new passwords do not match.', field: 2 });
  assert.deepEqual(passwordCheck('old', 'longenough', 'longenough'), { ok: true, problem: '', field: -1 });
});

test('the password toast is the board sentence', () => {
  assert.equal(PASSWORD_DONE, 'Password changed. Use the new one next time you sign in.');
});

test('accountError prefers the server message, strips dashes, else the fallback', () => {
  const api = (status: number, body: string) => Object.assign(new Error(`${status} /x`), { status, body });
  assert.equal(accountError(api(401, JSON.stringify({ error: 'invalid_password', message: 'Current password is incorrect' })), 'Nope.'), 'Current password is incorrect');
  assert.equal(accountError(api(401, JSON.stringify({ error: 'session_expired', message: `Session expired ${String.fromCharCode(0x2014)} sign in again` })), 'Nope.'), 'Session expired. sign in again');
  assert.equal(accountError(api(400, 'not json'), 'Nope.'), 'Nope.');
  assert.equal(accountError(new Error('offline'), 'Nope.'), 'Nope.');
  assert.equal(accountError(null, 'Nope.'), 'Nope.');
});

// ---------- two-step ----------

test('setupReady needs a password, and a 6 digit code only when two-step is already on', () => {
  assert.equal(setupReady('', '', false), false);
  assert.equal(setupReady('pw', '', false), true);
  assert.equal(setupReady('pw', '', true), false);
  assert.equal(setupReady('pw', '12345', true), false);
  assert.equal(setupReady('pw', '123456', true), true);
  assert.equal(setupReady('pw', '123 456', true), true);
});

test('confirmReady is exactly six digits', () => {
  assert.equal(confirmReady('246810'), true);
  assert.equal(confirmReady('24681'), false);
  assert.equal(confirmReady('2468101'), false);
  assert.equal(confirmReady('246 810'), true);
});

test('twoStepOffReady needs the password and a code or recovery code', () => {
  assert.equal(twoStepOffReady('', '123456'), false);
  assert.equal(twoStepOffReady('pw', ''), false);
  assert.equal(twoStepOffReady('pw', '  '), false);
  assert.equal(twoStepOffReady('pw', 'ABCD-EFGH'), true);
});

test('groupKey spaces the typed key in fours and tolerates empty text', () => {
  assert.equal(groupKey('JBSWY3DPEHPK3PXP'), 'JBSW Y3DP EHPK 3PXP');
  assert.equal(groupKey(''), '');
});

test('totpStep walks idle, confirm, codes, idle and ignores moves out of order', () => {
  let s: TotpState = { step: 'idle' };
  s = totpStep(s, { type: 'confirmed', codes: ['A'] });
  assert.deepEqual(s, { step: 'idle' }, 'confirm before setup does nothing');
  s = totpStep(s, { type: 'saved' });
  assert.deepEqual(s, { step: 'idle' });
  s = totpStep(s, { type: 'started', secret: 'JBSWY3DPEHPK3PXP', qr: PNG });
  assert.deepEqual(s, { step: 'confirm', secret: 'JBSWY3DPEHPK3PXP', qr: PNG });
  s = totpStep(s, { type: 'started', secret: 'OTHER' });
  assert.deepEqual(s, { step: 'confirm', secret: 'JBSWY3DPEHPK3PXP', qr: PNG }, 'a second start cannot swap the key');
  s = totpStep(s, { type: 'confirmed', codes: ['AAAA-1111', 'BBBB-2222'] });
  assert.deepEqual(s, { step: 'codes', codes: ['AAAA-1111', 'BBBB-2222'] });
  s = totpStep(s, { type: 'cancel' });
  assert.equal(s.step, 'codes', 'codes stay until the user says they saved them');
  s = totpStep(s, { type: 'saved' });
  assert.deepEqual(s, { step: 'idle' });
});

test('totpStep drops the key on cancel and ignores an empty key', () => {
  let s = totpStep({ step: 'idle' }, { type: 'started', secret: '' });
  assert.deepEqual(s, { step: 'idle' });
  s = totpStep({ step: 'idle' }, { type: 'started', secret: 'KEY' });
  s = totpStep(s, { type: 'cancel' });
  assert.deepEqual(s, { step: 'idle' });
  assert.equal(JSON.stringify(s).includes('KEY'), false);
});

test('recovery codes and the key are not kept once the step moves on', () => {
  let s: TotpState = totpStep({ step: 'idle' }, { type: 'started', secret: 'SECRETKEY12345' });
  s = totpStep(s, { type: 'confirmed', codes: ['AAAA-1111'] });
  assert.equal(JSON.stringify(s).includes('SECRETKEY12345'), false, 'the key is gone after confirm');
  s = totpStep(s, { type: 'saved' });
  assert.equal(JSON.stringify(s).includes('AAAA-1111'), false, 'the codes are gone after "I saved them"');
});

test('confirmed keeps only text codes', () => {
  const s = totpStep({ step: 'confirm', secret: 'K', qr: '' }, { type: 'confirmed', codes: ['A', 3 as unknown as string, 'B'] });
  assert.deepEqual(s, { step: 'codes', codes: ['A', 'B'] });
});

test('no secret appears in any query key the panels use', () => {
  const secrets = ['SECRETKEY12345', 'AAAA-1111', 'hunter2-password'];
  const keys = accountQueryKeys();
  for (const k of keys) for (const s of secrets) assert.equal(JSON.stringify(k).includes(s), false);
  assert.ok(keys.some((k) => JSON.stringify(k) === JSON.stringify(SESSION_KEY)));
  assert.ok(keys.every((k) => k.every((part) => typeof part === 'string')));
});

// ---------- zone ----------

test('appearancePayload sends the zone, null clears it, and never an empty body', () => {
  assert.deepEqual(appearancePayload('Europe/Paris'), { timezone: 'Europe/Paris' });
  assert.deepEqual(appearancePayload('  UTC  '), { timezone: 'UTC' });
  assert.deepEqual(appearancePayload(null), { timezone: null });
  assert.equal(appearancePayload(''), null);
  assert.equal(appearancePayload('   '), null);
  assert.equal(appearancePayload('Mars/Olympus'), null);
  assert.equal(JSON.stringify(appearancePayload(null)), '{"timezone":null}');
});

test('zoneChoice turns the select value into a zone or null', () => {
  assert.equal(zoneChoice(''), null);
  assert.equal(zoneChoice('UTC'), 'UTC');
  assert.equal(zoneChoice('Europe/Paris'), 'Europe/Paris');
});

test('zoneDebouncer waits 400 ms and sends only the last choice', () => {
  assert.equal(ZONE_DEBOUNCE_MS, 400);
  const sent: Array<string | null> = [];
  const timers: Array<{ at: number; fn: () => void; id: number }> = [];
  let now = 0;
  let id = 0;
  const fake = {
    set: (fn: () => void, ms: number) => {
      timers.push({ at: now + ms, fn, id: ++id });
      return id;
    },
    clear: (h: unknown) => {
      const i = timers.findIndex((t) => t.id === h);
      if (i >= 0) timers.splice(i, 1);
    },
  };
  const tick = (ms: number) => {
    now += ms;
    for (const t of timers.filter((x) => x.at <= now)) {
      timers.splice(timers.indexOf(t), 1);
      t.fn();
    }
  };
  const d = zoneDebouncer((z) => sent.push(z), ZONE_DEBOUNCE_MS, fake);
  d.push('Europe/Paris');
  tick(300);
  assert.deepEqual(sent, [], 'nothing before 400 ms');
  d.push('America/New_York');
  tick(399);
  assert.deepEqual(sent, [], 'the timer restarts on each choice');
  tick(1);
  assert.deepEqual(sent, ['America/New_York']);
  d.push(null);
  tick(400);
  assert.deepEqual(sent, ['America/New_York', null], 'null is a real choice, not nothing');
  d.push('UTC');
  d.cancel();
  tick(1000);
  assert.equal(sent.length, 2, 'cancel drops the pending choice');
  d.push('UTC');
  d.flush();
  assert.equal(sent.length, 3, 'flush sends the pending choice at once');
  assert.equal(sent[2], 'UTC');
  d.flush();
  assert.equal(sent.length, 3, 'a second flush has nothing to send');
});

test('parseZonePref reads the v2 browser setting and falls back to browser default', () => {
  assert.deepEqual(parseZonePref(null), { mode: 'browser' });
  assert.deepEqual(parseZonePref('not json'), { mode: 'browser' });
  assert.deepEqual(parseZonePref('{"mode":"utc"}'), { mode: 'utc' });
  assert.deepEqual(parseZonePref('{"mode":"iana","zone":"Europe/Paris"}'), { mode: 'iana', zone: 'Europe/Paris' });
  assert.deepEqual(parseZonePref('{"mode":"iana","zone":"Mars/Olympus"}'), { mode: 'browser' });
});

test('decideZoneSync: the once-only migration table from v2', () => {
  const paris = { mode: 'iana', zone: 'Europe/Paris' } as const;
  const utc = { mode: 'utc' } as const;
  const browser = { mode: 'browser' } as const;
  // The account has a zone.
  assert.deepEqual(decideZoneSync('Europe/Paris', paris), {}, 'same zone: nothing to do');
  assert.deepEqual(decideZoneSync('Europe/Paris', utc), { adopt: paris }, 'the account wins');
  assert.deepEqual(decideZoneSync('UTC', paris), { adopt: utc }, 'UTC on the account');
  assert.deepEqual(decideZoneSync(' Europe/Paris ', paris), {}, 'blank space is trimmed');
  // The account has none: a junk value counts as none.
  assert.deepEqual(decideZoneSync('Mars/Olympus', browser), {});
  assert.deepEqual(decideZoneSync(undefined, browser), {}, 'both unset: nothing');
  assert.deepEqual(decideZoneSync(undefined, paris, false), { push: 'Europe/Paris' }, 'an older browser pushes once');
  assert.deepEqual(decideZoneSync(undefined, utc, false), { push: 'UTC' });
  assert.deepEqual(decideZoneSync(undefined, paris, true), { adopt: browser }, 'already synced: the account cleared it on purpose');
  assert.deepEqual(decideZoneSync(undefined, browser, true), {});
});

test('canSyncPrefs: only a fully signed in session, any role', () => {
  assert.equal(canSyncPrefs(signedIn()), true);
  assert.equal(canSyncPrefs(undefined), false);
  assert.equal(canSyncPrefs(signedIn({ authenticated: false })), false);
  assert.equal(canSyncPrefs(signedIn({ totp_required: true })), false);
  assert.equal(canSyncPrefs(signedIn({ must_change_password: true })), false);
  assert.equal(canSyncPrefs(signedIn({ can_write: false, role: 'viewer' })), true, 'a viewer may save their own zone');
});

test('decideZoneEffect waits, runs once, then stops', () => {
  const paris = { mode: 'iana', zone: 'Europe/Paris' } as const;
  assert.deepEqual(decideZoneEffect({ canSync: false, done: false, serverZone: undefined, local: paris }), { run: false });
  assert.deepEqual(decideZoneEffect({ canSync: true, done: true, serverZone: undefined, local: paris }), { run: false });
  assert.deepEqual(decideZoneEffect({ canSync: true, done: false, serverZone: undefined, local: paris }), { run: true, push: 'Europe/Paris' });
  assert.deepEqual(decideZoneEffect({ canSync: true, done: false, serverZone: 'Europe/Paris', local: paris, synced: true }), { run: true });
});

test('ZONE_SAVE_FAILED is plain and dash free', () => {
  assert.match(ZONE_SAVE_FAILED, /^Time zone not saved to your account\./);
  assert.equal(DASH.test(ZONE_SAVE_FAILED), false);
});

test('sessionWithZone sets or clears ui_timezone without touching the rest', () => {
  const base = signedIn({ ui_timezone: 'UTC' });
  assert.equal(sessionWithZone(base, { ok: true, ui_timezone: 'Europe/Paris' }).ui_timezone, 'Europe/Paris');
  const cleared = sessionWithZone(base, { ok: true });
  assert.equal('ui_timezone' in cleared, false);
  assert.equal(cleared.username, 'ella');
  assert.equal(base.ui_timezone, 'UTC', 'the old object is not changed');
});

// ---------- Minecraft ----------

test('minecraftLinkPayload and the clear payload match the route', () => {
  assert.deepEqual(minecraftLinkPayload('0a1b2c3d-0000-4000-8000-000000000001', 'Alex'), { uuid: '0a1b2c3d-0000-4000-8000-000000000001', name: 'Alex' });
  assert.deepEqual(minecraftClearPayload(), { clear: true });
});

test('playerOptions keeps real UUIDs only, online first, then by name', () => {
  const doc = {
    player_directory: {
      players: [
        { uuid: 'online:bob', name: 'Bob', online: true },
        { uuid: '0a1b2c3d0000400080000000000000cc', name: 'Zed', online: false },
        { uuid: '0a1b2c3d-0000-4000-8000-0000000000aa', name: 'Alex', online: false },
        { uuid: '0a1b2c3d-0000-4000-8000-0000000000bb', name: 'Mia', online: true },
        { uuid: '0a1b2c3d-0000-4000-8000-0000000000dd', online: true },
        'junk',
      ],
    },
  };
  assert.deepEqual(playerOptions(doc).map((p) => `${p.name}:${p.online}`), ['Mia:true', 'Alex:false', 'Zed:false']);
  assert.deepEqual(playerOptions(undefined), []);
  assert.deepEqual(playerOptions({ player_directory: {} }), []);
  assert.equal(isLinkableUuid('0a1b2c3d-0000-4000-8000-0000000000aa'), true);
  assert.equal(isLinkableUuid('online:bob'), false);
});

test('sessionWithLink copies the link from the reply, or removes it on clear', () => {
  const base = signedIn();
  const linked = sessionWithLink(base, { ok: true, minecraft_uuid: 'u-1', minecraft_name: 'Alex' });
  assert.equal(linked.minecraft_uuid, 'u-1');
  assert.equal(linked.minecraft_name, 'Alex');
  const cleared = sessionWithLink(linked, { ok: true });
  assert.equal('minecraft_uuid' in cleared, false);
  assert.equal('minecraft_name' in cleared, false);
});

// ---------- the Account heading ----------

test('accountTile names the person, the role and the linked player', () => {
  assert.deepEqual(accountTile(signedIn({ minecraft_name: 'Ella_MC' })), {
    name: 'ella',
    roleLabel: 'Owner',
    roleHelp: 'Owner can do everything, including accounts.',
    player: 'Ella_MC',
    twoStep: true,
  });
  const v = accountTile(signedIn({ username: 'marlowe', role: 'viewer', totp_enabled: false }));
  assert.equal(v.roleLabel, 'Viewer');
  assert.equal(v.roleHelp, 'Viewer can only look.');
  assert.equal(v.player, null);
  assert.equal(v.twoStep, false);
  assert.equal(accountTile(signedIn({ role: 'admin' })).roleLabel, 'Admin');
  assert.equal(accountTile(undefined).name, '');
  assert.equal(accountTile(signedIn({ minecraft_uuid: 'u-1' })).player, 'Linked player', 'a UUID with no name still reads as linked');
});

test('account copy has no em or en dashes', () => {
  const text = [ZONE_SAVE_FAILED, PASSWORD_DONE, accountTile(signedIn()).roleHelp].join(' ');
  assert.equal(DASH.test(text), false);
});

// ---------- Task 6b: board labels, QR, others line, links ----------

test('twoStepTag: On is ink, Setting up and Off are yellow, as DeskAccount tfaTag', () => {
  assert.deepEqual(twoStepTag(true, 'idle'), { label: 'On', tone: 'ink' });
  assert.deepEqual(twoStepTag(false, 'idle'), { label: 'Off', tone: 'needs' });
  assert.deepEqual(twoStepTag(false, 'confirm'), { label: 'Setting up', tone: 'needs' });
  assert.deepEqual(twoStepTag(false, 'codes'), { label: 'On', tone: 'ink' }, 'the codes screen already counts as on');
  assert.deepEqual(twoStepTag(true, 'confirm'), { label: 'Setting up', tone: 'needs' }, 'setting up again');
});

test('qrSrc only lets a PNG data URL through to the image', () => {
  assert.equal(qrSrc(PNG), PNG);
  assert.equal(qrSrc('https://evil.example/x.png'), '');
  assert.equal(qrSrc('javascript:alert(1)'), '');
  assert.equal(qrSrc('data:text/html;base64,AAAA'), '');
  assert.equal(qrSrc(undefined), '');
});

test('totpStep keeps the QR with the key and drops both together', () => {
  let s = totpStep({ step: 'idle' }, { type: 'started', secret: 'KEYKEYKEY', qr: PNG });
  assert.equal((s as { qr: string }).qr, PNG);
  s = totpStep(s, { type: 'confirmed', codes: ['AAAA-1111'] });
  assert.equal(JSON.stringify(s).includes(PNG), false);
  s = totpStep({ step: 'idle' }, { type: 'started', secret: 'KEYKEYKEY' });
  assert.equal((s as { qr: string }).qr, '', 'no QR from the server is an empty string');
  s = totpStep(s, { type: 'cancel' });
  assert.equal(JSON.stringify(s).includes('KEYKEYKEY'), false);
});

test('confirmProblem and offProblem say the board sentences, and nothing when fine', () => {
  assert.equal(confirmProblem('12345'), 'The code is 6 digits.');
  assert.equal(confirmProblem('123456'), '');
  assert.equal(confirmProblem('123 456'), '');
  const off = 'Type your password and a 6-digit code or a recovery code.';
  assert.equal(offProblem('', '123456'), off);
  assert.equal(offProblem('pw', ''), off);
  assert.equal(offProblem('pw', '123'), off);
  assert.equal(offProblem('pw', '123456'), '');
  // Real shape (RecoveryCodeService.java:10-12, 62-80): 10 characters from ABCDEFGHJKLMNPQRSTUVWXYZ23456789, dash after the fifth, normalised case-insensitively.
  assert.equal(offProblem('pw', 'K4M72-QXPN9'), '');
  assert.equal(offProblem('pw', 'k4m72-qxpn9'), '', 'lower case');
  assert.equal(offProblem('pw', 'K4M72QXPN9'), '', 'no dash');
  assert.equal(offProblem('pw', '  K4M72-QXPN9 '), '', 'spaces around it');
  assert.equal(offProblem('pw', 'K4M72QXP'), off, 'too short: the old 8 character shape');
  assert.equal(offProblem('pw', 'K4M72-QXPN9X'), off, 'too long');
  assert.equal(offProblem('pw', 'K4M70-QXPN9'), off, 'the letter O and the digit 0 are not in the alphabet');
});

test('errorCode reads the server error code; confirmError maps invalid_code to the board sentence', () => {
  const api = (body: string) => Object.assign(new Error('400 /x'), { status: 400, body });
  assert.equal(errorCode(api(JSON.stringify({ error: 'invalid_code', message: 'Bad' }))), 'invalid_code');
  assert.equal(errorCode(api('nope')), '');
  assert.equal(confirmError(api(JSON.stringify({ error: 'invalid_code', message: 'Bad' }))), 'That code did not match. Codes change every 30 seconds, so try the newest one.');
  assert.equal(confirmError(api(JSON.stringify({ error: 'other', message: 'Too many tries' }))), 'Too many tries');
  assert.equal(confirmError(new Error('offline')), 'That code did not work. Try the next one.');
});

const accountsDoc = (rows: Array<Record<string, unknown>>) => ({ accounts: rows });

test('othersLine: the board sentence for 0, 1 and 2 other accounts, owner only', () => {
  const me = { username: 'ella', is_you: true, totp_enabled: true };
  const sam = { username: 'sam_ops', is_you: false, totp_enabled: true };
  const mar = { username: 'marlowe', is_you: false, totp_enabled: false };
  assert.equal(othersLine(accountsDoc([me]), 'owner'), 'You are the only account.');
  assert.equal(othersLine(accountsDoc([me, sam]), 'owner'), 'sam_ops has two-step sign-in on. Each person turns it on for themselves.');
  assert.equal(
    othersLine(accountsDoc([me, sam, mar]), 'owner'),
    'sam_ops has two-step sign-in on. marlowe does not have two-step sign-in. Each person turns it on for themselves.',
  );
  assert.equal(othersLine(accountsDoc([me, sam]), 'admin'), '', 'a non-owner never sees the line');
  assert.equal(othersLine(accountsDoc([me, sam]), 'viewer'), '');
  assert.equal(othersLine(undefined, 'owner'), '', 'no list yet: say nothing rather than guess');
});

test('accountLinks: Audit log for anyone who can write, Accounts for the owner only', () => {
  const ids = (s: AuthSession) => accountLinks(s).map((l) => l.id);
  assert.deepEqual(ids(signedIn()), ['audit', 'accounts']);
  assert.deepEqual(ids(signedIn({ role: 'admin' })), ['audit']);
  assert.deepEqual(ids(signedIn({ role: 'viewer', can_write: false })), [], 'the server refuses the audit log to a viewer');
  const l = accountLinks(signedIn());
  assert.equal(l[0].label, 'Your sign-ins and changes, in the Audit log');
  assert.equal(l[0].href, '?tab=settings&panel=audit');
  assert.equal(l[1].label, 'Other people, in Accounts');
  assert.equal(l[1].href, '?tab=settings&panel=accounts');
});

test('accountTile role help reads as the board sentence', () => {
  assert.equal(accountTile(signedIn()).roleHelp, 'Owner can do everything, including accounts.');
  assert.equal(accountTile(signedIn({ role: 'viewer' })).roleHelp, 'Viewer can only look.');
  assert.equal(accountTile(signedIn({ role: 'admin' })).roleHelp, 'Admin can fix issues and change settings, plus the extras ticked for them.');
});

test('mcSelect lists Not linked first, then known players, and keeps a linked player the roster lacks', () => {
  const players = [
    { uuid: '0a1b2c3d-0000-4000-8000-0000000000bb', name: 'Mia', online: true },
    { uuid: '0a1b2c3d-0000-4000-8000-0000000000aa', name: 'Alex', online: false },
  ]; // playerOptions order: online first
  const none = mcSelect(signedIn(), players);
  assert.equal(none.value, '');
  assert.deepEqual(none.options.map((o) => o.label), ['Not linked', 'Mia (online)', 'Alex']);
  const linked = mcSelect(signedIn({ minecraft_uuid: '0a1b2c3d-0000-4000-8000-0000000000aa', minecraft_name: 'Alex' }), players);
  assert.equal(linked.value, '0a1b2c3d-0000-4000-8000-0000000000aa');
  const gone = mcSelect(signedIn({ minecraft_uuid: '0a1b2c3d-0000-4000-8000-0000000000ee', minecraft_name: 'Ghost' }), players);
  assert.equal(gone.value, '0a1b2c3d-0000-4000-8000-0000000000ee');
  assert.equal(gone.options[1].label, 'Ghost');
});

test('mcChange: Not linked clears, a player links, an unknown value does nothing', () => {
  const players = [{ uuid: '0a1b2c3d-0000-4000-8000-0000000000aa', name: 'Alex', online: false }];
  assert.deepEqual(mcChange('', players), { clear: true });
  assert.deepEqual(mcChange('0a1b2c3d-0000-4000-8000-0000000000aa', players), { uuid: '0a1b2c3d-0000-4000-8000-0000000000aa', name: 'Alex' });
  assert.equal(mcChange('0a1b2c3d-0000-4000-8000-0000000000ff', players), null);
});

test('themeChoice and accentChoice read the session, with the defaults when nothing is saved', () => {
  assert.deepEqual([themeChoice(signedIn()), accentChoice(signedIn())], ['dark', 'amber']);
  assert.deepEqual([themeChoice(signedIn({ ui_theme: 'light' })), accentChoice(signedIn({ ui_accent: 'teal' }))], ['light', 'teal']);
  assert.deepEqual([themeChoice(signedIn({ ui_theme: 'mauve' })), accentChoice(signedIn({ ui_accent: 'pink' }))], ['dark', 'amber']);
});

test('appearanceBody sends theme, accent or zone, and never an empty or unknown body', () => {
  assert.deepEqual(appearanceBody({ theme: 'light' }), { theme: 'light' });
  assert.deepEqual(appearanceBody({ theme: 'system' }), { theme: 'system' });
  assert.deepEqual(appearanceBody({ accent: 'violet' }), { accent: 'violet' });
  assert.deepEqual(appearanceBody({ timezone: null }), { timezone: null });
  assert.deepEqual(appearanceBody({ timezone: 'UTC' }), { timezone: 'UTC' });
  assert.deepEqual(appearanceBody({ theme: 'black', accent: 'rose' }), { theme: 'black', accent: 'rose' });
  assert.equal(appearanceBody({}), null);
  assert.deepEqual(appearanceBody({ font: 'atkinson' }), { font: 'atkinson' });
  assert.equal(appearanceBody({ font: 'wingdings' as never }), null);
  assert.equal(appearanceBody({ theme: 'mauve' as never }), null);
  assert.equal(appearanceBody({ accent: 'pink' as never }), null);
  assert.equal(appearanceBody({ timezone: 'Mars/Olympus' }), null);
  assert.equal(JSON.stringify(appearanceBody({ timezone: null })), '{"timezone":null}');
});

test('sessionWithAppearance copies the three saved values and drops the ones the reply lacks', () => {
  const base = signedIn({ ui_theme: 'dark', ui_accent: 'amber', ui_timezone: 'UTC' });
  const next = sessionWithAppearance(base, { ok: true, ui_theme: 'light', ui_accent: 'teal' });
  assert.equal(next.ui_theme, 'light');
  assert.equal(next.ui_accent, 'teal');
  assert.equal('ui_timezone' in next, false);
  assert.equal(next.username, 'ella');
  assert.equal(base.ui_theme, 'dark', 'the old object is not changed');
});

test('zoneMode reads the saved zone: none is Browser, UTC is UTC, anything else is Pick one', () => {
  assert.equal(zoneMode(undefined), 'browser');
  assert.equal(zoneMode(''), 'browser');
  assert.equal(zoneMode('UTC'), 'utc');
  assert.equal(zoneMode('Europe/London'), 'zone');
});

test('zoneForMode: Browser clears, UTC is UTC, Pick one keeps a zone and never UTC by accident', () => {
  assert.equal(zoneForMode('browser', 'Europe/Paris', 'Europe/London'), null);
  assert.equal(zoneForMode('utc', 'Europe/Paris', 'Europe/London'), 'UTC');
  assert.equal(zoneForMode('zone', 'Europe/Paris', 'Europe/London'), 'Europe/Paris');
  assert.equal(zoneForMode('zone', '', 'Europe/London'), 'Europe/London', 'no pick yet: the browser zone');
  assert.equal(zoneForMode('zone', '', 'UTC'), 'Europe/London', 'a browser on UTC would show as the UTC segment, so start on a real zone');
});

test('showingIn names the zone and the time there, as the Zone row help', () => {
  const at = new Date('2026-10-31T21:46:00Z');
  assert.equal(showingIn('browser', 'Europe/London', 'Europe/London', at), 'your browser\u2019s zone, Europe/London, where it is 21:46 now');
  assert.equal(showingIn('utc', '', 'Europe/London', at), 'UTC, where it is 21:46 now');
  assert.equal(showingIn('zone', 'Asia/Tokyo', 'Europe/London', at), 'Asia/Tokyo, where it is 06:46 now');
});

test('every string the Account panels use is dash free', () => {
  const strings = [
    PASSWORD_DONE,
    APPEARANCE_SAVE_FAILED,
    passwordCheck('', '', '').problem,
    twoStepTag(false, 'confirm').label,
    confirmProblem('1'),
    offProblem('', ''),
    confirmError(new Error('x')),
    othersLine(accountsDoc([{ username: 'a', is_you: false, totp_enabled: false }]), 'owner'),
    ...accountLinks(signedIn()).map((l) => l.label),
    ...['owner', 'admin', 'viewer'].map((r) => accountTile(signedIn({ role: r })).roleHelp),
  ];
  for (const t of strings) assert.equal(DASH.test(t), false, t);
});

// Audit I4: the zone migration must run for every signed in user on every page, not when the Appearance panel mounts.
test('decideZoneEffect never pushes for a user who is not fully signed in, and never overwrites an account zone', () => {
  const paris = { mode: 'iana', zone: 'Europe/Paris' } as const;
  assert.deepEqual(decideZoneEffect({ canSync: canSyncPrefs(signedIn({ totp_required: true })), done: false, serverZone: undefined, local: paris }), { run: false });
  const plan = decideZoneEffect({ canSync: canSyncPrefs(signedIn({ ui_timezone: 'UTC' })), done: false, serverZone: 'UTC', local: paris });
  assert.equal(plan.run, true);
  assert.equal(plan.push, undefined, 'the account zone wins, nothing is sent');
});

test('the zone migration is mounted once in the app shell and not only in a settings panel', async () => {
  const { readFileSync } = await import('node:fs');
  const shell = readFileSync(new URL('../src/app/Shell.tsx', import.meta.url), 'utf8');
  const panels = readFileSync(new URL('../src/pages/settings/AccountPanels.tsx', import.meta.url), 'utf8');
  assert.match(shell, /useZoneMigration\(\)/);
  assert.equal(/useZoneMigration/.test(panels), false);
});
