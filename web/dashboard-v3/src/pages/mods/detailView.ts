import type { WireModsModrinthText } from '../../api/wire.gen';
import type { Tone } from '../../kit/Tag';
import { parseModrinthText } from './modrinthText';
import type { ExplainerCard } from '../../features/modExplainer';
import { sideFact } from './board';
import { cleanChangelog } from './changelog';
import type { ModMutateVersion, ModsConfigListFile } from './modsTypes';
import type { DepRow } from './dependencyLists';
import type {
  ModCatalogItem,
  ModDetailView,
  ModNestedJar,
  ModTreeEdgeItem,
  ModUpdateCard,
  ModsWorkspace,
  UpdateBand,
} from './view';

/**
 * View-model for the mod detail page. Pure: no React.
 * Every fact is placed once; the status stripe holds only what applies to this mod.
 */

export const BAND_LABEL: Record<UpdateBand, string> = {
  safe: 'Safe',
  caution: 'Caution',
  breaking: 'Would break',
  unknown: "Can't tell",
};

export const BAND_TONE: Record<UpdateBand, Tone> = {
  safe: 'good',
  caution: 'needs',
  breaking: 'serious',
  unknown: 'neutral',
};

const PACK_IDS = new Set(['neoforge', 'minecraft']);

export const QUARANTINE_TITLE = 'Move the jar to watchtower/quarantine/ so the next start skips it. You can restore it.';

export type StripeItem =
  | { kind: 'problem'; tone: Tone; label: string; text: string; reasonTitle?: string }
  | { kind: 'update'; tone: Tone; label: string; versionLine: string; card: ModUpdateCard }
  | { kind: 'world'; tone: Tone; label: string; text: string; reasons: string[] };

const VERDICT_TONE: Record<string, Tone> = {
  fix_this: 'serious',
  tell_author: 'needs',
  nothing_to_do: 'neutral',
};

/** The mod's own card on Mods > Problems, if it has one and it is not marked reviewed. */
export function problemCardFor(workspace: Pick<ModsWorkspace, 'problemsBoard'>, modId: string): ExplainerCard | null {
  const b = workspace.problemsBoard;
  return [...b.needs, ...b.look, ...b.safe].find((c) => c.modId === modId) ?? null;
}

export function buildStripe(mod: ModCatalogItem, detail: ModDetailView, card: ExplainerCard | null): StripeItem[] {
  const out: StripeItem[] = [];
  if (card) {
    out.push({
      kind: 'problem',
      tone: VERDICT_TONE[card.verdict] ?? 'neutral',
      label: card.verdictLabel,
      text: card.reason,
      ...(card.reasonTitle ? { reasonTitle: card.reasonTitle } : {}),
    });
  } else if (mod.hasProblem) {
    out.push({ kind: 'problem', tone: 'needs', label: mod.problemLabel || 'Problem', text: '' });
  }
  const u = detail.about.update;
  if (u) {
    out.push({
      kind: 'update',
      tone: BAND_TONE[u.band],
      label: BAND_LABEL[u.band],
      versionLine: `${u.currentVersion} to ${u.latestCompatible}`,
      card: u,
    });
  }
  if (detail.about.worldRisk) {
    out.push({
      kind: 'world',
      tone: 'needs',
      label: 'World risk',
      text: 'Turning off or removing this mod may affect saved chunks.',
      reasons: detail.about.worldRisk.reasons,
    });
  }
  return out;
}

const SIDE_CHIP: Record<ModCatalogItem['sideBucket'], string> = {
  both: 'Client and server',
  server: 'Server only',
  client: 'Client only',
  unknown: 'Side unknown',
};

export type DetailHeader = {
  /** One muted line: side in words, then the installed version. */
  subline: string;
  chips: { version: string; side: string; state: string };
  updateLabel: string | null;
  toggleLabel: string;
};

export function buildHeader(mod: ModCatalogItem, update?: ModUpdateCard): DetailHeader {
  const ver = mod.version && mod.version !== 'Not reported' ? mod.version : '';
  return {
    subline: [sideFact(mod.sideBucket), ver ? `running ${ver}` : ''].filter(Boolean).join(' · '),
    chips: {
      version: ver ? `Version ${ver}` : 'Version unknown',
      side: SIDE_CHIP[mod.sideBucket],
      state: mod.disabled ? 'Turned off' : 'Turned on',
    },
    updateLabel: update ? `Update to ${update.latestCompatible}` : null,
    toggleLabel: mod.disabled ? 'Turn on' : 'Turn off',
  };
}

export type VersionRowKind = 'running' | 'newer' | 'from' | 'older';

export type VersionRow = {
  /** Modrinth version id, empty when the release is not in the list. */
  id: string;
  version: string;
  kind: VersionRowKind;
  date: string;
  notes: string[];
  canPick: boolean;
  type: 'release' | 'beta' | 'alpha';
  gameVersions: string[];
  loaders: string[];
  downloads: number;
  /** The publish time as Modrinth sent it (ISO), empty when unknown. */
  published: string;
  /** This is the version the server runs. */
  isRunning: boolean;
  /** A later release than the running one (same compare rules as the update check). */
  isNewer: boolean;
  /** Why this version cannot go on this server ("Forge only", "For 1.20.1"). Empty when it fits. */
  notForServer: string;
};

/** What the server runs. A version fits only when it lists both. */
export type ServerTarget = { loader?: string; minecraft?: string };

function shortDate(iso?: string): string {
  if (!iso) return '';
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return '';
  return new Date(ms).toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' });
}

/**
 * A version string cut into its numbers and any suffix ("mc1.21.1-6.0.10" and "6.0.10+mc1.21.1" both give [6,0,10] and no suffix;
 * "6.0.10-fix1" gives [6,0,10] and "fix1"). Empty numbers when it does not start with one.
 */
function parseRelease(v: string): { nums: number[]; suffix: string } {
  let t = v.trim().toLowerCase().replace(/^v(?=\d)/, '');
  t = t.replace(/^mc\d+(?:\.\d+)*[-_+]/, '');
  t = t.replace(GAME_PREFIX, '');
  const m =/^(\d+(?:\.\d+)*)(.*)$/.exec(t);
  if (!m) return { nums: [], suffix: '' };
  const rest = (m[2] ?? '').replace(/\+.*$/, '').replace(/^[-_.]+/, '');
  return { nums: m[1]!.split('.').map(Number), suffix: rest };
}

/** A bare game version in front of the mod version ("1.21.1-6.0.9"). Only real Minecraft lines, so "1.2.0-3" keeps its number. */
const GAME_PREFIX = /^(?:1\.(?:[7-9]|1\d|2[01])(?:\.\d+)?|2[6-9]\.\d+(?:\.\d+)?)[-_+](?=\d)/;
const PRE_RANK: Record<string, number> = { snapshot: 0, dev: 0, alpha: 1, a: 1, beta: 2, b: 2, pre: 3, rc: 4 };

function preRelease(suffix: string): { rank: number; n: number } | null {
  const m = /^(snapshot|dev|alpha|beta|pre|rc|a|b)(?![a-z])[-_.]?(\d*)/.exec(suffix);
  return m ? { rank: PRE_RANK[m[1]!]!, n: m[2] ? Number(m[2]) : 0 } : null;
}

/** Semver-style order of two release strings: positive when a is newer. Null when the numbers or suffixes cannot be ranked. */
function compareRelease(a: string, b: string): number | null {
  const x = parseRelease(a);
  const y = parseRelease(b);
  if (x.nums.length === 0 || y.nums.length === 0) return null;
  const d = compareDotted(x.nums, y.nums);
  if (d !== 0) return d;
  if (x.suffix === y.suffix) return 0;
  const px = preRelease(x.suffix);
  const py = preRelease(y.suffix);
  if (x.suffix === '' && py) return 1;
  if (y.suffix === '' && px) return -1;
  if (px && py) return px.rank - py.rank || px.n - py.n;
  return null;
}

function dottedParts(v: string): number[] {
  return parseRelease(v).nums;
}

/** True when two version strings name the same release: same numbers and suffix, ignoring a leading v, an mcX.Y.Z- prefix and a +build tail. */
export function sameRelease(a: string, b: string): boolean {
  const x = parseRelease(a);
  const y = parseRelease(b);
  if (x.nums.length === 0 || y.nums.length === 0) return a.trim() === b.trim();
  return compareDotted(x.nums, y.nums) === 0 && x.suffix === y.suffix;
}

function compareDotted(a: number[], b: number[]): number {
  for (let i = 0; i < Math.max(a.length, b.length); i += 1) {
    const d = (a[i] ?? 0) - (b[i] ?? 0);
    if (d !== 0) return d;
  }
  return 0;
}

function versionType(t?: string): VersionRow['type'] {
  return t === 'beta' || t === 'alpha' ? t : 'release';
}

function rowOf(v: ModMutateVersion, kind: VersionRowKind, isNewer: boolean, notForServer = ''): VersionRow {
  return {
    id: v.id,
    version: v.version_number,
    kind,
    date: shortDate(v.date_published),
    notes: cleanChangelog(v.changelog ?? '', 2),
    canPick: kind === 'newer' || kind === 'from',
    type: versionType(v.version_type),
    gameVersions: v.game_versions ?? [],
    loaders: v.loaders ?? [],
    downloads: typeof v.downloads === 'number' && Number.isFinite(v.downloads) ? v.downloads : 0,
    published: v.date_published ?? '',
    isRunning: kind === 'running',
    isNewer,
    notForServer,
  };
}

export const CANT_TELL = "Can't tell if it fits this server";

/** Empty when the version lists the server's loader and Minecraft version; otherwise the short reason it cannot be used. */
function misfit(v: ModMutateVersion, server?: ServerTarget): string {
  if (!server) return '';
  if (!server.loader || !server.minecraft) return CANT_TELL;
  const loader = server.loader.toLowerCase();
  if (!(v.loaders ?? []).some((l) => l.toLowerCase() === loader)) {
    return `${platformLabel(v.loaders ?? []) || 'Another loader'} only`;
  }
  if (!(v.game_versions ?? []).includes(server.minecraft)) {
    return `For ${compactGameVersions(v.game_versions ?? []) || 'another game version'}`;
  }
  return '';
}

/** Which of the listed versions are later than the one running. The numbers decide; dates and list order are the fallback. */
function newerVersions(versions: readonly ModMutateVersion[], running: string, runIdx: number): ModMutateVersion[] {
  if (runIdx >= 0) {
    const run = versions[runIdx]!;
    const runMs = Date.parse(run.date_published ?? '');
    return versions.filter((v, i) => {
      if (i === runIdx || sameRelease(v.version_number, run.version_number)) return false;
      const c = compareRelease(v.version_number, run.version_number);
      if (c !== null) return c > 0;
      const ms = Date.parse(v.date_published ?? '');
      if (!Number.isNaN(ms) && !Number.isNaN(runMs)) return ms > runMs;
      return i < runIdx;
    });
  }
  const have = dottedParts(running);
  const sorted = [...versions].sort((a, b) => compareDotted(dottedParts(b.version_number), dottedParts(a.version_number)));
  if (have.length > 0 && sorted.every((v) => dottedParts(v.version_number).length > 0)) {
    const haveSuffix = parseRelease(running).suffix;
    return sorted.filter((v) => {
      const c = compareRelease(v.version_number, running);
      if (c !== null) return c > 0;
      const sfx = parseRelease(v.version_number).suffix;
      return sfx !== '' && sfx !== haveSuffix && Boolean(Date.parse(v.date_published ?? ''));
    });
  }
  return [...versions].sort((a, b) => (Date.parse(b.date_published ?? '') || 0) - (Date.parse(a.date_published ?? '') || 0)).slice(0, 1);
}

/**
 * The Versions table: every listed version, newest first. The running one is marked, later ones are marked newer.
 * Only newer rows and the "updated from" row can be switched to.
 */
export function buildVersionRows(
  versions: readonly ModMutateVersion[],
  running: string,
  updatedFrom?: string,
  server?: ServerTarget,
): VersionRow[] {
  const matches = versions.map((v, i) => (sameRelease(v.version_number, running) ? i : -1)).filter((i) => i >= 0);
  const runIdx = matches.find((i) => versions[i]!.version_number === running) ?? matches[0] ?? -1;
  const newerSet = new Set(newerVersions(versions, running, runIdx));
  const order = versions
    .map((v, i) => ({ v, i, ms: Date.parse(v.date_published ?? '') || 0 }))
    .sort((a, b) => b.ms - a.ms || a.i - b.i);
  const out: VersionRow[] = order.map(({ v, i }) => {
    const isRunning = i === runIdx;
    const bad = isRunning ? '' : misfit(v, server);
    const isNewer = !isRunning && !bad && newerSet.has(v);
    const isFrom = !isRunning && !isNewer && !bad && Boolean(updatedFrom) && updatedFrom !== running && v.version_number === updatedFrom;
    return rowOf(v, isRunning ? 'running' : isNewer ? 'newer' : isFrom ? 'from' : 'older', isNewer, bad);
  });
  if (updatedFrom && updatedFrom !== running && !versions.some((v) => v.version_number === updatedFrom)) {
    out.push({
      id: '', version: updatedFrom, kind: 'from', date: '', notes: [], canPick: false,
      type: 'release', gameVersions: [], loaders: [], downloads: 0, published: '', isRunning: false, isNewer: false, notForServer: '',
    });
  }
  return out;
}

const LOADER_NAME: Record<string, string> = { neoforge: 'NeoForge', forge: 'Forge', fabric: 'Fabric', quilt: 'Quilt' };

/** "neoforge" becomes "NeoForge". Unknown loaders keep their id with a capital. */
export function platformLabel(loaders: readonly string[]): string {
  return loaders.map((l) => LOADER_NAME[l.toLowerCase()] ?? l.charAt(0).toUpperCase() + l.slice(1)).join(' / ');
}

/** Game versions in few words: ["1.21", "1.21.1"] gives "1.21-1.21.1"; separate lines are joined and long lists end in "+N". */
export function compactGameVersions(list: readonly string[]): string {
  const real = list.filter((g) => /^\d+(?:\.\d+)+$/.test(g));
  if (real.length === 0) return list.slice(0, 2).join(', ');
  const key = (g: string) => g.split('.').map(Number);
  const sorted = [...real].sort((a, b) => compareDotted(key(a), key(b)));
  const lines = new Map<string, string[]>();
  for (const g of sorted) {
    const line = g.split('.').slice(0, 2).join('.');
    lines.set(line, [...(lines.get(line) ?? []), g]);
  }
  const parts = [...lines.values()].map((g) => (g.length > 1 ? `${g[0]}-${g[g.length - 1]}` : g[0]!));
  return parts.length > 2 ? `${parts.slice(0, 2).join(', ')} +${parts.length - 2}` : parts.join(', ');
}

/** The Downloads cell of a row: "1.2M", or a dash when Modrinth sent no count. */
export function downloadsText(row: Pick<VersionRow, 'downloads'>): string {
  return row.downloads > 0 ? compactDownloads(row.downloads) : '-';
}

/** 1234 gives "1.2K", 1200000 gives "1.2M". */
export function compactDownloads(n: number): string {
  if (!Number.isFinite(n) || n <= 0) return '0';
  if (n < 1000) return String(Math.round(n));
  const fmt = (x: number, unit: string) => {
    const r = Math.round(x * 10) / 10;
    return `${Number.isInteger(r) && r < 10 ? r.toFixed(1) : String(r)}${unit}`;
  };
  // Round first, then pick the unit, so 999,950 reads 1.0M and never 1000K.
  if (Math.round(n / 100) / 10 < 1000) return fmt(n / 1000, 'K');
  if (Math.round(n / 100_000) / 10 < 1000) return fmt(n / 1_000_000, 'M');
  return fmt(n / 1_000_000_000, 'B');
}

export const VERSION_KIND_LABEL: Record<VersionRowKind, string> = {
  running: 'You run this',
  newer: 'Newer',
  from: 'Updated from',
  older: '',
};

/** The version this mod was last updated from: the newest history entry that carries a previous version. */
export function newestUpdatedFrom(
  history: ReadonlyArray<{ when: string; fromVersion?: string }>,
): string | undefined {
  let best: { ms: number; v: string } | null = null;
  for (const h of history) {
    const v = (h.fromVersion ?? '').trim();
    if (!v || v === 'Not reported') continue;
    const ms = Date.parse(h.when);
    const key = Number.isNaN(ms) ? 0 : ms;
    if (!best || key > best.ms) best = { ms: key, v };
  }
  return best?.v;
}

export type DetailSectionId = 'about' | 'dependencies' | 'history' | 'versions' | 'bundled' | 'configs';

/** Which cards the page shows and in which column. Bundled and Config files only appear when there is something to show. */
export function detailSections(
  detail: Pick<ModDetailView, 'about' | 'matchingConfigs'>,
  opts: { showConfigs?: boolean } = {},
): { left: DetailSectionId[]; right: DetailSectionId[] } {
  const showConfigs = opts.showConfigs ?? detail.matchingConfigs.length > 0;
  return {
    left: ['about', 'dependencies', 'history'],
    right: [
      'versions',
      ...(detail.about.nestedJars.length > 0 ? (['bundled'] as const) : []),
      ...(showConfigs ? (['configs'] as const) : []),
    ],
  };
}

/** The versions page of a Modrinth project link (https://modrinth.com/mod/<slug>). Other links stay as they are. */
export function allReleasesUrl(projectUrl: string): string {
  const m = /^(https:\/\/modrinth\.com\/[a-z]+\/[^/?#]+)(?:\/.*)?$/i.exec(projectUrl.trim());
  return m ? `${m[1]}/versions` : projectUrl;
}

export const CONFIG_CARD_MAX = 3;
export const BUNDLED_CAP = 6;
export const NO_BACKUPS_LINE = "No backups yet. WatchTower makes one before you save.";

export type ConfigCard = {
  total: number;
  /** Up to three file names with their paths. */
  files: Array<{ path: string; name: string }>;
  /** One line under the list, only when no file has a backup. */
  backupLine: string | null;
};

/** The short Config files card on the detail page: a count, three names, one backup line. */
export function buildConfigCard(files: readonly ModsConfigListFile[]): ConfigCard {
  return {
    total: files.length,
    files: files.slice(0, CONFIG_CARD_MAX).map((f) => ({ path: f.path, name: f.path.split('/').pop() || f.path })),
    backupLine: files.length > 0 && !files.some((f) => f.has_backup) ? NO_BACKUPS_LINE : null,
  };
}

/** The Configs tab address for one mod. */
export function configsHref(modId: string): string {
  return `?tab=mods&view=configs&mod=${encodeURIComponent(modId)}`;
}

/**
 * The version of a jar bundled inside another. The jar's own version wins; when it says "?" or nothing, the number in the
 * file name is used ("Registrate-MC1.21-1.3.0+67.jar" gives "1.3.0+67"). Empty when neither has one.
 */
export function bundledVersion(j: { version?: string; nestedPath?: string; nested_path?: string }): string {
  const own = (j.version ?? '').trim();
  if (own && own !== '?' && own !== 'Not reported' && /\d/.test(own)) return own;
  const path = j.nestedPath ?? j.nested_path ?? '';
  const file = (path.split('/').pop() ?? '').replace(/\.jar$/i, '');
  const parts = file.split(/[-_]/);
  for (let i = parts.length - 1; i > 0; i -= 1) {
    const p = parts[i]!;
    if (/^v?\d+(?:\.\d+)+(?:\+[\w.]+)?$/.test(p)) return p.replace(/^v/, '');
  }
  return '';
}

export type BundledRow = { id: string; name: string; version: string; title: string };

/** Rows of the "Bundled inside" card: name and version, the jar path in the title text. */
export function buildBundledRows(jars: ReadonlyArray<ModNestedJar>): BundledRow[] {
  return jars.map((j) => ({
    id: j.id,
    name: j.displayName,
    version: bundledVersion(j),
    title: [j.id, j.nestedPath].filter(Boolean).join(' · '),
  }));
}

export type DepRelationRow = {
  id: string;
  name: string;
  version?: string;
  installed: boolean;
};

function edgeDepType(e: ModTreeEdgeItem): string {
  return (e.type ?? '').trim().toLowerCase();
}

/** Dependency rows for the two lists. The pack's own mods (NeoForge, Minecraft) and incompatible/discouraged entries are left out; bundled jars carry no state word. */
export function depRowsFromEdges(
  edges: ReadonlyArray<ModTreeEdgeItem>,
  opts: { bundledIds?: readonly string[]; side: 'needs' | 'neededBy'; iconUrls?: ReadonlyMap<string, string> },
): DepRow[] {
  const bundled = new Set(opts.bundledIds ?? []);
  return edges
    .filter((e) => {
      if (PACK_IDS.has(e.modId)) return false;
      const t = edgeDepType(e);
      return t !== 'incompatible' && t !== 'discouraged';
    })
    .map((e) => ({
      id: e.modId,
      name: e.displayName,
      ...(e.version ? { version: e.version } : {}),
      required: e.mandatory,
      ...(e.installed && opts.iconUrls?.get(e.modId) ? { iconUrl: opts.iconUrls.get(e.modId) } : {}),
      ...(opts.side === 'needs' && !e.installed && !bundled.has(e.modId) ? { state: 'missing' as const } : {}),
    }));
}

/** Incompatible ("Doesn't work with") or discouraged ("Works badly with") rows. Never emits "Not installed". */
export function relationRowsFromEdges(
  edges: ReadonlyArray<ModTreeEdgeItem>,
  kind: 'incompatible' | 'discouraged',
): DepRelationRow[] {
  return edges
    .filter((e) => !PACK_IDS.has(e.modId) && edgeDepType(e) === kind)
    .map((e) => ({
      id: e.modId,
      name: e.displayName,
      ...(e.version ? { version: e.version } : {}),
      installed: e.installed,
    }))
    .sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }));
}

export const HISTORY_FOOT = 'Old jars are kept in watchtower/mod-backups/. Every change also shows on Activity.';

export type ModTabId = 'overview' | 'changelog' | 'versions' | 'dependencies' | 'configs';

const MOD_TAB_IDS: readonly ModTabId[] = ['overview', 'changelog', 'versions', 'dependencies', 'configs'];

const MOD_TAB_LABEL: Record<ModTabId, string> = {
  overview: 'Overview',
  changelog: 'Changelog',
  versions: 'Versions',
  dependencies: 'Dependencies',
  configs: 'Configs',
};

/** The five tabs of the mod page. Versions, Dependencies and Configs carry a count when there is one. */
export function detailTabs(counts: { versions: number; dependencies: number; configs: number }): Array<{ id: ModTabId; label: string }> {
  const n: Partial<Record<ModTabId, number>> = {
    versions: counts.versions,
    dependencies: counts.dependencies,
    configs: counts.configs,
  };
  return MOD_TAB_IDS.map((id) => ({ id, label: n[id] ? `${MOD_TAB_LABEL[id]} ${n[id]}` : MOD_TAB_LABEL[id] }));
}

/** The open tab from `?mtab=`. Anything unknown is Overview. */
export function modTabFromSearch(search: string): ModTabId {
  const raw = (new URLSearchParams(search).get('mtab') ?? '').toLowerCase();
  return (MOD_TAB_IDS as readonly string[]).includes(raw) ? (raw as ModTabId) : 'overview';
}

/** The address of one tab for the current page: other params stay, a config deep link is dropped, Overview carries no mtab. */
export function modTabHref(search: string, tab: ModTabId): string {
  const p = new URLSearchParams(search);
  p.delete('panel');
  if (tab === 'overview') p.delete('mtab');
  else p.set('mtab', tab);
  return `?${p.toString()}`;
}

/** Notes of every release newer than the running one, newest first, for the Changelog tab. */
/** Every listed version's release notes, newest first, like Modrinth's Changelog tab. The running one is marked. */
export function changelogEntries(
  versions: readonly ModMutateVersion[],
  running: string,
): Array<{ id: string; version: string; date: string; kind: VersionRowKind; type: VersionRow['type']; markdown: string }> {
  return buildVersionRows(versions, running).map((r) => {
    const src = versions.find((x) => x.id === r.id);
    return { id: r.id, version: r.version, date: r.date, kind: r.kind, type: r.type, markdown: (src?.changelog ?? '').trim() };
  });
}

/** What the server's /api/mods/modrinth-text route sends. Local until gen:wire knows the route. */
export type ModrinthTextResponse = WireModsModrinthText;

export type AboutTextState = 'loading' | 'text' | 'fallback' | 'plain';

/**
 * What the Overview About panel shows: a quiet placeholder while the page text loads, the text itself, the short
 * description with a link when the fetch failed, or the plain description when there is no text (lookup off, nothing cached).
 */
export function aboutTextState(q: { isPending: boolean; isError: boolean; body?: string | null }): AboutTextState {
  if (q.isError) return 'fallback';
  if (q.isPending) return 'loading';
  return q.body && parseModrinthText(q.body).length > 0 ? 'text' : 'plain';
}

/** Why a jar matched by mod id cannot be switched from here. Empty for a file match. */
export function idMatchSwitchNote(match?: 'file' | 'id' | 'name'): string {
  if (match === 'name') return "Matched by name and file name. This jar's file is a different build from Modrinth's, so WatchTower won't switch it.";
  return match === 'id' ? "WatchTower can't switch this jar: it was matched by mod id, not by its file." : '';
}
