import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  ADD_HELP,
  EXTRAS,
  LEGEND,
  NAME_RULE,
  OWNER_ONLY,
  ROLE_CHOICES,
  accountFacts,
  accountsGate,
  accountsHeadline,
  actionError,
  askConfirm,
  cancelConfirm,
  confirmFor,
  createAccountPayload,
  createError,
  deletePayload,
  extraToast,
  extrasFor,
  lastSignIn,
  needsConfirm,
  newNameProblem,
  outcomeOf,
  parseAccounts,
  resetPayload,
  resetTwoStepOffer,
  rowActions,
  tempLine,
  toggleRow,
  twoStepCell,
  updateAccountPayload,
  type AccountRow,
} from '../src/pages/settings/accountsView';
import { dayMonthLabel, isoDay, stampLabel } from '../src/pages/settings/whenLabels';

const NOW = new Date('2026-10-31T21:46:00Z');
const wire = {
  accounts: [
    { id: 'a1', username: 'ella', role: 'owner', disabled: false, totp_enabled: true, created_at: '2026-09-02T09:00:00Z', last_login_at: '2026-10-31T21:02:00Z', is_you: true, minecraft_uuid: 'u1', minecraft_name: 'EllaIronvale', capabilities: [], can_mutate_mods: true, can_disable_mods: true, can_edit_configs: true, can_review_crashes: true, can_compose_support: true },
    { id: 'a2', username: 'sam_ops', role: 'admin', disabled: false, totp_enabled: true, created_at: '2026-09-09T09:00:00Z', last_login_at: '2026-10-29T14:20:00Z', is_you: false, capabilities: ['mods.mutate', 'mods.disable', 'crashes.review', 'support.compose'], can_mutate_mods: true, can_disable_mods: true, can_edit_configs: false, can_review_crashes: true, can_compose_support: true },
    { id: 'a3', username: 'marlowe', role: 'viewer', disabled: false, totp_enabled: false, created_at: '2026-10-20T09:00:00Z', is_you: false, capabilities: [], can_mutate_mods: false, can_disable_mods: false, can_edit_configs: false, can_review_crashes: false, can_compose_support: false },
  ],
};
const rows = parseAccounts(wire);
const by = (name: string): AccountRow => rows.find((r) => r.name === name)!;

test('parseAccounts reads the Java row and drops rows without an id or name', () => {
  assert.equal(rows.length, 3);
  assert.equal(by('ella').mcName, 'EllaIronvale');
  assert.equal(by('marlowe').mcName, '');
  assert.equal(by('marlowe').lastLoginAt, '');
  assert.equal(by('ella').isYou, true);
  assert.deepEqual(parseAccounts({ accounts: [{ username: 'x' }, { id: 'q' }, null] }), []);
  assert.deepEqual(parseAccounts(undefined), []);
  assert.deepEqual(parseAccounts({ accounts: 'no' }), []);
});

test('capability ticks: an admin reads can_* flags, an owner always has them all, a viewer none', () => {
  assert.deepEqual(extrasFor(by('sam_ops')).map((x) => [x.label, x.on]), [
    ['Allow mod jar changes', true],
    ['Allow disable and enable', true],
    ['Allow mod config edits', false],
    ['Allow crash review', true],
    ['Allow support packs', true],
  ]);
  assert.deepEqual(extrasFor(by('ella')), []);
  assert.deepEqual(extrasFor(by('marlowe')), []);
  assert.ok(Object.values(by('ella').extras).every(Boolean));
  assert.ok(Object.values(by('marlowe').extras).every((v) => !v));
  // the stored capability names work when the can_* flags are missing
  const only = parseAccounts({ accounts: [{ id: 'z', username: 'zed', role: 'admin', capabilities: ['mods.config'] }] })[0];
  assert.equal(only.extras.mods_config, true);
  assert.equal(only.extras.mods_mutate, false);
  assert.equal(EXTRAS.length, 5);
});

test('headline variants follow the board', () => {
  assert.equal(accountsHeadline(rows), '3 people can sign in. marlowe has no two-step sign-in.');
  const all = rows.map((r) => ({ ...r, twoStep: true }));
  assert.equal(accountsHeadline(all), '3 people can sign in. Everyone uses two-step sign-in.');
  assert.equal(accountsHeadline([rows[0]]), '1 person can sign in. Everyone uses two-step sign-in.');
  const off = rows.map((r) => (r.name === 'marlowe' ? { ...r, disabled: true } : r));
  assert.equal(accountsHeadline(off), '3 people can sign in. 1 disabled. Everyone uses two-step sign-in.');
  const two = rows.map((r) => (r.name === 'sam_ops' ? { ...r, twoStep: false } : r));
  assert.equal(accountsHeadline(two), '3 people can sign in. sam_ops and marlowe have no two-step sign-in.');
  const three = [...two, { ...rows[2], id: 'a4', name: 'pip' }];
  assert.equal(accountsHeadline(three), '4 people can sign in. sam_ops, marlowe and pip have no two-step sign-in.');
});

test('two-step column words: On, Off, Disabled', () => {
  assert.deepEqual(twoStepCell(by('ella')), { text: 'On', tone: 'body' });
  assert.deepEqual(twoStepCell(by('marlowe')), { text: 'Off', tone: 'needs' });
  assert.deepEqual(twoStepCell({ ...by('marlowe'), disabled: true }), { text: 'Disabled', tone: 'serious' });
});

test('last sign-in and added labels', () => {
  assert.equal(lastSignIn(by('ella'), NOW, 'UTC'), 'Today 21:02');
  assert.equal(lastSignIn(by('sam_ops'), NOW, 'UTC'), 'Thu 29 Oct 14:20');
  assert.equal(lastSignIn(by('marlowe'), NOW, 'UTC'), 'Never');
  assert.equal(lastSignIn({ ...by('marlowe'), lastLoginAt: 'not a time' }, NOW, 'UTC'), 'Never');
  assert.equal(dayMonthLabel('2026-09-02T09:00:00Z', 'UTC'), '2 Sep');
  assert.equal(stampLabel('2026-10-31T23:30:00Z', NOW, 'Asia/Tokyo', true), 'Today 08:30');
  assert.equal(stampLabel('2026-10-31T10:00:00Z', NOW, 'Asia/Tokyo', true), 'Sat 31 Oct 19:00');
  assert.equal(isoDay(NOW, 'UTC'), '2026-10-31');
  assert.equal(stampLabel('2026-10-29T14:20:00Z', NOW, 'No/Such_Zone', true).endsWith('14:20'), true);
});

test('open row facts: Can, Minecraft player, Added', () => {
  assert.deepEqual(accountFacts(by('ella'), 'UTC'), [
    { k: 'Can', v: 'Everything, including accounts.' },
    { k: 'Minecraft player', v: 'EllaIronvale' },
    { k: 'Added', v: '2 Sep' },
  ]);
  assert.equal(accountFacts(by('sam_ops'), 'UTC')[0].v, 'Fix issues and change settings, plus the extras below.');
  assert.equal(accountFacts(by('marlowe'), 'UTC')[0].v, 'Only look.');
  assert.equal(accountFacts(by('marlowe'), 'UTC')[1].v, 'Not linked');
});

test('actions: none on your own row, enable replaces disable, delete is the red outline', () => {
  assert.deepEqual(rowActions(by('ella')), []);
  assert.deepEqual(rowActions(by('marlowe')).map((a) => [a.id, a.label, a.tone]), [
    ['reset', 'Reset password', 'ghost'],
    ['disable', 'Disable', 'ghost'],
    ['delete', 'Delete', 'redline'],
  ]);
  assert.equal(rowActions({ ...by('marlowe'), disabled: true })[1].label, 'Enable');
  assert.equal(needsConfirm('enable'), false);
  assert.equal(needsConfirm('reset') && needsConfirm('disable') && needsConfirm('delete'), true);
});

test('inline confirm sentences and tones', () => {
  assert.deepEqual(confirmFor('reset', 'marlowe'), { text: 'Make a new temporary password for marlowe? Their current one stops working.', yes: 'Reset password', tone: 'needs' });
  assert.deepEqual(confirmFor('disable', 'marlowe'), { text: 'Disable marlowe? They cannot sign in until you enable them again.', yes: 'Disable', tone: 'needs' });
  assert.deepEqual(confirmFor('delete', 'marlowe'), { text: 'Delete marlowe? The account goes. Their entries stay in the audit log.', yes: 'Delete', tone: 'serious' });
});

test('confirm flow: ask, cancel, and opening or closing a row clears it', () => {
  let s = { open: null as string | null, confirm: null as { id: string; kind: 'reset' | 'disable' | 'delete' } | null };
  s = toggleRow(s, 'a3');
  assert.equal(s.open, 'a3');
  s = askConfirm(s, 'a3', 'delete');
  assert.deepEqual(s.confirm, { id: 'a3', kind: 'delete' });
  assert.equal(cancelConfirm(s).confirm, null);
  assert.equal(cancelConfirm(s).open, 'a3');
  assert.deepEqual(toggleRow(s, 'a3'), { open: null, confirm: null });
  assert.deepEqual(toggleRow(s, 'a2'), { open: 'a2', confirm: null });
});

test('add form: name checks in board order, three role labels, help line', () => {
  assert.equal(newNameProblem('ab', rows), NAME_RULE);
  assert.equal(newNameProblem('has space', rows), NAME_RULE);
  assert.equal(newNameProblem('x'.repeat(33), rows), NAME_RULE);
  assert.equal(newNameProblem('Marlowe', rows), 'There is already an account called Marlowe.');
  assert.equal(newNameProblem('  devops  ', rows), '');
  assert.equal(NAME_RULE, 'Use 3 to 32 letters, numbers, _ or - for the username.');
  assert.equal(ADD_HELP, 'WatchTower makes a temporary password and shows it once.');
  assert.deepEqual(ROLE_CHOICES.map((r) => r.label), ['Viewer, can only look', 'Admin, can fix and change settings', 'Owner, everything including accounts']);
  assert.deepEqual(LEGEND.map((l) => l.role), ['Owner', 'Admin', 'Viewer']);
});

const apiErr = (status: number, error: string, message: string) => ({ status, body: JSON.stringify({ error, message }) });

test('a duplicate answers 400 invalid_account and reads as the board sentence', () => {
  assert.equal(createError(apiErr(400, 'invalid_account', 'Username already in use'), ' devops '), 'There is already an account called devops.');
  assert.equal(createError(apiErr(400, 'invalid_account', 'Username must be 3-32 characters'), 'ab'), NAME_RULE);
  assert.equal(createError(apiErr(400, 'invalid_account', 'Username may only contain letters, numbers, _ and -'), 'a b'), NAME_RULE);
  assert.equal(createError(apiErr(403, 'owner_required', 'Only an owner can manage accounts'), 'x'), 'Only an owner can manage accounts');
  assert.equal(createError({}, 'x'), 'That account could not be made. Try again.');
});

test('row action errors keep the server sentence, with dashes turned into full stops', () => {
  assert.equal(actionError(apiErr(409, 'last_owner', 'This is the only owner \u2014 promote someone else first')), 'This is the only owner. promote someone else first');
  assert.equal(actionError(apiErr(400, 'cannot_delete_self', 'You cannot delete your own account')), 'You cannot delete your own account');
  assert.equal(actionError(undefined), 'That did not work. Try again.');
});

test('request bodies carry only what was set', () => {
  assert.deepEqual(createAccountPayload('  devops ', 'viewer'), { username: 'devops', role: 'viewer' });
  assert.deepEqual(updateAccountPayload('a3', { disabled: true }), { id: 'a3', disabled: true });
  assert.deepEqual(updateAccountPayload('a2', { mods_config: true }), { id: 'a2', mods_config: true });
  assert.deepEqual(updateAccountPayload('a2', { role: 'admin', disabled: false, mods_mutate: false, mods_disable: true, mods_config: true, crashes_review: false, support_compose: true }), {
    id: 'a2', role: 'admin', disabled: false, mods_mutate: false, mods_disable: true, mods_config: true, crashes_review: false, support_compose: true,
  });
  assert.deepEqual(updateAccountPayload('a2', { capabilities: ['mods.mutate'], clear_minecraft: true }), { id: 'a2', capabilities: ['mods.mutate'], clear_minecraft: true });
  assert.deepEqual(updateAccountPayload('a2', { minecraft_uuid: 'u', minecraft_name: 'N', role: undefined }), { id: 'a2', minecraft_uuid: 'u', minecraft_name: 'N' });
  assert.deepEqual(resetPayload('a3'), { id: 'a3' });
  assert.deepEqual(resetPayload('a3', true), { id: 'a3', clear_2fa: true });
  assert.deepEqual(deletePayload('a3'), { id: 'a3' });
});

test('outcomes: toasts, and a temporary password only after create and reset', () => {
  assert.deepEqual(outcomeOf('create', 'devops', 'viewer', { ok: true, temp_password: 'harbor-slate-9036' }), { toast: 'devops was added as Viewer.', temp: { name: 'devops', password: 'harbor-slate-9036' } });
  assert.deepEqual(outcomeOf('reset', 'marlowe', 'viewer', { ok: true, temp_password: 'kestrel-amber-4172' }), { toast: '', temp: { name: 'marlowe', password: 'kestrel-amber-4172' } });
  assert.deepEqual(outcomeOf('disable', 'marlowe', 'viewer', { ok: true, temp_password: 'must-not-leak' }), { toast: 'marlowe is disabled and signed out.', temp: null });
  assert.deepEqual(outcomeOf('enable', 'marlowe', 'viewer', { ok: true }), { toast: 'marlowe can sign in again.', temp: null });
  assert.deepEqual(outcomeOf('delete', 'marlowe', 'viewer', { ok: true }), { toast: 'marlowe was deleted.', temp: null });
  assert.equal(outcomeOf('create', 'x', 'admin', { ok: true }).temp, null);
  assert.deepEqual(outcomeOf('update', 'sam_ops', 'admin', { ok: true, temp_password: 'must-not-leak' }), { toast: '', temp: null });
  assert.equal(tempLine('devops'), 'Temporary password for devops. It is shown once. They pick their own when they sign in.');
});

test('tick toasts follow the board', () => {
  assert.equal(extraToast(by('sam_ops'), 'mods_config', true), 'sam_ops can now edit mod configs.');
  assert.equal(extraToast(by('sam_ops'), 'mods_mutate', false), 'sam_ops can no longer change mod jars.');
  assert.equal(extraToast(by('sam_ops'), 'support_compose', true), 'sam_ops can now make support packs.');
});

test('owner gate: only an owner reads the list; the others get a calm sentence', () => {
  assert.deepEqual(accountsGate(undefined), { kind: 'wait' });
  assert.deepEqual(accountsGate({ authenticated: true, role: 'owner', can_manage_accounts: true } as never), { kind: 'owner' });
  assert.deepEqual(accountsGate({ authenticated: true, role: 'admin', can_manage_accounts: false } as never), { kind: 'owner_only' });
  assert.deepEqual(accountsGate({ authenticated: true, role: 'viewer' } as never), { kind: 'owner_only' });
  assert.match(OWNER_ONLY.title, /owner/i);
});

test('copy is free of em and en dashes', () => {
  const texts = [
    ...LEGEND.map((l) => l.text), ...ROLE_CHOICES.map((r) => r.label), ADD_HELP, NAME_RULE, OWNER_ONLY.title, OWNER_ONLY.detail,
    ...(['reset', 'disable', 'delete'] as const).map((k) => confirmFor(k, 'x').text), ...EXTRAS.map((e) => e.label + e.verb),
  ];
  for (const t of texts) assert.equal(/[\u2013\u2014]/.test(t), false, t);
});

test('reset can also turn off two-step, offered only when the account has it on', () => {
  const on = rows.find((r) => r.twoStep && !r.isYou);
  const off = rows.find((r) => !r.twoStep && !r.isYou);
  assert.ok(on && off, 'fixture has a two-step and a no-two-step account');
  const offer = resetTwoStepOffer('reset', on!);
  assert.ok(offer && /two-step/.test(offer.label) && offer.note.length > 0);
  assert.equal(resetTwoStepOffer('reset', off!), null);
  assert.equal(resetTwoStepOffer('disable', on!), null);
  assert.equal(resetTwoStepOffer('delete', on!), null);
  assert.ok(!/[–—]/.test(offer!.label + offer!.note));
});
