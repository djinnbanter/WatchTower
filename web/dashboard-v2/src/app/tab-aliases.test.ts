import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { canonicalTab, resolveDeskTab } from './tab-aliases.js';
import { deskNav, implementedPages } from '../nav-items.ts';

const IMPLEMENTED = [
  'overview',
  'docs',
  'issues',
  'roadmap',
  'settings',
];

function search(qs: string): URLSearchParams {
  return new URLSearchParams(qs);
}

describe('canonicalTab', () => {
  it('maps tab=help to docs', () => {
    assert.equal(canonicalTab(search('tab=help')), 'docs');
  });

  it('maps HELP case-insensitively', () => {
    assert.equal(canonicalTab(search('tab=HELP')), 'docs');
  });

  it('maps a bare help query flag to docs', () => {
    assert.equal(canonicalTab(search('help')), 'docs');
  });

  it('maps tab=lab and tab=wizard to overview', () => {
    assert.equal(canonicalTab(search('tab=lab')), 'overview');
    assert.equal(canonicalTab(search('tab=wizard')), 'overview');
  });

  it('leaves real desk tabs unchanged', () => {
    assert.equal(canonicalTab(search('tab=docs')), 'docs');
    assert.equal(canonicalTab(search('tab=issues')), 'issues');
  });
});

describe('resolveDeskTab', () => {
  it('opens Help Center for tab=help', () => {
    assert.equal(resolveDeskTab(search('tab=help'), IMPLEMENTED), 'docs');
  });

  it('falls unknown tabs back to overview, not a blank page', () => {
    assert.equal(resolveDeskTab(search('tab=not-a-page'), IMPLEMENTED), 'overview');
  });
});

describe('implementedPages / deskNav', () => {
  it('includes kit when DEV', () => {
    assert.equal(implementedPages(true).includes('kit'), true);
  });

  it('omits kit when not DEV', () => {
    assert.equal(implementedPages(false).includes('kit'), false);
  });

  it('resolveDeskTab tab=kit stays kit when DEV', () => {
    assert.equal(resolveDeskTab(search('tab=kit'), implementedPages(true)), 'kit');
  });

  it('resolveDeskTab tab=kit is overview when not DEV', () => {
    assert.equal(resolveDeskTab(search('tab=kit'), implementedPages(false)), 'overview');
  });

  it('deskNav has no Lab items when not DEV', () => {
    assert.equal(deskNav(false).some((item) => item.group === 'Lab'), false);
  });

  it('deskNav still has Lab Kit when DEV', () => {
    assert.equal(deskNav(true).some((item) => item.id === 'kit' && item.group === 'Lab'), true);
  });
});
