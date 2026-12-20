import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createElement } from 'react';
import { renderToString } from 'react-dom/server';
import { ConfirmDialog } from '../src/kit/ConfirmDialog';
import { PAGES, activityParams, crashesParams, hrefFor, insightsParams, issuesParams, logsParams, modsParams, pageForLocation, pageForPath, sectionForLocation, settingsParams, setupParams, docsParams, sparkParams } from '../src/app/pages';
import type { ModsFilterId, ModsSortId, ModsView } from '../src/app/pages';
import { railItems } from '../src/app/railItems';

const V2_IDS = [
  'overview', 'live', 'insights', 'session', 'startup', 'issues', 'crashes', 'spark', 'logs',
  'mods', 'mod-tree', 'backups', 'activity', 'sources', 'docs', 'settings', 'kit',
];
const V3_ID_FOR: Record<string, string> = { session: 'players' };
const IS_DEV = Boolean((import.meta as { env?: { DEV?: boolean } }).env?.DEV);

test('every v2 page id has a v3 page or redirect', () => {
  for (const id of V2_IDS) {
    if (id === 'kit' && !IS_DEV) continue;
    const v3 = V3_ID_FOR[id] ?? id;
    assert.ok(PAGES.some((p) => p.id === v3), `missing v3 page for v2 id ${id}`);
  }
});

test('session maps to players', () => {
  assert.equal(pageForPath('/players'), 'players');
  assert.equal(PAGES.find((p) => p.id === 'players')?.path, '/players');
});

test('unknown path has no page', () => {
  assert.equal(pageForPath('/nope'), null);
});

test('no two pages share a path or an id', () => {
  assert.equal(new Set(PAGES.map((p) => p.path)).size, PAGES.length);
  assert.equal(new Set(PAGES.map((p) => p.id)).size, PAGES.length);
});

const STAGE: Record<string, number> = {
  overview: 3, issues: 3, crashes: 4, logs: 4, activity: 4, live: 5, startup: 5, insights: 5, spark: 5,
  mods: 6, 'mod-tree': 6, backups: 7, storage: 7, sources: 7, settings: 7, support: 7, players: 8, docs: 8, kit: 1,
};

test('every page stage matches the spec table', () => {
  for (const p of PAGES) assert.equal(p.stage, STAGE[p.id], `${p.id} stage`);
  assert.ok(PAGES.length >= 18);
});

test('rail groups follow the brief', () => {
  const ids = (g: string) => PAGES.filter((p) => p.group === g).map((p) => p.id);
  assert.deepEqual(ids('Watch'), ['overview', 'live', 'insights', 'startup', 'spark', 'players']);
  assert.deepEqual(ids('Fix'), ['issues', 'crashes', 'logs', 'activity']);
  assert.deepEqual(ids('Server').slice(0, 6), ['mods', 'mod-tree', 'backups', 'storage', 'sources', 'settings']);
  assert.deepEqual(ids('Help'), ['docs']);
});

const JAVA_HREFS: Array<[string, string]> = [
  ['?tab=crashes&group=ab12%2Fcd', 'crashes'],
  ['?tab=mods&mod=create', 'mods'],
  ['?tab=settings', 'settings'],
  ['?tab=settings&panel=internet', 'settings'],
  ['?tab=docs&wiki=Home', 'docs'],
];

test('each Java href form opens the right page', () => {
  for (const [href, id] of JAVA_HREFS) {
    assert.equal(pageForLocation(href.slice(href.indexOf('?') + 1)), id, href);
  }
});

test('v2 tab aliases and the tree view resolve', () => {
  assert.equal(pageForLocation('tab=session'), 'players');
  assert.equal(pageForLocation('tab=help'), 'docs');
  assert.equal(pageForLocation('tab=lab'), 'overview');
  assert.equal(pageForLocation('tab=mods&view=tree'), 'mod-tree');
  assert.equal(pageForLocation('tab=MODS'), 'mods');
});

test('no tab means Overview, an unknown tab means no page', () => {
  assert.equal(pageForLocation(''), 'overview');
  assert.equal(pageForLocation('wiki=Home'), 'overview');
  assert.equal(pageForLocation('tab=nope'), null);
});

test('every v2 tab id resolves to a page', () => {
  for (const id of V2_IDS) {
    if (id === 'kit' && !IS_DEV) continue;
    assert.ok(pageForLocation(`tab=${id}`), `tab=${id}`);
  }
});

test('every rail href has the path / so the jar serves it', () => {
  for (const g of railItems(PAGES, {})) {
    for (const item of g.items) {
      assert.equal(new URL(item.href, 'http://host/').pathname, '/', item.href);
      assert.equal(pageForLocation(item.href.split('?')[1] ?? ''), item.id, item.href);
    }
  }
});

test('hrefFor builds the v2 form', () => {
  assert.equal(hrefFor('overview'), '/');
  assert.equal(hrefFor('live'), '?tab=live');
  assert.equal(hrefFor('docs', { wiki: 'Home' }), '?tab=docs&wiki=Home');
});

test('sectionForLocation reads the settings section', () => {
  assert.equal(sectionForLocation('?tab=settings&section=storage'), 'storage');
  assert.equal(sectionForLocation('?tab=settings'), null);
});

test('settingsParams reads panel first, then section, else the tile grid (P1)', () => {
  assert.deepEqual(settingsParams(''), {});
  assert.deepEqual(settingsParams('?tab=settings'), {});
  assert.deepEqual(settingsParams('?tab=settings&panel=internet'), { panel: 'internet' });
  assert.deepEqual(settingsParams('?tab=settings&section=storage'), { panel: 'storage' });
  assert.deepEqual(settingsParams('?tab=settings&section=audit'), { panel: 'audit' });
  assert.deepEqual(settingsParams('?tab=settings&panel=storage&section=audit'), { panel: 'storage' });
  assert.deepEqual(settingsParams('?tab=settings&panel=nope'), {});
  assert.deepEqual(settingsParams('?tab=settings&panel=nope&section=audit'), { panel: 'audit' });
  assert.deepEqual(settingsParams('?tab=settings&panel=rules'), { panel: 'about', focus: 'rulebook' });
  assert.deepEqual(settingsParams('?tab=settings&panel=security&focus=totp'), { panel: 'security', focus: 'totp' });
  for (const id of ['general', 'appearance', 'monitoring', 'backups', 'storage', 'internet', 'alerts', 'security', 'integrations', 'accounts', 'audit', 'about']) {
    assert.equal(settingsParams('?panel=' + id).panel, id);
  }
  assert.equal(hrefFor('settings', { panel: 'internet' }), '?tab=settings&panel=internet');
});

test('support is a page reached from the footer, never a rail row', () => {
  assert.equal(pageForLocation('?tab=support'), 'support');
  assert.equal(pageForPath('/support'), 'support');
  assert.equal(PAGES.find((p) => p.id === 'support')?.group, 'Footer');
  assert.equal(hrefFor('support'), '?tab=support');
  for (const g of railItems(PAGES, {})) assert.ok(!g.items.some((i) => i.id === 'support'), 'support in rail');
});

test('issuesParams preserves view and issue, and maps tools to active (P1)', () => {
  assert.equal(pageForLocation('?tab=issues&view=reviewed&issue=x'), 'issues');
  assert.deepEqual(issuesParams('?tab=issues&view=reviewed&issue=x'), { view: 'reviewed', issue: 'x', hasView: true });
  assert.deepEqual(issuesParams('?tab=issues&view=tools'), { view: 'active', issue: undefined, hasView: true });
  assert.deepEqual(issuesParams('?tab=issues&issue=lag:a'), { view: 'active', issue: 'lag:a', hasView: false });
  const round = hrefFor('issues', { view: 'active', issue: 'lag:a' });
  assert.equal(pageForLocation(round), 'issues');
  assert.deepEqual(issuesParams(round), { view: 'active', issue: 'lag:a', hasView: true });
});

test('overview resolves ?tab=overview and / to OverviewPage', () => {
  assert.equal(pageForLocation(''), 'overview');
  assert.equal(pageForLocation('?tab=overview'), 'overview');
  assert.equal(pageForPath('/'), 'overview');
  const def = PAGES.find((p) => p.id === 'overview')!;
  assert.match(def.load.toString(), /OverviewPage/);
  const issuesDef = PAGES.find((p) => p.id === 'issues')!;
  assert.match(issuesDef.load.toString(), /IssuesPage/);
});

test('crashesParams, logsParams and activityParams preserve Stage 4 query params and aliases (P6)', () => {
  assert.deepEqual(crashesParams('?tab=crashes&view=reviewed&group=fp-1'), { view: 'reviewed', group: 'fp-1', hasView: true });
  assert.deepEqual(crashesParams('?tab=crashes&view=active&group=fp-2'), { view: 'review', group: 'fp-2', hasView: true });
  assert.deepEqual(crashesParams('?tab=crashes&view=inbox'), { view: 'review', group: undefined, hasView: true });
  assert.deepEqual(crashesParams('?tab=crashes&view=tools'), { view: 'review', group: undefined, hasView: true });
  assert.deepEqual(crashesParams('?tab=crashes&group=fp-3'), { view: 'review', group: 'fp-3', hasView: false });

  assert.deepEqual(logsParams('?tab=logs&file=debug.log'), { file: 'debug.log' });
  assert.deepEqual(logsParams('?tab=logs'), { file: undefined });

  assert.deepEqual(activityParams('?tab=activity&range=24h'), { range: '24h' });
  assert.deepEqual(activityParams('?tab=activity&range=7d'), { range: '7d' });
  assert.deepEqual(activityParams('?tab=activity&range=30d'), { range: '30d' });
  assert.deepEqual(activityParams('?tab=activity'), { range: '7d' });
});

test('crashes, logs, and activity resolve to CrashesPage, LogsPage, and ActivityPage', () => {
  for (const [id, pattern] of [
    ['crashes', /CrashesPage/],
    ['logs', /LogsPage/],
    ['activity', /ActivityPage/],
  ] as const) {
    assert.equal(pageForLocation(`?tab=${id}`), id);
    assert.equal(pageForPath(`/${id}`), id);
    const def = PAGES.find((p) => p.id === id)!;
    assert.match(def.load.toString(), pattern);
  }
});

test('insightsParams resolves all 7 tabs, legacy aliases, and window (P4, P6, P9)', () => {
  for (const view of ['overview', 'incidents', 'load', 'schedule', 'world', 'configs', 'digest'] as const) {
    assert.deepEqual(insightsParams(`?tab=insights&view=${view}`), { view, window: '7d' });
  }
  assert.deepEqual(insightsParams('?tab=insights'), { view: 'overview', window: '7d' });
  assert.deepEqual(insightsParams('?tab=insights&view=schedule'), { view: 'schedule', window: '7d' });
  assert.deepEqual(insightsParams('?tab=insights&view=storage'), { view: 'world', window: '7d' });
  assert.deepEqual(insightsParams('?tab=insights&view=patterns&panel=schedule&window=30d'), { view: 'schedule', window: '30d' });
  assert.deepEqual(insightsParams('?tab=insights&view=patterns&panel=incidents'), { view: 'incidents', window: '7d' });
  assert.deepEqual(insightsParams('?tab=insights&view=patterns&panel=overview&window=30d'), { view: 'overview', window: '30d' });
  assert.equal(pageForLocation('?tab=insights&view=mod-changes'), 'activity');
});

test('Storage is its own page, and old Insights storage links land on it (P8)', () => {
  assert.equal(pageForPath('/storage'), 'storage');
  assert.equal(PAGES.find((p) => p.id === 'storage')?.group, 'Server');
  assert.equal(pageForLocation('tab=storage'), 'storage');
  assert.equal(pageForLocation('tab=insights&view=storage'), 'storage');
  assert.equal(pageForLocation('tab=insights&view=patterns&panel=storage'), 'storage');
  assert.equal(pageForLocation('tab=insights&view=world'), 'insights');
  assert.equal(hrefFor('storage'), '?tab=storage');
});

test('the old load link still opens Load (P9)', () => {
  assert.deepEqual(insightsParams('?tab=insights&view=load&window=30d'), { view: 'load', window: '30d' });
});

test('sparkParams resolves all 6 views, legacy aliases, and deep-link params (P5, P6)', () => {
  for (const view of ['findings', 'mods', 'timeline', 'world', 'technical', 'compare'] as const) {
    assert.deepEqual(sparkParams(`?tab=spark&view=${view}`), {
      profile: undefined,
      view,
      finding: undefined,
      source: undefined,
    });
  }
  assert.deepEqual(sparkParams('?tab=spark'), { profile: undefined, view: 'findings', finding: undefined, source: undefined });
  assert.deepEqual(sparkParams('?tab=spark&view=overview'), { profile: undefined, view: 'findings', finding: undefined, source: undefined });
  assert.deepEqual(sparkParams('?tab=spark&view=sources'), { profile: undefined, view: 'mods', finding: undefined, source: undefined });
  assert.deepEqual(sparkParams('?tab=spark&view=calls'), { profile: undefined, view: 'mods', finding: undefined, source: undefined });
  assert.deepEqual(sparkParams('?tab=spark&view=map'), { profile: undefined, view: 'world', finding: undefined, source: undefined });
  assert.deepEqual(sparkParams('?tab=spark&profile=p1.sparkprofile&view=mods&finding=f-1&source=create'), {
    profile: 'p1.sparkprofile',
    view: 'mods',
    finding: 'f-1',
    source: 'create',
  });
});

test('live, startup, insights, and spark resolve to LivePage, StartupPage, InsightsPage, and SparkPage', () => {
  for (const [id, pattern] of [
    ['live', /LivePage/],
    ['startup', /StartupPage/],
    ['insights', /InsightsPage/],
    ['spark', /SparkPage/],
  ] as const) {
    assert.equal(pageForLocation(`?tab=${id}`), id);
    assert.equal(pageForPath(`/${id}`), id);
    const def = PAGES.find((p) => p.id === id)!;
    assert.match(def.load.toString(), pattern);
  }
});

test('modsParams resolves all views, aliases, filter, mod, panel, and preserves mod-tree placeholder (A2, P4)', () => {
  const views: ModsView[] = ['mods', 'updates', 'conflicts', 'log-errors', 'changes', 'configs'];
  for (const v of views) {
    assert.deepEqual(modsParams(`?tab=mods&view=${v}`), { view: v, mod: undefined, filter: 'all', panel: undefined });
  }
  const sorts: ModsSortId[] = ['name', 'side', 'problems', 'updates'];
  assert.equal(sorts.length, 4);
  const filters: ModsFilterId[] = ['all', 'problems', 'updates', 'off', 'server', 'client', 'unknown'];
  for (const f of filters) {
    const res = modsParams(`?tab=mods&view=overview&mod=create&filter=${f}`);
    assert.equal(res.filter, f);
  }
  assert.deepEqual(modsParams('?tab=mods'), { view: 'mods', mod: undefined, filter: 'all', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=overview&mod=create'), { view: 'mods', mod: 'create', filter: 'all', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=installed'), { view: 'mods', mod: undefined, filter: 'all', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=mod-detail&mod=jei'), { view: 'mods', mod: 'jei', filter: 'all', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=updates-manager'), { view: 'updates', mod: undefined, filter: 'all', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=problems'), { view: 'conflicts', mod: undefined, filter: 'all', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=forensics'), { view: 'conflicts', mod: undefined, filter: 'all', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=overview&filter=client'), { view: 'mods', mod: undefined, filter: 'client', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=mods&filter=updates'), { view: 'updates', mod: undefined, filter: 'updates', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&view=mods&filter=updates&mod=create'), { view: 'mods', mod: 'create', filter: 'updates', panel: undefined });
  assert.deepEqual(modsParams('?tab=mods&mod=create&panel=config/create-common.toml'), {
    view: 'mods',
    mod: 'create',
    filter: 'all',
    panel: 'config/create-common.toml',
  });
  assert.equal(pageForLocation('?tab=mods&view=tree'), 'mod-tree');
  const treeDef = PAGES.find((p) => p.id === 'mod-tree')!;
  assert.match(treeDef.load.toString(), /Placeholder/);
});

test('mods resolves to ModsPage while mod-tree stays a placeholder (A2)', () => {
  assert.equal(pageForLocation('?tab=mods'), 'mods');
  assert.equal(pageForLocation('?tab=mods&mod=create'), 'mods');
  assert.equal(pageForLocation('?tab=mods&view=tree'), 'mod-tree');
  assert.equal(pageForPath('/mods'), 'mods');
  const modsDef = PAGES.find((p) => p.id === 'mods')!;
  assert.match(modsDef.load.toString(), /ModsPage/);
  assert.doesNotMatch(modsDef.load.toString(), /Placeholder/);
  const treeDef = PAGES.find((p) => p.id === 'mod-tree')!;
  assert.match(treeDef.load.toString(), /Placeholder/);
  assert.equal(treeDef.stage, 6);
});

test('ConfirmDialog supports confirmDisabled and hideCancel', () => {
  const html = renderToString(
    createElement(ConfirmDialog, {
      open: true,
      title: 'Confirm update',
      confirmLabel: 'Apply',
      confirmDisabled: true,
      hideCancel: true,
      onConfirm: () => {},
      onCancel: () => {},
      children: 'Target mod',
    }),
  );
  assert.ok(!html.includes('>Cancel<'), 'hideCancel omits Cancel button');
  assert.match(html, /disabled=""[^>]*>Apply</);
});

test('stage 7 ids load their page chunks, never the Placeholder (Task 11)', () => {
  const expected: Record<string, RegExp> = {
    backups: /BackupsPage/,
    sources: /SourcesPage/,
    support: /SupportPage/,
    settings: /SettingsPage/,
  };
  for (const [id, pattern] of Object.entries(expected)) {
    const src = PAGES.find((p) => p.id === id)!.load.toString();
    assert.match(src, pattern, `${id} loads its page`);
    assert.doesNotMatch(src, /Placeholder/, `${id} is not a placeholder`);
  }
  assert.doesNotMatch(String(PAGES.find((p) => p.id === 'settings')!.load), /storage/i);
});

test('stage 8 ids load their page chunks, never the Placeholder (Task 10)', () => {
  const expected: Record<string, RegExp> = {
    players: /players\/PlayersPage/,
    docs: /pages\/docs\/Docs["')]/,
  };
  for (const [id, pattern] of Object.entries(expected)) {
    const src = PAGES.find((p) => p.id === id)!.load.toString();
    assert.match(src, pattern, `${id} loads its page`);
    assert.doesNotMatch(src, /Placeholder/, `${id} is not a placeholder`);
  }
});

test('settings resolves for panel= and for the older section= alias (Task 11)', () => {
  assert.equal(pageForLocation('?tab=settings&panel=internet'), 'settings');
  assert.equal(pageForLocation('?tab=settings&section=storage'), 'settings');
  assert.equal(settingsParams('?tab=settings&panel=internet').panel, 'internet');
  assert.equal(settingsParams('?tab=settings&section=storage').panel, 'storage');
  assert.equal(sectionForLocation('?tab=settings&section=storage'), 'storage');
});

test('setupParams opens the wizard on setup=1 or tab=wizard only', () => {
  assert.deepEqual(setupParams(''), { open: false });
  assert.deepEqual(setupParams('?setup=1'), { open: true });
  assert.deepEqual(setupParams('?setup=0'), { open: false });
  assert.deepEqual(setupParams('?tab=wizard'), { open: true });
  assert.deepEqual(setupParams('?tab=overview'), { open: false });
});

test('a non-owner on tab=wizard still lands on Overview', () => {
  assert.equal(pageForLocation('?tab=wizard'), 'overview');
});

test('settingsParams maps the old rulebook and rules panels to About with a rulebook focus', () => {
  assert.deepEqual(settingsParams('?tab=settings&panel=rulebook'), { panel: 'about', focus: 'rulebook' });
  assert.deepEqual(settingsParams('?tab=settings&section=rulebook'), { panel: 'about', focus: 'rulebook' });
  assert.deepEqual(settingsParams('?tab=settings&panel=rulebook&focus=pin'), { panel: 'about', focus: 'pin' });
});

test('docsParams reads the wiki page name', () => {
  assert.deepEqual(docsParams(''), { wiki: 'Home' });
  assert.deepEqual(docsParams('?wiki=Rulebook'), { wiki: 'Rulebook' });
  assert.deepEqual(docsParams('?wiki=Internet Use'), { wiki: 'Internet-Use' });
  assert.deepEqual(docsParams('?wiki=Rulebook#pin'), { wiki: 'Rulebook' });
  assert.deepEqual(docsParams('?wiki=%20'), { wiki: 'Home' });
  assert.deepEqual(docsParams('?wiki=%23pin'), { wiki: 'Home' });
});
