import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Children, createElement, Fragment, isValidElement } from 'react';
import { deskPageWrapperKey, flattenDeskStations } from './desk-page-keys';

describe('deskPageWrapperKey', () => {
  it('keeps keyed children when a leading conditional is omitted', () => {
    const a = createElement('div', { key: 'a' });
    const b = createElement('div', { key: 'b' });
    const withLeading = Children.toArray([false, a, b]).map((c, i) => deskPageWrapperKey(c, i));
    const without = Children.toArray([a, b]).map((c, i) => deskPageWrapperKey(c, i));
    // toArray may prefix keys (".$a"); both lists must still match.
    assert.deepEqual(withLeading, without);
    assert.equal(withLeading.length, 2);
    assert.notEqual(withLeading[0], '0');
  });

  it('falls back to index when the child has no key', () => {
    const el = createElement('div', null);
    assert.equal(deskPageWrapperKey(el, 0), '0');
  });
});

describe('flattenDeskStations', () => {
  it('unwraps fragments so sibling sections stay separate stations', () => {
    const gauges = createElement('div', { key: 'gauges' });
    const vitals = createElement('section', { key: 'vitals' });
    const host = createElement('section', { key: 'host' });
    const grouped = createElement(Fragment, null, vitals, host);
    const stations = flattenDeskStations([gauges, grouped]);
    assert.equal(stations.length, 3);
    assert.equal(isValidElement(stations[1]) && stations[1].type === 'section', true);
    assert.equal(isValidElement(stations[2]) && stations[2].type === 'section', true);
  });

  it('drops inactive tab panels so they do not add page gap', () => {
    const header = createElement('header', { key: 'header' });
    const nav = createElement('nav', { key: 'nav' });
    const about = createElement('div', { key: 'about' });
    const stations = flattenDeskStations([header, nav, false, false, false, about]);
    assert.equal(stations.length, 3);
    assert.equal(isValidElement(stations[2]) && stations[2].key, 'about');
  });
});
