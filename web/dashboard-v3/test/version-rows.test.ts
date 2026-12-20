import assert from 'node:assert/strict';
import { test } from 'node:test';
import { buildVersionRows, bundledVersion, compactDownloads, compactGameVersions, downloadsText, CANT_TELL, idMatchSwitchNote, platformLabel, sameRelease } from '../src/pages/mods/detailView';
import type { ModMutateVersion } from '../src/pages/mods/modsTypes';

const v = (version_number: string, date: string): ModMutateVersion =>
  ({ id: `id-${version_number}`, version_number, date_published: date, changelog: '' }) as ModMutateVersion;

test('sameRelease drops a v, an mc prefix and a +build suffix', () => {
  assert.equal(sameRelease('6.0.10', '6.0.10+mc1.21.1'), true);
  assert.equal(sameRelease('6.0.10', 'mc1.21.1-6.0.10'), true);
  assert.equal(sameRelease('6.0.10', 'v6.0.10'), true);
  assert.equal(sameRelease('6.0.10', '6.0.11'), false);
  assert.equal(sameRelease('6.0.10', '6.0.10-fix1'), false);
});

test('running 6.0.10 matches Modrinth 6.0.10+mc1.21.1 and nothing reads newer', () => {
  const rows = buildVersionRows([v('6.0.10+mc1.21.1', '2026-12-01T00:00:00Z'), v('6.0.9+mc1.21.1', '2026-11-01T00:00:00Z')], '6.0.10');
  assert.deepEqual(rows.map((r) => [r.version, r.kind]), [['6.0.10+mc1.21.1', 'running'], ['6.0.9+mc1.21.1', 'older']]);
});

test('mc-prefixed version is the running row too', () => {
  const rows = buildVersionRows([v('mc1.21.1-6.0.10', '2026-12-01T00:00:00Z')], '6.0.10');
  assert.deepEqual(rows.map((r) => r.kind), ['running']);
});

test('a -fix1 build is newer than the plain number', () => {
  const rows = buildVersionRows([v('6.0.10-fix1', '2026-12-05T00:00:00Z')], '6.0.10');
  assert.deepEqual(rows.map((r) => [r.version, r.kind]), [['6.0.10-fix1', 'newer']]);
});

test('running 6.0.8 with two later releases gives two newer rows', () => {
  const rows = buildVersionRows(
    [v('6.0.10+mc1.21.1', '2026-12-01T00:00:00Z'), v('6.0.9+mc1.21.1', '2026-11-01T00:00:00Z')],
    '6.0.8',
  );
  assert.deepEqual(rows.map((r) => [r.version, r.kind]), [['6.0.10+mc1.21.1', 'newer'], ['6.0.9+mc1.21.1', 'newer']]);
  assert.ok(rows.every((r) => r.isNewer && !r.isRunning));
});

test('equal numbers are never newer when the running one is listed with a build tag', () => {
  const rows = buildVersionRows(
    [v('6.0.10+mc1.21.1', '2026-12-01T00:00:00Z'), v('6.0.10+mc1.20.1', '2026-12-02T00:00:00Z')],
    '6.0.10',
  );
  assert.equal(rows.filter((r) => r.kind === 'newer').length, 0);
});

test('bundledVersion: file name gives the version when the jar reports ?', () => {
  assert.equal(bundledVersion({ version: '?', nested_path: 'META-INF/jarjar/Registrate-MC1.21-1.3.0+67.jar' }), '1.3.0+67');
  assert.equal(bundledVersion({ version: '?', nestedPath: 'META-INF/jarjar/Registrate-MC1.21-1.3.0+67.jar' }), '1.3.0+67');
});

test('bundledVersion: a real version wins over the file name', () => {
  assert.equal(bundledVersion({ version: '1.0.6', nested_path: 'META-INF/jarjar/x-9.9.9.jar' }), '1.0.6');
});

test('bundledVersion: no digits gives an empty string, never a question mark', () => {
  assert.equal(bundledVersion({ version: '?', nested_path: 'META-INF/jarjar/thing.jar' }), '');
  assert.equal(bundledVersion({}), '');
});

test('a plain 6.0.10 is newer than a running 6.0.10-beta.2', () => {
  const rows = buildVersionRows([v('6.0.10', '2026-12-01T00:00:00Z'), v('6.0.10-beta.2', '2026-11-20T00:00:00Z')], '6.0.10-beta.2');
  assert.deepEqual(rows.map((r) => [r.version, r.kind]), [['6.0.10', 'newer'], ['6.0.10-beta.2', 'running']]);
});

test('a beta of the same number is not newer than the running plain release', () => {
  const rows = buildVersionRows([v('6.0.10-beta.3', '2026-12-09T00:00:00Z'), v('6.0.10', '2026-12-01T00:00:00Z')], '6.0.10');
  assert.equal(rows.filter((r) => r.kind === 'newer').length, 0);
});

test('game-version prefixed numbers compare by the mod number', () => {
  const list = [v('1.21.1-6.0.10', '2026-12-01T00:00:00Z'), v('1.21.1-6.0.9', '2026-11-01T00:00:00Z'), v('1.21.1-6.0.8', '2026-10-01T00:00:00Z')];
  // running is not in the list: fallback path (6.0.8.5 sits between 6.0.8 and 6.0.9)
  const rows = buildVersionRows(list, '1.21.1-6.0.8.5');
  assert.deepEqual(rows.filter((r) => r.kind === 'newer').map((r) => r.version), ['1.21.1-6.0.10', '1.21.1-6.0.9']);
  const listed = buildVersionRows(list, '1.21.1-6.0.9');
  assert.deepEqual(listed.map((r) => [r.version, r.kind]), [['1.21.1-6.0.10', 'newer'], ['1.21.1-6.0.9', 'running'], ['1.21.1-6.0.8', 'older']]);
});

test('running version itself is never newer', () => {
  const rows = buildVersionRows([v('1.21.1-6.0.9', '2026-11-01T00:00:00Z')], 'mc1.21.1-6.0.9');
  assert.equal(rows.filter((r) => r.kind === 'newer').length, 0);
});

test('unparsable version numbers fall back to the newest by date', () => {
  const rows = buildVersionRows([v('spring-update', '2026-12-01T00:00:00Z'), v('winter-update', '2026-11-01T00:00:00Z')], 'autumn');
  assert.deepEqual(rows.map((r) => [r.version, r.kind]), [['spring-update', 'newer'], ['winter-update', 'older']]);
});

test('every version is listed newest first, with the new fields', () => {
  const list: ModMutateVersion[] = [
    { ...v('6.0.8', '2026-11-20T00:00:00Z'), version_type: 'beta', game_versions: ['1.21', '1.21.1'], loaders: ['neoforge'], downloads: 1234567 },
    { ...v('6.0.6', '2026-10-29T00:00:00Z'), game_versions: ['1.21.1'], loaders: ['neoforge'], downloads: 900 },
    { ...v('6.0.5', '2026-10-01T00:00:00Z'), version_type: 'alpha' },
  ];
  const rows = buildVersionRows(list, '6.0.6');
  assert.deepEqual(rows.map((r) => r.version), ['6.0.8', '6.0.6', '6.0.5']);
  assert.deepEqual(rows.map((r) => [r.isRunning, r.isNewer]), [[false, true], [true, false], [false, false]]);
  assert.deepEqual(rows.map((r) => r.type), ['beta', 'release', 'alpha']);
  assert.equal(rows[0]!.downloads, 1234567);
  assert.deepEqual(rows[0]!.gameVersions, ['1.21', '1.21.1']);
  assert.deepEqual(rows[0]!.loaders, ['neoforge']);
  assert.equal(rows[0]!.published, '2026-11-20T00:00:00Z');
  assert.equal(rows[2]!.downloads, 0);
  assert.deepEqual(rows.map((r) => r.canPick), [true, false, false]);
});

test('a beta of the running number is older, the plain release is newer', () => {
  const rows = buildVersionRows([v('6.0.6', '2026-10-30T00:00:00Z'), v('6.0.6-beta.1', '2026-10-20T00:00:00Z')], '6.0.6-beta.1');
  assert.deepEqual(rows.map((r) => [r.version, r.isNewer, r.isRunning]), [['6.0.6', true, false], ['6.0.6-beta.1', false, true]]);
});

test('two builds with the same number: the exact string is the running one', () => {
  const rows = buildVersionRows([v('6.0.6+mc1.20.1', '2026-10-30T00:00:00Z'), v('6.0.6+mc1.21.1', '2026-10-29T00:00:00Z')], '6.0.6+mc1.21.1');
  assert.deepEqual(rows.map((r) => r.isRunning), [false, true]);
});

test('300 versions come back whole and sorted', () => {
  const list = Array.from({ length: 300 }, (_, i) => v(`1.${i}.0`, new Date(Date.UTC(2025, 0, 1 + i)).toISOString()));
  const rows = buildVersionRows(list, '1.10.0');
  assert.equal(rows.length, 300);
  assert.equal(rows[0]!.version, '1.299.0');
  assert.equal(rows.filter((r) => r.isNewer).length, 289);
});

test('the updated-from version stays switchable when it is in the list', () => {
  const rows = buildVersionRows([v('6.0.8', '2026-11-20T00:00:00Z'), v('6.0.6', '2026-10-29T00:00:00Z'), v('6.0.5', '2026-10-01T00:00:00Z')], '6.0.6', '6.0.5');
  assert.deepEqual(rows.map((r) => [r.version, r.kind, r.canPick]), [['6.0.8', 'newer', true], ['6.0.6', 'running', false], ['6.0.5', 'from', true]]);
});

test('compactGameVersions, platformLabel, compactDownloads', () => {
  assert.equal(compactGameVersions(['1.21', '1.21.1']), '1.21-1.21.1');
  assert.equal(compactGameVersions(['1.20.1']), '1.20.1');
  assert.equal(compactGameVersions(['1.21.1', '1.20.1']), '1.20.1, 1.21.1');
  assert.equal(compactGameVersions(['1.19.2', '1.20.1', '1.21.1']), '1.19.2, 1.20.1 +1');
  assert.equal(platformLabel(['neoforge']), 'NeoForge');
  assert.equal(platformLabel(['forge', 'fabric']), 'Forge / Fabric');
  assert.equal(compactDownloads(950), '950');
  assert.equal(compactDownloads(1234), '1.2K');
  assert.equal(compactDownloads(1234567), '1.2M');
  assert.equal(compactDownloads(0), '0');
});

test('a row with downloads 1234567 shows 1.2M, and a row without a count shows a dash', () => {
  const rows = buildVersionRows([{ ...v('6.0.8', '2026-11-20T00:00:00Z'), downloads: 1234567 }, v('6.0.6', '2026-10-29T00:00:00Z')], '6.0.6');
  assert.equal(downloadsText(rows[0]!), '1.2M');
  assert.equal(downloadsText(rows[1]!), '-');
});

test('on a NeoForge 1.21.1 server only matching versions are newer or switchable', () => {
  const mk = (n: string, loaders: string[], game: string[]): ModMutateVersion =>
    ({ ...v(n, '2026-12-10T00:00:00Z'), loaders, game_versions: game }) as ModMutateVersion;
  const list = [
    mk('6.0.9-forge', ['forge'], ['1.21.1']),
    mk('0.5.1.j', ['neoforge'], ['1.20.1']),
    mk('6.0.9', ['neoforge'], ['1.21.1']),
    mk('6.0.6', ['neoforge'], ['1.21.1']),
  ];
  const rows = buildVersionRows(list, '6.0.6', undefined, { loader: 'neoforge', minecraft: '1.21.1' });
  const by = (n: string) => rows.find((r) => r.version === n)!;
  assert.deepEqual([by('6.0.9-forge').isNewer, by('6.0.9-forge').canPick, by('6.0.9-forge').notForServer], [false, false, 'Forge only']);
  assert.deepEqual([by('0.5.1.j').isNewer, by('0.5.1.j').canPick, by('0.5.1.j').notForServer], [false, false, 'For 1.20.1']);
  assert.deepEqual([by('6.0.9').isNewer, by('6.0.9').canPick, by('6.0.9').notForServer], [true, true, '']);
  assert.equal(by('6.0.6').isRunning, true);
  assert.equal(by('6.0.6').notForServer, '');
});

test('an unknown server loader or Minecraft version makes no row newer or switchable', () => {
  const list = [{ ...v('6.0.9', '2026-12-10T00:00:00Z'), loaders: ['neoforge'], game_versions: ['1.20.1'] }, { ...v('6.0.6', '2026-11-01T00:00:00Z'), loaders: ['neoforge'], game_versions: ['1.21.1'] }] as ModMutateVersion[];
  for (const server of [{ loader: 'neoforge' }, { minecraft: '1.21.1' }, {}]) {
    const rows = buildVersionRows(list, '6.0.6', undefined, server);
    const r = rows.find((x) => x.version === '6.0.9')!;
    assert.deepEqual([r.isNewer, r.canPick, r.notForServer], [false, false, CANT_TELL]);
    assert.equal(rows.find((x) => x.version === '6.0.6')!.isRunning, true);
  }
  assert.equal(buildVersionRows(list, '6.0.6').find((x) => x.version === '6.0.9')!.isNewer, true);
});

test('a jar matched by mod id gets the cannot-switch note, a file match does not', () => {
  assert.match(idMatchSwitchNote('id'), /matched by mod id, not by its file/);
  assert.equal(idMatchSwitchNote('file'), '');
  assert.equal(idMatchSwitchNote(undefined), '');
});

test('compactDownloads rounds before it picks the unit', () => {
  assert.equal(compactDownloads(999), '999');
  assert.equal(compactDownloads(1000), '1.0K');
  assert.equal(compactDownloads(999_950), '1.0M');
  assert.equal(compactDownloads(1_234_567), '1.2M');
});
