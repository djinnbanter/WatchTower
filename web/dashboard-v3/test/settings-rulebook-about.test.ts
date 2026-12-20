import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { settingsParams } from '../src/app/pages';
import { aboutFocusesRulebook } from '../src/pages/settings/rulebookView';
import { sectionFromSearch } from '../src/pages/settings/pageModel';
import { SETTINGS_TILES } from '../src/pages/settings/settingsView';

const dir = join(import.meta.dirname, '..', 'src', 'pages', 'settings');
const read = (f: string) => readFileSync(join(dir, f), 'utf8');

test('About draws the rulebook block next to the WatchTower update check', () => {
  const about = read('AboutPanel.tsx');
  assert.match(about, /import \{ RulebookBlock \} from '\.\/RulebookBlock'/);
  assert.ok(about.indexOf('Check now') < about.indexOf('<RulebookBlock'), 'block comes after the update check');
  const block = read('RulebookBlock.tsx');
  const words = block + read('rulebookView.ts');
  for (const word of ['Advanced', 'Stay on built-in', 'Use official', 'Roll back to previous', 'Pin a version']) assert.ok(words.includes(word), word);
  assert.equal(block.split("'Check now'").length - 1, 1, 'the rulebook card has its own Check now');
  assert.match(block, /const showCheck = check !== undefined && canAct && update\.updatesEnabled;/, 'no button for viewers or while updates are off');
  assert.ok(!about.includes('Promise.all'), 'the WatchTower Check now no longer runs the rulebook check');
});

test('Monitoring no longer draws a rulebook or a rule list', () => {
  const page = read('SettingsPage.tsx');
  assert.ok(!page.includes('RulesPanel'));
  assert.ok(!existsSync(join(dir, 'RulesPanel.tsx')));
  assert.ok(!page.includes("section === 'rules'"));
});

test('old rulebook and rules links open About with the rulebook in focus', () => {
  for (const q of ['?tab=settings&panel=rulebook', '?tab=settings&panel=rules', '?tab=settings&section=rulebook']) {
    assert.deepEqual(settingsParams(q), { panel: 'about', focus: 'rulebook' }, q);
    assert.deepEqual(sectionFromSearch(q), { section: 'about' }, q);
  }
  assert.equal(aboutFocusesRulebook('rulebook'), true);
  assert.equal(aboutFocusesRulebook('pin'), true);
  assert.equal(aboutFocusesRulebook(undefined), false);
  assert.equal(aboutFocusesRulebook('cloud'), false);
});

test('no custom or local rule UI is left in Settings or Sources', () => {
  const files = [
    ...readdirSync(dir)
      .filter((f) => /\.(tsx?|css)$/.test(f))
      .map((f) => join(dir, f)),
    ...['SourcesPage.tsx', 'view.ts', 'types.ts'].map((f) => join(dir, '..', 'sources', f)),
  ];
  for (const f of files) {
    const text = readFileSync(f, 'utf8');
    assert.ok(!/Your rules|Every rule, with its switch|Show rules from source|Replaced by your local rule|source === 'local'/.test(text), f);
  }
  const tiles = JSON.stringify(SETTINGS_TILES);
  assert.ok(!/local rule|your own rule/i.test(tiles));
});

test('the Alerts checks list does not show raw conf keys', () => {
  assert.ok(!/title=\{c\.key\}/.test(read('AlertsList.tsx')));
});

// ---- beta.5 About: three cards ----
import { hostFact } from '../src/pages/settings/about/aboutView';

test('About has one layout, one WatchTower Check now and one rulebook switch', () => {
  const about = read('AboutPanel.tsx');
  assert.ok(!about.includes('draftChoice'), 'no preview drafts left');
  assert.match(about, /import AboutCards from '\.\/about\/AboutCards'/);
  assert.equal(about.split("'Check now'").length - 1, 1, 'one Check now button');
  assert.ok(!read('about/AboutCards.tsx').includes('Check now'));
  const block = read('RulebookBlock.tsx');
  assert.equal(block.split('<SwitchButton').length - 1, 1, 'one rulebook switch');
  assert.ok(!/rb-why|bare/.test(block), 'no grey reasons beside the buttons and no bare body');
});

test('Host panel fact reads as plain words for every kind of answer', () => {
  const h = (id: string, name: string, source: string) => ({ id, kind: '', name, source });
  assert.equal(hostFact(h('self', 'No panel (start script or service)', 'detected'), ''), 'None, started by a script or service');
  assert.equal(hostFact(h('self', 'No panel (start script or service)', 'owner'), ''), 'None, started by a script or service (you chose)');
  assert.equal(hostFact(h('other-host', 'Another host (not listed)', 'owner'), ''), 'Another host, not on the list (you chose)');
  assert.equal(hostFact(h('pterodactyl', 'Pterodactyl', 'detected'), ''), 'Pterodactyl, detected');
  assert.equal(hostFact(h('amp', 'CubeCoders AMP', 'owner'), ''), 'CubeCoders AMP (you chose)');
  assert.equal(hostFact(null, ''), 'None found');
  assert.equal(hostFact(null, 'none'), 'None found');
  assert.equal(hostFact(null, 'Crafty'), 'Crafty');
  for (const id of ['self', 'other-host', 'amp']) assert.ok(!hostFact(h(id, 'X (y)', 'detected'), '').includes('(found)'), id);
});
