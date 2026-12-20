import assert from 'node:assert/strict';
import { test } from 'node:test';
import { FOOTER_GLYPHS, initialsOf, railFooter, roleLabel } from '../src/app/railFooter';

test('footer links: Support pack only, Docs stays in the Help group', () => {
  const f = railFooter({ authenticated: true, username: 'ella', role: 'owner', auth_required: true });
  assert.equal('help' in f, false);
  assert.deepEqual(f.support, { href: '?tab=support', label: 'Support pack' });
});

test('account tile per role: name, role word, one letter, Security panel link', () => {
  const owner = railFooter({ authenticated: true, username: 'ella', role: 'owner', auth_required: true }).account;
  assert.deepEqual(owner, { href: '?tab=settings&panel=security', label: 'Your account', name: 'ella', role: 'Owner', initials: 'E' });
  const admin = railFooter({ authenticated: true, username: 'sam_ops', role: 'admin', auth_required: true }).account;
  assert.equal(admin?.role, 'Admin');
  assert.equal(admin?.initials, 'S');
  assert.equal(admin?.href, '?tab=settings&panel=security');
  const viewer = railFooter({ authenticated: true, username: 'marlowe', role: 'viewer', auth_required: true }).account;
  assert.equal(viewer?.role, 'Viewer');
  assert.equal(viewer?.initials, 'M');
});

test('signed out: the links stay, the tile and sign-out go', () => {
  const f = railFooter({ authenticated: false, username: undefined, role: undefined, auth_required: true });
  assert.equal(f.account, null);
  assert.equal(f.canSignOut, false);
  assert.equal(railFooter(undefined).account, null);
  assert.equal(railFooter(undefined).support.label, 'Support pack');
});

test('sign out is offered only where the server asks for a sign-in', () => {
  assert.equal(railFooter({ authenticated: true, username: 'ella', role: 'owner', auth_required: true }).canSignOut, true);
  assert.equal(railFooter({ authenticated: true, username: 'ella', role: 'owner', auth_required: false }).canSignOut, false);
});

test('role and initial helpers', () => {
  assert.equal(roleLabel('OWNER'), 'Owner');
  assert.equal(roleLabel(undefined), '');
  assert.equal(initialsOf(' ella '), 'E');
  assert.equal(initialsOf('émile'), 'É');
  assert.equal(initialsOf(''), '');
});

test('footer glyphs are plain path data copied from the boards', () => {
  assert.equal(FOOTER_GLYPHS.support, 'M3 6l7-3 7 3v8l-7 3-7-3z M3 6l7 3 7-3 M10 9v8');
  assert.equal(FOOTER_GLYPHS.chevron, 'M7 4l6 6-6 6');
  for (const d of Object.values(FOOTER_GLYPHS)) assert.match(d.replace(/ /g, ''), /^[MmLlHhVvAaZzCcSsQqTt0-9.,\-]+$/);
});

test('sign out is part of the footer model, with the phone board wording', () => {
  const f = railFooter({ authenticated: true, username: 'ella', role: 'owner', auth_required: true });
  assert.deepEqual(f.signOut, { label: 'Sign out' });
  assert.equal(railFooter({ authenticated: true, username: 'ella', role: 'owner', auth_required: false }).signOut, null);
  assert.equal(railFooter({ authenticated: false, username: undefined, role: undefined, auth_required: true }).signOut, null);
  assert.equal(railFooter(undefined).signOut, null);
});

test('the sign out glyph is plain path data', () => {
  assert.match(FOOTER_GLYPHS.signOut.replace(/ /g, ''), /^[MmLlHhVvAaZzCcSsQqTt0-9.,\-]+$/);
});
