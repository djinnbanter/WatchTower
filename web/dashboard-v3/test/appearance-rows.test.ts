import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { SPACING_CHOICES } from '../src/app/appearance';
import { GROUPS, HELP, READING_NOTE, choiceSub, zoneHelp } from '../src/pages/settings/appearance/rowsView';

const rows = readFileSync(new URL('../src/pages/settings/appearance/AppearanceRows.tsx', import.meta.url), 'utf8');

test('choice sub line comes from the choice rows', () => {
  assert.equal(choiceSub(SPACING_CHOICES, 'roomy'), 'More air between lines, easier to read');
  assert.equal(choiceSub(SPACING_CHOICES, 'nope'), '');
});

test('zone help names where times are shown', () => {
  assert.equal(zoneHelp('UTC, where it is 10:32 now'), 'Used when Time zone is set to Pick one. Showing times in UTC, where it is 10:32 now.');
});

test('every setting is a row, in order, inside its group', () => {
  const order = ['GROUPS.look', 'label="Theme"', 'label="Accent colour"', 'label="Font"', 'GROUPS.reading', 'label="Line spacing"', 'label="Motion"', 'label="Row height"', 'GROUPS.time', 'label="Time zone"', 'label="Zone"'];
  let at = -1;
  for (const mark of order) {
    const next = rows.indexOf(mark);
    assert.ok(next > at, `${mark} comes after the one before it`);
    at = next;
  }
  assert.equal(rows.split('<SettingRow ').length - 1, 8);
});

test('the three display rows and nothing else carry a sample', () => {
  assert.equal(rows.split('sample={').length - 1, 3);
  for (const s of ['<SpacingSample ', '<MotionSample ', '<DensityRows ']) assert.ok(rows.includes(s), s);
});

test('group names and help lines are short plain sentences', () => {
  const words = [...Object.values(GROUPS), ...Object.values(HELP), READING_NOTE];
  for (const w of words) {
    assert.ok(w.length <= 100, `too long: ${w}`);
    assert.ok(!/[–—]/.test(w), `dash in: ${w}`);
    assert.ok(!/seamless|effortless|simply|just /i.test(w), `filler in: ${w}`);
  }
  for (const h of [...Object.values(HELP), READING_NOTE]) assert.match(h, /\.$/, `ends in a full stop: ${h}`);
});
