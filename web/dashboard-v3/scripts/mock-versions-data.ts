import { MOCK_MOD_VERSIONS, type MockMutateVersion } from './mock-mods-data';

/** A mock version with the download count Modrinth sends (the wire type does not carry it yet). */
export type MockVersionWithDownloads = MockMutateVersion & { downloads: number };

type Spec = {
  version: string;
  date: string;
  type: 'release' | 'beta' | 'alpha';
  downloads: number;
  game: string[];
  loaders: string[];
  notes?: string;
};

function build(project: string, jar: string, s: Spec): MockVersionWithDownloads {
  return {
    id: `${project}-${s.version}`,
    version_number: s.version,
    name: `${jar} ${s.version}`,
    version_type: s.type,
    date_published: s.date,
    changelog: s.notes ?? '',
    loaders: s.loaders,
    game_versions: s.game,
    impact_fingerprint: `ifp_${project}_${s.version.replace(/\W/g, '')}`,
    downloads: s.downloads,
    files: [
      {
        filename: `${jar}-${s.game[s.game.length - 1]}-${s.version}.jar`,
        primary: true,
        size: 16_200_000,
        hashes: { sha512: 'ab12cd34'.repeat(16) },
      },
    ],
  };
}

const NEO = ['neoforge'];
const FORGE = ['forge'];
const G121 = ['1.21.1'];
const G120 = ['1.20.1'];

/** NeoForge 1.21.1 builds the default list does not carry (betas and the 5.x line). */
const NEO_EXTRA: Spec[] = [
  { version: '6.0.5', date: '2026-10-24T11:00:00Z', type: 'release', downloads: 214_300, game: G121, loaders: NEO },
  { version: '6.0.5-beta.2', date: '2026-10-22T18:20:00Z', type: 'beta', downloads: 9_870, game: G121, loaders: NEO },
  { version: '6.0.5-beta.1', date: '2026-10-21T09:40:00Z', type: 'beta', downloads: 6_410, game: G121, loaders: NEO },
  { version: '6.0.4', date: '2026-10-19T15:10:00Z', type: 'release', downloads: 188_950, game: G121, loaders: NEO },
  { version: '6.0.2', date: '2026-10-14T10:30:00Z', type: 'release', downloads: 176_400, game: ['1.21', '1.21.1'], loaders: NEO },
  { version: '6.0.3-beta.1', date: '2026-10-12T20:00:00Z', type: 'beta', downloads: 5_120, game: G121, loaders: NEO },
  { version: '6.0.0', date: '2026-10-05T12:00:00Z', type: 'release', downloads: 402_800, game: ['1.21', '1.21.1'], loaders: NEO },
  { version: '6.0.0-beta.3', date: '2026-09-28T14:45:00Z', type: 'beta', downloads: 31_200, game: G121, loaders: NEO },
  { version: '6.0.0-beta.2', date: '2026-09-20T08:15:00Z', type: 'beta', downloads: 24_900, game: G121, loaders: NEO },
  { version: '6.0.0-beta.1', date: '2026-09-11T17:30:00Z', type: 'beta', downloads: 19_300, game: G121, loaders: NEO },
  { version: '5.1.1', date: '2026-05-30T09:00:00Z', type: 'release', downloads: 1_204_000, game: G121, loaders: NEO },
  { version: '5.1.0', date: '2026-04-20T13:20:00Z', type: 'release', downloads: 1_561_300, game: G121, loaders: NEO },
  { version: '5.1.0-rc.1', date: '2026-04-11T10:00:00Z', type: 'beta', downloads: 48_700, game: G121, loaders: NEO },
  { version: '5.0.2', date: '2026-02-27T16:00:00Z', type: 'release', downloads: 1_890_400, game: G121, loaders: NEO },
  { version: '5.0.1', date: '2026-02-09T11:45:00Z', type: 'release', downloads: 1_320_000, game: G121, loaders: NEO },
  { version: '5.0.0', date: '2026-01-22T12:00:00Z', type: 'release', downloads: 2_104_500, game: G121, loaders: NEO },
  { version: '5.0.0-alpha.2', date: '2026-01-08T19:30:00Z', type: 'alpha', downloads: 8_400, game: G121, loaders: NEO },
  { version: '5.0.0-alpha.1', date: '2025-12-30T10:10:00Z', type: 'alpha', downloads: 6_100, game: G121, loaders: NEO },
];

/** Forge builds for 1.21.1, named so they never clash with the NeoForge numbers. */
const FORGE_121: Spec[] = [
  { version: '6.0.9-forge', date: '2026-12-09T12:00:00Z', type: 'release', downloads: 31_900, game: G121, loaders: FORGE },
  { version: '6.0.8-forge', date: '2026-12-03T09:00:00Z', type: 'release', downloads: 28_400, game: G121, loaders: FORGE },
  { version: '6.0.7-forge', date: '2026-11-25T15:30:00Z', type: 'release', downloads: 26_150, game: G121, loaders: FORGE },
  { version: '6.0.6-forge', date: '2026-10-28T11:00:00Z', type: 'release', downloads: 24_700, game: G121, loaders: FORGE },
  { version: '6.0.5-forge', date: '2026-10-23T10:00:00Z', type: 'release', downloads: 21_300, game: G121, loaders: FORGE },
  { version: '6.0.4-forge', date: '2026-10-18T14:00:00Z', type: 'release', downloads: 19_800, game: G121, loaders: FORGE },
  { version: '6.0.0-forge', date: '2026-10-04T12:00:00Z', type: 'release', downloads: 40_200, game: G121, loaders: FORGE },
  { version: '6.0.0-forge-beta.1', date: '2026-09-12T12:00:00Z', type: 'beta', downloads: 3_900, game: G121, loaders: FORGE },
];

/** Forge 1.20.1: the long-lived 0.5.1 line, with the biggest download counts. */
const FORGE_120: Spec[] = [
  ['0.5.1.j', '2026-08-14T10:00:00Z', 'release', 3_410_000],
  ['0.5.1.i', '2026-06-02T10:00:00Z', 'release', 4_020_800],
  ['0.5.1.h', '2026-03-15T10:00:00Z', 'release', 3_870_200],
  ['0.5.1.g', '2025-12-01T10:00:00Z', 'release', 5_160_000],
  ['0.5.1.f', '2025-08-21T10:00:00Z', 'release', 6_204_300],
  ['0.5.1.e', '2025-05-30T10:00:00Z', 'release', 4_730_900],
  ['0.5.1.d', '2025-03-04T10:00:00Z', 'release', 2_981_000],
  ['0.5.1.c', '2024-12-12T10:00:00Z', 'release', 3_540_700],
  ['0.5.1.b', '2024-10-09T10:00:00Z', 'release', 2_260_400],
  ['0.5.1.a', '2024-08-27T10:00:00Z', 'release', 1_718_000],
  ['0.5.1.a-beta.2', '2024-08-15T10:00:00Z', 'beta', 41_200],
  ['0.5.1.a-beta.1', '2024-08-02T10:00:00Z', 'beta', 33_900],
  ['0.5.0.i', '2024-03-12T10:00:00Z', 'release', 2_904_100],
  ['0.5.0.h', '2024-01-20T10:00:00Z', 'release', 1_450_300],
  ['0.5.0.g', '2023-11-02T10:00:00Z', 'release', 1_198_000],
  ['0.5.0.f', '2023-09-18T10:00:00Z', 'release', 988_700],
  ['0.5.0.e', '2023-08-04T10:00:00Z', 'release', 702_100],
  ['0.5.0.d', '2023-06-20T10:00:00Z', 'alpha', 11_800],
].map(([version, date, type, downloads]) => ({
  version: version as string,
  date: date as string,
  type: type as Spec['type'],
  downloads: downloads as number,
  game: version === '0.5.1.j' || version === '0.5.1.i' ? ['1.20', '1.20.1'] : G120,
  loaders: FORGE,
}));

function createAll(): MockVersionWithDownloads[] {
  // The default list's own builds keep their ids so a mock swap job still finds them.
  // Dates are real: 6.0.6 (running) is a month old, 6.0.7 to 6.0.10 came after it, nothing is after today (15 Dec 2026).
  const dates: Record<string, string> = {
    '6.0.10+mc1.21.1': '2026-12-13T10:15:00Z',
    '6.0.9+mc1.21.1': '2026-12-08T16:40:00Z',
    '6.0.8+mc1.21.1': '2026-12-02T08:05:00Z',
    '6.0.7+mc1.21.1': '2026-11-24T13:30:00Z',
    '6.0.6+mc1.21.1': '2026-11-15T12:00:00Z',
  };
  const base = (MOCK_MOD_VERSIONS.create?.versions ?? []).map((v, i): MockVersionWithDownloads => ({
    ...v,
    date_published: dates[v.version_number] ?? v.date_published,
    downloads: [96_400, 142_800, 168_200, 171_900, 169_300, 120_500, 112_200, 1_320_500][i] ?? 90_000,
  }));
  const extra = [...NEO_EXTRA, ...FORGE_121, ...FORGE_120].map((s) => build('create', 'create', s));
  return [...base, ...extra].sort((a, b) => Date.parse(b.date_published) - Date.parse(a.date_published));
}

const BUZZY: Spec[] = [
  { version: '1.3.0', date: '2026-11-25T10:00:00Z', type: 'release', downloads: 18_400, game: G121, loaders: NEO },
  { version: '1.2.0', date: '2026-09-14T10:00:00Z', type: 'release', downloads: 31_050, game: G121, loaders: NEO },
  { version: '1.0.0', date: '2026-06-02T10:00:00Z', type: 'release', downloads: 44_900, game: G121, loaders: NEO },
  { version: '0.9.2', date: '2025-11-02T10:00:00Z', type: 'release', downloads: 52_300, game: G120, loaders: FORGE },
];

/** Every version Modrinth lists for a mod (what `all=1` returns), newest first. */
export const MOCK_ALL_VERSIONS: Record<string, { project_id: string; versions: MockVersionWithDownloads[] }> = {
  create: { project_id: 'LNytGkhc', versions: createAll() },
  cbbees: {
    project_id: 'cbb_proj1',
    versions: BUZZY.map((s) => build('cbbees', 'cbbees', s)),
  },
};

/** The same list cut to what the server runs (NeoForge on 1.21.1), as the route does without `all=1`. */
export function thisGameVersionOnly(list: readonly MockVersionWithDownloads[]): MockVersionWithDownloads[] {
  return list.filter((v) => v.loaders.includes('neoforge') && v.game_versions.includes('1.21.1'));
}
