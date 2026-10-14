import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  AUTH_UNAVAILABLE_COPY,
  BIND_EXPOSED_COPY,
  BIND_WIKI_SLUG,
  bindExposed,
  loginErrorIsAuthUnavailable,
  shouldShowBindWarning,
} from './bind-warning';

describe('bindExposed', () => {
  it('reads boolean and string true', () => {
    assert.equal(bindExposed({ bind_exposed: true }), true);
    assert.equal(bindExposed({ bind_exposed: 'true' }), true);
    assert.equal(bindExposed({ bind_exposed: false }), false);
    assert.equal(bindExposed({}), false);
    assert.equal(bindExposed(null), false);
  });
});

describe('shouldShowBindWarning', () => {
  it('shows when config is exposed', () => {
    assert.equal(shouldShowBindWarning({ bind_exposed: true }, ''), true);
  });
  it('shows on preview hatch even when config is false', () => {
    assert.equal(shouldShowBindWarning({ bind_exposed: false }, '?bind=1'), true);
  });
  it('hides when neither', () => {
    assert.equal(shouldShowBindWarning({ bind_exposed: false }, ''), false);
  });
});

describe('loginErrorIsAuthUnavailable', () => {
  it('matches the jar error token', () => {
    assert.equal(loginErrorIsAuthUnavailable('401 /api/auth/login: auth_unavailable'), true);
    assert.equal(loginErrorIsAuthUnavailable('Sign-in failed'), false);
  });
});

describe('copy', () => {
  it('names the reset command and wiki slug', () => {
    assert.match(AUTH_UNAVAILABLE_COPY, /\/watchtower dashboard reset-password/);
    assert.match(BIND_EXPOSED_COPY, /8787/);
    assert.equal(BIND_WIKI_SLUG, 'Security-and-Access');
    assert.equal(/telemetry/i.test(BIND_EXPOSED_COPY), false);
  });
});
