import type { WireModrinthStatus } from '../../api/wire.gen';
import type { Tone } from '../../kit/Tag';
import { cleanChangelog } from './changelog';
import type { DepRow } from './dependencyLists';
import type { ModUpdatePlan } from './modsTypes';
import type { ModUpdateCard, ModUpdateCheck, UpdateBand, UpdateCheckState } from './view';

/** The band as one word. The four server bands fold into three words. */
export function bandWord(band: UpdateBand): string {
  if (band === 'safe') return 'Safe';
  if (band === 'breaking') return 'Would break';
  return 'Check first';
}

/**
 * One chip per update row. The tone follows the band. The words say why when the server did: "Needs another mod"
 * says more than "Check first". A safe row always reads Safe.
 */
export function riskChip(band: UpdateBand, reasonLabel?: string): { label: string; tone: Tone } {
  const tone: Tone = band === 'safe' ? 'good' : band === 'breaking' ? 'serious' : 'needs';
  const why = reasonLabel?.trim();
  return { label: band !== 'safe' && why ? why : bandWord(band), tone };
}

const CHECK_MARKS: Record<UpdateCheckState, { glyph: string; word: string }> = {
  ok: { glyph: '✓', word: 'Passed' },
  warn: { glyph: '!', word: 'Worth a look' },
  fail: { glyph: '✕', word: 'Failed' },
  unknown: { glyph: '?', word: 'Could not check' },
};

/** The mark and the spoken word for a check state. */
export function checkMark(state: UpdateCheckState): { glyph: string; word: string } {
  return CHECK_MARKS[state] ?? CHECK_MARKS.unknown;
}

/** How many of the three "how sure" bars are lit. Anything the server did not say counts as low. */
export function confidenceBars(confidence: string): 1 | 2 | 3 {
  const c = confidence.trim().toLowerCase();
  if (c === 'high') return 3;
  if (c === 'medium') return 2;
  return 1;
}

export type PictureNode = {
  modId: string;
  name: string;
  /** What the mod must do: install it, update it, or it clashes. On the right: how its range sees the new version. */
  badge: string;
  tone: Tone;
};

export type DependencyPicture = {
  center: { name: string; from: string; to: string };
  left: PictureNode[];
  right: PictureNode[];
  /** Mods cut from a side after the cap, so the picture stays small. */
  hiddenLeft: number;
  hiddenRight: number;
};

const PICTURE_CAP = 5;

/**
 * The small dependency picture: the mod in the middle, what must be installed or updated on the left, mods that
 * rely on it on the right with an in-range or out-of-range badge. Only what the server sent goes in.
 */
type PictureSource = Pick<ModUpdateCard, 'displayName' | 'currentVersion' | 'latestCompatible' | 'blockers' | 'coUpdates' | 'dependents' | 'relatedPair' | 'relatedPairName'>;

function pictureNodes(u: PictureSource): { left: PictureNode[]; right: PictureNode[] } {
  const left: PictureNode[] = [];
  const seen = new Set<string>();
  for (const b of u.blockers) {
    if (b.kind === 'need_co_update' || seen.has(b.modId)) continue;
    seen.add(b.modId);
    left.push({
      modId: b.modId,
      name: b.displayName,
      badge: b.kind === 'conflict' ? 'Clashes' : b.kind === 'need_newer_library' ? 'Too old' : 'Install',
      tone: 'serious',
    });
  }
  for (const c of u.coUpdates) {
    if (c.reason === 'needed_by_new_version' && !seen.has(c.modId)) {
      seen.add(c.modId);
      left.push({ modId: c.modId, name: c.displayName, badge: 'Update together', tone: 'needs' });
    }
  }
  if (u.relatedPair && !seen.has(u.relatedPair)) {
    seen.add(u.relatedPair);
    left.push({ modId: u.relatedPair, name: u.relatedPairName || u.relatedPair, badge: 'Update together', tone: 'needs' });
  }
  const right: PictureNode[] = u.dependents.map((d) => {
    if (d.inRange === 'no') return { modId: d.modId, name: d.displayName, badge: 'Out of range', tone: 'serious' as Tone };
    if (d.inRange === 'unknown') return { modId: d.modId, name: d.displayName, badge: 'Not checked', tone: 'needs' as Tone };
    if (d.inRange === 'yes') {
      return { modId: d.modId, name: d.displayName, badge: d.range ? 'In range' : 'Any version', tone: 'good' as Tone };
    }
    return { modId: d.modId, name: d.displayName, badge: 'Not checked', tone: 'neutral' as Tone };
  });
  return { left, right };
}

export function dependencyPicture(u: PictureSource): DependencyPicture {
  const { left, right } = pictureNodes(u);
  return {
    center: { name: u.displayName, from: u.currentVersion, to: u.latestCompatible },
    left: left.slice(0, PICTURE_CAP),
    right: right.slice(0, PICTURE_CAP),
    hiddenLeft: Math.max(0, left.length - PICTURE_CAP),
    hiddenRight: Math.max(0, right.length - PICTURE_CAP),
  };
}

/** "12 updates: 9 safe, 3 need a look." */
export function updatesSummaryLine(updates: ReadonlyArray<{ band: UpdateBand }>): string {
  const total = updates.length;
  if (total === 0) return 'No updates waiting.';
  const safe = updates.filter((u) => u.band === 'safe').length;
  const look = total - safe;
  const head = `${total} ${total === 1 ? 'update' : 'updates'}`;
  if (look === 0) return `${head}: all safe.`;
  if (safe === 0) return `${head}: ${look === 1 ? '1 needs' : `${look} need`} a look.`;
  return `${head}: ${safe} safe, ${look} ${look === 1 ? 'needs' : 'need'} a look.`;
}

/** Safe first, then the rest; each group by name. */
export function sortUpdatesForList<T extends { band: UpdateBand; displayName: string }>(updates: readonly T[]): T[] {
  return [...updates].sort((a, b) => {
    const sa = a.band === 'safe' ? 0 : 1;
    const sb = b.band === 'safe' ? 0 : 1;
    if (sa !== sb) return sa - sb;
    return a.displayName.localeCompare(b.displayName, undefined, { sensitivity: 'base' });
  });
}

/** True when an update candidate needs one or more companion libraries updated with it. */
export function isUpdateTogetherCard(
  u: Pick<ModUpdateCard, 'band' | 'reason' | 'coUpdates'>,
): boolean {
  if (u.band === 'breaking') return false;
  return u.reason === 'update_together' || u.coUpdates.some((c) => c.reason === 'needed_by_new_version');
}

/** Required library updates in `updates` that a together-update needs in order to apply safely. */
export function requiredLibrariesFor<
  T extends Pick<ModUpdateCard, 'modId' | 'band' | 'versionId' | 'blockers' | 'coUpdates'>,
>(u: T, updates: readonly T[]): T[] {
  const byKey = new Map<string, T>();
  for (const item of updates) {
    byKey.set(item.modId.toLowerCase(), item);
  }
  const libs: T[] = [];
  const seen = new Set<string>();
  for (const c of u.coUpdates) {
    if (c.reason !== 'needed_by_new_version') continue;
    const key = c.modId.toLowerCase();
    if (seen.has(key)) continue;
    const lib = byKey.get(key);
    if (lib) {
      seen.add(key);
      libs.push(lib);
    }
  }
  return libs;
}

/** True when `u` can be updated together cleanly because all of its required libraries have valid updates in the list. */
export function isTogetherPairReady<
  T extends Pick<ModUpdateCard, 'modId' | 'band' | 'versionId' | 'reason' | 'blockers' | 'coUpdates'>,
>(u: T, updates: readonly T[]): boolean {
  if (!isUpdateTogetherCard(u) || !u.versionId || u.blockers.length > 0) return false;
  const needed = u.coUpdates.filter((c) => c.reason === 'needed_by_new_version');
  if (needed.length === 0) return false;
  const byKey = new Map(updates.map((x) => [x.modId.toLowerCase(), x] as const));
  return needed.every((c) => {
    const lib = byKey.get(c.modId.toLowerCase());
    return Boolean(lib && lib.versionId && lib.blockers.length === 0);
  });
}

/** True when `u` is a library required by another mod's update-together rule in `updates`. */
export function isLibraryForTogether<
  T extends Pick<ModUpdateCard, 'modId' | 'coUpdates'>,
>(u: T, updates: readonly T[]): boolean {
  const target = u.modId.toLowerCase();
  return updates.some(
    (other) =>
      other.modId.toLowerCase() !== target &&
      other.coUpdates.some((c) => c.reason === 'needed_by_new_version' && c.modId.toLowerCase() === target),
  );
}

/** True when `u` is marked blocked ("Can't update yet") by the update planner or its blockers. */
export function isUpdateBlocked(
  u: Partial<Pick<ModUpdateCard, 'modId' | 'planStatus' | 'planGroupId'>>,
  updatePlan?: ModUpdatePlan | null,
): boolean {
  if (u.planStatus === 'blocked') return true;
  if (!updatePlan || !u.modId) return false;
  const gid = u.planGroupId || updatePlan.mod_to_group?.[u.modId.toLowerCase()];
  if (!gid) return false;
  return updatePlan.groups.some((g) => g.id === gid && g.status === 'blocked');
}

/** True when `u` belongs to a ready multi-mod co-update group in `updatePlan`. */
function isPlannedTogether(
  u: Partial<Pick<ModUpdateCard, 'modId' | 'planStatus' | 'planGroupId'>>,
  updatePlan?: ModUpdatePlan | null,
): boolean {
  if (!updatePlan || !u.modId) return false;
  const gid = u.planGroupId || updatePlan.mod_to_group?.[u.modId.toLowerCase()];
  if (!gid) return false;
  const g = updatePlan.groups.find((x) => x.id === gid);
  return Boolean(g && g.status === 'ready' && g.steps.length > 1);
}

/** Safe rows start ticked, others start clear. Paired "Update together" rows unlock when picked cleanly; blocked rows never tick. */
export function isUpdateTicked(
  u: { modId: string; band: UpdateBand; versionId: string; reason?: string; planStatus?: 'ready' | 'blocked'; planGroupId?: string; coUpdates?: ModUpdateCard['coUpdates']; blockers?: ModUpdateCard['blockers'] },
  picked: Readonly<Record<string, boolean>>,
  allowNonSafe: boolean,
  updates: readonly ModUpdateCard[] = [],
  updatePlan?: ModUpdatePlan | null,
): boolean {
  if (!u.versionId || isUpdateBlocked(u, updatePlan)) return false;
  const own = picked[u.modId];
  if (u.band === 'safe' && !isPlannedTogether(u, updatePlan)) {
    return own === undefined ? true : own;
  }
  if (allowNonSafe) {
    return own === true;
  }
  if (own === true && isPlannedTogether(u, updatePlan)) {
    return true;
  }
  if (own === true && updates.length > 0) {
    const full = updates.find((x) => x.modId === u.modId);
    if (full && (isTogetherPairReady(full, updates) || isLibraryForTogether(full, updates))) {
      return true;
    }
  }
  return false;
}

/** Computes "Also updates <Lib>: <Mod> needs it" strings for auto-included libraries in a batch. */
export function autoIncludeReasons(
  selectedUpdates: readonly Pick<ModUpdateCard, 'modId' | 'displayName' | 'coUpdates'>[],
): Map<string, string> {
  const selectedByKey = new Map(selectedUpdates.map((u) => [u.modId.toLowerCase(), u] as const));
  const needersByLib = new Map<string, string[]>();
  for (const u of selectedUpdates) {
    for (const c of u.coUpdates) {
      if (c.reason !== 'needed_by_new_version') continue;
      const libKey = c.modId.toLowerCase();
      if (!selectedByKey.has(libKey)) continue;
      const list = needersByLib.get(libKey) ?? [];
      if (!list.includes(u.displayName)) list.push(u.displayName);
      needersByLib.set(libKey, list);
    }
  }
  const reasons = new Map<string, string>();
  for (const [libKey, needers] of needersByLib.entries()) {
    const lib = selectedByKey.get(libKey);
    if (!lib || needers.length === 0) continue;
    reasons.set(
      libKey,
      `Also updates ${lib.displayName}: ${joinNames(needers)} ${verb(needers.length, 'needs', 'need')} it`,
    );
  }
  return reasons;
}

// ---- Modrinth tab ----

export type ModrinthStat = { label: string; value: string };

export type ModrinthTabView = {
  enabled: boolean;
  running: boolean;
  stageText: string;
  progress: { done: number; total: number; pct: number } | null;
  etaText: string | null;
  lastScanIso: string | null;
  error: string | null;
  headline: ModrinthStat[];
  details: ModrinthStat[];
};

function num(v: unknown): number | undefined {
  return typeof v === 'number' && Number.isFinite(v) ? v : undefined;
}

function fmtBytes(n: number): string {
  if (n < 1024 * 1024) return `${Math.max(1, Math.round(n / 1024))} KB`;
  if (n < 1024 * 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(0)} MB`;
  return `${(n / (1024 * 1024 * 1024)).toFixed(1)} GB`;
}

/** Only fields the server sends in modrinth-status.json. */
export function modrinthTabView(status: WireModrinthStatus | undefined): ModrinthTabView {
  const s = status?.stats;
  const done = num(status?.progress?.done);
  const total = num(status?.progress?.total);
  const progress =
    done !== undefined && total !== undefined && total > 0
      ? { done, total, pct: Math.min(100, Math.max(0, Math.round((done / total) * 100))) }
      : null;
  const stageText = status?.running
    ? (progress ? status.stage_label : status.stage_detail || status.stage_label) || 'Checking Modrinth'
    : status?.stage_label || 'Ready';
  const eta = num(status?.eta_seconds);

  const headline: ModrinthStat[] = [];
  const matched = num(s?.matched);
  const unresolved = num(s?.unresolved);
  const outdated = num(s?.outdated);
  if (matched !== undefined) headline.push({ label: 'Found on Modrinth', value: String(matched) });
  if (unresolved !== undefined) headline.push({ label: 'Not found on Modrinth', value: String(unresolved) });
  if (outdated !== undefined) headline.push({ label: 'Out of date', value: String(outdated) });

  const details: ModrinthStat[] = [];
  const considered = num(s?.jars_considered);
  if (considered !== undefined) details.push({ label: 'Jars checked', value: String(considered) });
  const cov = num(s?.coverage_pct);
  if (cov !== undefined) details.push({ label: 'Coverage', value: `${Math.round(cov)}%` });
  const req = num(s?.api_requests);
  if (req !== undefined) details.push({ label: 'Requests made', value: String(req) });
  const hits = num(s?.cache_hits);
  const misses = num(s?.cache_misses);
  if (hits !== undefined) details.push({ label: 'Answered from cache', value: String(hits) });
  if (misses !== undefined) details.push({ label: 'Looked up fresh', value: String(misses) });
  const waits = num(s?.rate_limit_waits);
  if (waits !== undefined && waits > 0) details.push({ label: 'Rate limit waits', value: String(waits) });
  const bytes = num(s?.bytes_hashed);
  if (bytes !== undefined && bytes > 0) details.push({ label: 'Data hashed', value: fmtBytes(bytes) });
  if (s?.minecraft_version) details.push({ label: 'Minecraft version', value: s.minecraft_version });
  if (s?.truncated) details.push({ label: 'Jar limit', value: 'Some jars were skipped' });

  return {
    enabled: status?.enabled !== false,
    running: Boolean(status?.running),
    stageText,
    progress,
    etaText: status?.running && eta !== undefined ? `About ${eta}s left` : null,
    lastScanIso: status?.last_run?.finished_at ?? null,
    error: status?.error || status?.last_run?.error || null,
    headline,
    details,
  };
}

/** Mod names the scan did not match, sorted. */
export function notFoundNames(mods: ReadonlyArray<{ displayName: string; isOnModrinth: boolean }>): string[] {
  return mods
    .filter((m) => !m.isOnModrinth)
    .map((m) => m.displayName)
    .sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
}

// ---- batch bar ----

/** "3 of 12 picked". */
export function pickedLine(picked: number, total: number): string {
  return `${picked} of ${total} picked`;
}

/** Ticks every safe row plus ready "Update together" groups cleanly. Skips blocked ("Can't update yet") groups completely. */
export function pickAllSafe(
  updates: ReadonlyArray<
    Pick<ModUpdateCard, 'modId' | 'band' | 'versionId'> &
      Partial<Pick<ModUpdateCard, 'reason' | 'coUpdates' | 'blockers' | 'planStatus' | 'planGroupId'>>
  >,
  updatePlan?: ModUpdatePlan | null,
): Record<string, boolean> {
  const out: Record<string, boolean> = {};
  for (const u of updates) {
    if (isUpdateBlocked(u, updatePlan)) {
      out[u.modId] = false;
      continue;
    }
    out[u.modId] = u.band === 'safe' && Boolean(u.versionId) && !isPlannedTogether(u, updatePlan);
  }

  if (updatePlan) {
    const byKey = new Map(updates.map((u) => [u.modId.toLowerCase(), u] as const));
    for (const g of updatePlan.groups) {
      if (g.status !== 'ready' || g.steps.length <= 1) continue;
      const members = g.steps.map((s) => byKey.get(s.mod_id.toLowerCase()));
      const allPresentAndReady = members.every((m) => m && Boolean(m.versionId) && !isUpdateBlocked(m, updatePlan));
      if (!allPresentAndReady) {
        for (const m of members) {
          if (m) out[m.modId] = false;
        }
        continue;
      }
      for (const m of members) {
        if (m) out[m.modId] = true;
      }
    }
  }

  const normalized = updates.map((u) => ({
    ...u,
    blockers: u.blockers ?? [],
    coUpdates: u.coUpdates ?? [],
  }));
  for (const u of normalized) {
    if (isUpdateBlocked(u, updatePlan) || !isTogetherPairReady(u, normalized)) continue;
    const libs = requiredLibrariesFor(u, normalized);
    if (libs.some((l) => isUpdateBlocked(l, updatePlan))) continue;
    out[u.modId] = true;
    for (const lib of libs) {
      if (lib.versionId && lib.blockers.length === 0) {
        out[lib.modId] = true;
      }
    }
  }
  return out;
}

/** Clears every row, safe ones included. */
export function clearPicks(updates: ReadonlyArray<{ modId: string }>): Record<string, boolean> {
  const out: Record<string, boolean> = {};
  for (const u of updates) out[u.modId] = false;
  return out;
}

// ---- update row body (one verdict, one reason) ----

/** Update rows and the detail-page stripe share the two dependency lists. Install-first mods on the left, mods that rely on it on the right. */
export function updateDependencyRows(u: PictureSource & Pick<ModUpdateCard, 'dependents'>): { needs: DepRow[]; neededBy: DepRow[] } {
  const { left, right } = pictureNodes(u);
  const mandatory = new Map(u.dependents.map((d) => [d.modId, d.mandatory]));
  return {
    needs: left.map((n) => ({ id: n.modId, name: n.name, required: true, badge: { label: n.badge, tone: n.tone } })),
    neededBy: right.map((n) => {
      const d = u.dependents.find((x) => x.modId === n.modId);
      const state: DepRow['state'] = d?.inRange === 'no' ? 'out_of_range' : d?.inRange === 'yes' ? 'ok' : 'not_checked';
      return { id: n.modId, name: n.name, required: mandatory.get(n.modId) !== false, state };
    }),
  };
}

export type UpdateRowBody = {
  /** The one sentence that says what the update means. */
  verdict: string;
  sure: { word: string; bars: 1 | 2 | 3; why: string };
  checks: ModUpdateCheck[];
  checksFolded: boolean;
  checksLabel: string;
  notes: string[];
  needs: DepRow[];
  neededBy: DepRow[];
};

const SURE_WORD = ['', 'Low', 'Medium', 'High'] as const;

/** What an opened Updates row shows, in order: lists, how sure, folded checks, release notes. */
export function updateRowBody(u: ModUpdateCard): UpdateRowBody {
  const bars = confidenceBars(u.confidence);
  const deps = updateDependencyRows(u);
  return {
    verdict: u.impactSummary,
    sure: { word: SURE_WORD[bars], bars, why: u.confidenceWhy ?? '' },
    checks: u.checks,
    checksFolded: u.checks.length > 0,
    checksLabel: `Show the ${u.checks.length} ${u.checks.length === 1 ? 'check' : 'checks'}`,
    notes: cleanChangelog(u.changelog ?? ''),
    needs: deps.needs,
    neededBy: deps.neededBy,
  };
}

// ---- update list: groups and the one hint ----

/** An http(s) address, or null. Shared by the Updates rows and the Problems cards. */
export function safeExternalUrl(raw: unknown): string | null {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  if (!trimmed) return null;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === 'https:' || parsed.protocol === 'http:' ? parsed.toString() : null;
  } catch {
    return null;
  }
}

export type UpdateGroupId = 'safe' | 'together' | 'blocked' | 'look' | 'unchecked';

const UPDATE_GROUP_TITLE: Record<UpdateGroupId, string> = {
  safe: 'Safe',
  together: 'Update together',
  blocked: "Can't update yet",
  look: 'Needs a look',
  unchecked: "Can't check yet",
};

const GROUP_ORDER: UpdateGroupId[] = ['safe', 'together', 'blocked', 'look', 'unchecked'];

/** Safe stays Safe; blocked ("Can't update yet") goes to blocked; co-updates go under Update together. */
export function updateGroupOf<
  T extends Partial<Pick<ModUpdateCard, 'modId' | 'band' | 'reason' | 'coUpdates' | 'planStatus' | 'planGroupId'>>,
>(band: UpdateBand, u?: T, updates?: readonly T[], updatePlan?: ModUpdatePlan | null): UpdateGroupId {
  if (u && isUpdateBlocked(u, updatePlan)) {
    return 'blocked';
  }
  if (u && isPlannedTogether(u, updatePlan)) {
    return 'together';
  }
  if (
    u &&
    band !== 'breaking' &&
    (u.reason === 'update_together' || (u.coUpdates?.some((c) => c.reason === 'needed_by_new_version') ?? false))
  ) {
    return 'together';
  }
  if (
    u &&
    u.modId &&
    band !== 'breaking' &&
    updates &&
    isLibraryForTogether(
      { modId: u.modId, coUpdates: u.coUpdates ?? [] },
      updates.map((x) => ({ modId: x.modId ?? '', coUpdates: x.coUpdates ?? [] })),
    )
  ) {
    return 'together';
  }
  if (band === 'safe') return 'safe';
  if (band === 'unknown') return 'unchecked';
  return 'look';
}

export type UpdateGroup<T> = { id: UpdateGroupId; title: string; rows: T[] };

/** Safe, Update together, Can't update yet, Needs a look, Can't check yet, each by name. Empty groups are left out. */
export function groupUpdates<
  T extends { band: UpdateBand; displayName: string } & Partial<Pick<ModUpdateCard, 'modId' | 'reason' | 'coUpdates' | 'planStatus' | 'planGroupId'>>,
>(updates: readonly T[], updatePlan?: ModUpdatePlan | null): UpdateGroup<T>[] {
  const byName = (a: T, b: T) => a.displayName.localeCompare(b.displayName, undefined, { sensitivity: 'base' });
  return GROUP_ORDER.map((id) => ({
    id,
    title: UPDATE_GROUP_TITLE[id],
    rows: updates.filter((u) => updateGroupOf(u.band, u, updates, updatePlan) === id).sort(byName),
  })).filter((g) => g.rows.length > 0);
}

export type UpdateDisplayEntry =
  | { kind: 'single'; id: string; card: ModUpdateCard; blockedReason?: string }
  | {
      kind: 'group';
      id: string;
      title: string;
      members: ModUpdateCard[];
      whyByModId: Map<string, string>;
    };

export type UpdateDisplaySection = {
  id: UpdateGroupId;
  title: string;
  count: number;
  entries: UpdateDisplayEntry[];
};

/**
 * Display view for the Updates tab: collapses ready multi-mod groups from `updatePlan`
 * (or connected co-update rows) into single "A + B + Lib: update together" rows, and surfaces
 * "Can't update yet" rows with plain conflict reasons.
 */
export function buildGroupedUpdateDisplay(
  updates: readonly ModUpdateCard[],
  updatePlan?: ModUpdatePlan | null,
): UpdateDisplaySection[] {
  const groups = groupUpdates(updates, updatePlan);
  const byKey = new Map(updates.map((u) => [u.modId.toLowerCase(), u] as const));

  return groups.map((g) => {
    if (g.id === 'blocked') {
      return {
        id: g.id,
        title: g.title,
        count: g.rows.length,
        entries: g.rows.map((u) => {
          const pg = updatePlan?.groups.find(
            (x) => x.id === (u.planGroupId || updatePlan.mod_to_group?.[u.modId.toLowerCase()]),
          );
          const blockedReason = u.planReason || pg?.reason || u.impactSummary;
          return { kind: 'single' as const, id: u.modId, card: u, blockedReason };
        }),
      };
    }

    if (g.id !== 'together') {
      return {
        id: g.id,
        title: g.title,
        count: g.rows.length,
        entries: g.rows.map((card) => ({ kind: 'single' as const, id: card.modId, card })),
      };
    }

    const entries: UpdateDisplayEntry[] = [];
    const consumed = new Set<string>();

    if (updatePlan) {
      for (const pg of updatePlan.groups) {
        if (pg.status !== 'ready' || pg.steps.length <= 1) continue;
        const members: ModUpdateCard[] = [];
        const whyByModId = new Map<string, string>();
        for (const st of pg.steps) {
          const card = byKey.get(st.mod_id.toLowerCase());
          if (card && g.rows.some((r) => r.modId === card.modId) && !consumed.has(card.modId)) {
            members.push(card);
            if (st.why) whyByModId.set(card.modId.toLowerCase(), st.why);
          }
        }
        if (members.length >= 2) {
          for (const m of members) consumed.add(m.modId);
          entries.push({
            kind: 'group',
            id: pg.id,
            title: pg.label?.trim() || `${members.map((m) => m.displayName).join(' + ')}: update together`,
            members,
            whyByModId,
          });
        }
      }
    }

    for (const card of g.rows) {
      if (consumed.has(card.modId)) continue;
      entries.push({ kind: 'single', id: card.modId, card });
    }

    return {
      id: g.id,
      title: g.title,
      count: entries.length,
      entries,
    };
  });
}

export const ALLOW_NON_SAFE_LABEL = 'Also let me pick updates not marked Safe';

/** The one hint above the list, shown only while rows not marked Safe cannot be ticked. */
export function lockedHint(
  updates: ReadonlyArray<{ band: UpdateBand } & Partial<Pick<ModUpdateCard, 'modId' | 'versionId' | 'reason' | 'coUpdates' | 'blockers'>>>,
  allowNonSafe: boolean,
): string | null {
  if (allowNonSafe) return null;
  const normalized = updates.map((u) => ({
    modId: u.modId ?? '',
    band: u.band,
    versionId: u.versionId ?? '',
    reason: u.reason,
    coUpdates: u.coUpdates ?? [],
    blockers: u.blockers ?? [],
  }));
  const locked = normalized.filter(
    (u) =>
      u.band !== 'safe' &&
      !isTogetherPairReady(u, normalized) &&
      !(isLibraryForTogether(u, normalized) && Boolean(u.versionId)),
  ).length;
  if (locked === 0) return null;
  const rows = locked === 1 ? '1 update is not marked Safe and stays unticked' : `${locked} updates are not marked Safe and stay unticked`;
  return `${rows}. Tick "${ALLOW_NON_SAFE_LABEL}" to include ${locked === 1 ? 'it' : 'them'}.`;
}

// ---- opened row: callouts, release notes, facts panel ----

export type CheckLine = { id: string; state: UpdateCheckState; text: string };

/**
 * Every check as one line. `text` is the short label, or the detail when the server sent no label. A row saved before
 * beta.3 has no checks, so its blockers and paired updates stand in.
 */
export function checkLines(u: Pick<ModUpdateCard, 'checks' | 'inconclusive' | 'blockers' | 'coUpdates'>): CheckLine[] {
  const lines: CheckLine[] = u.checks.map((c) => ({ id: c.id, state: c.state, text: c.label.trim() || c.detail }));
  for (const i of u.inconclusive) lines.push({ id: `inc-${i.modId}`, state: 'unknown', text: `${i.displayName}: ${i.why}.` });
  if (u.checks.length === 0) {
    u.blockers.forEach((b, n) => lines.push({ id: `blk-${b.modId}-${n}`, state: 'fail', text: b.displayName }));
    u.coUpdates.forEach((c, n) => lines.push({ id: `co-${c.modId}-${n}`, state: 'warn', text: c.displayName }));
  }
  return lines;
}

function joinNames(names: readonly string[]): string {
  if (names.length <= 1) return names[0] ?? '';
  return `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;
}

/** "relies" / "rely", "works" / "work", "isn't" / "aren't": picks the verb form for one name or several. */
const verb = (count: number, one: string, many: string) => (count === 1 ? one : many);

export type CalloutTone = 'needs' | 'serious';
export type UpdateCallout = {
  id: string;
  tone: CalloutTone;
  mark: '!' | '×';
  title: string;
  text: string;
  /** Mods to install first, shown as links inside the block. */
  install?: Array<{ modId: string; name: string; projectId?: string }>;
};

const MISSING_KINDS = new Set(['need_install', 'missing', 'missing_dependency']);
const CALLOUT_ORDER: Record<UpdateCheckState, number> = { fail: 0, warn: 1, unknown: 2, ok: 3 };

/**
 * One block per check that is not a plain pass, worst first. Where the row carries the facts (who relies on it, what is
 * missing) the sentence is built from them; otherwise the server's own detail is the sentence.
 */
export function updateCallouts(u: ModUpdateCard): UpdateCallout[] {
  const missing = u.blockers
    .filter((b) => MISSING_KINDS.has(b.kind))
    .map((b) => ({ modId: b.modId, name: b.displayName, ...(b.projectId ? { projectId: b.projectId } : {}) }));
  const missingNames = missing.map((m) => m.name);
  const missingCallout = (id: string): UpdateCallout => ({
    id,
    tone: 'serious',
    mark: '×',
    title: `Install ${joinNames(missingNames)} first`,
    text: `${u.displayName} ${u.latestCompatible} needs ${joinNames(missingNames)}, which ${verb(missing.length, "isn't", "aren't")} installed.`,
    install: missing,
  });
  const depNames = (fit?: 'yes' | 'no' | 'unknown') => u.dependents.filter((d) => !fit || d.inRange === fit).map((d) => d.displayName);

  const out: Array<UpdateCallout & { state: UpdateCheckState }> = [];
  let missingShown = false;
  for (const c of u.checks) {
    if (c.state === 'ok') continue;
    const tone: CalloutTone = c.state === 'fail' ? 'serious' : 'needs';
    const mark = c.state === 'fail' ? '×' : '!';
    const detail = c.detail.trim() || c.label;
    let block: UpdateCallout | null = null;
    if (c.id === 'deps_installed' && c.state === 'fail' && missing.length > 0) {
      block = missingCallout(c.id);
      missingShown = true;
    } else if (c.id === 'versions_in_range' && c.state === 'fail' && depNames('no').length > 0) {
      const n = depNames('no');
      block = { id: c.id, tone, mark, title: `${joinNames(n)} won't accept it`, text: `${joinNames(n)} ${verb(n.length, "doesn't", "don't")} accept ${u.latestCompatible}. Update ${verb(n.length, 'it', 'them')} first, or leave this one as it is.` };
    } else if (c.id === 'versions_in_range' && c.state === 'unknown' && depNames('unknown').length > 0) {
      const n = depNames('unknown');
      block = { id: c.id, tone, mark, title: 'Test after updating', text: `Couldn't tell which versions ${joinNames(n)} ${verb(n.length, 'accepts', 'accept')}, so restart and check ${verb(n.length, 'it', 'they')} still ${verb(n.length, 'works', 'work')}.` };
    } else if (c.id === 'dependents' && u.dependents.length > 0) {
      const n = depNames();
      const allFit = u.dependents.every((d) => d.inRange === 'yes');
      const coKeys = new Set(u.coUpdates.map((co) => co.modId.toLowerCase()));
      const allInGroup =
        u.reason === 'update_together' &&
        u.coUpdates.length > 0 &&
        u.dependents.every((d) => coKeys.has(d.modId.toLowerCase()));
      block = {
        id: c.id,
        tone,
        mark,
        title: 'Test after updating',
        text: allInGroup
          ? `${joinNames(n)} ${verb(n.length, 'relies', 'rely')} on this mod. ${verb(n.length, 'It updates', 'They update')} together with this one here, so restart and check everything still works after the update.`
          : allFit
            ? `${joinNames(n)} ${verb(n.length, 'relies', 'rely')} on this mod. ${verb(n.length, 'Its', 'Their')} version range allows ${u.latestCompatible}, so restart and check ${joinNames(n)} still ${verb(n.length, 'works', 'work')}.`
            : `${joinNames(n)} ${verb(n.length, 'relies', 'rely')} on this mod. Restart and check ${verb(n.length, 'it', 'they')} still ${verb(n.length, 'works', 'work')} after the update.`,
      };
    } else {
      block = { id: c.id, tone, mark, title: c.label.trim() || 'Look at this first', text: detail };
    }
    out.push({ ...block, state: c.state });
  }
  if (missing.length > 0 && !missingShown) out.push({ ...missingCallout('missing'), state: 'fail' });
  for (const i of u.inconclusive) {
    out.push({ id: `inc-${i.modId}`, tone: 'needs', mark: '!', title: `Couldn't check ${i.displayName}`, text: `${i.why.charAt(0).toUpperCase()}${i.why.slice(1)}.`, state: 'unknown' });
  }
  if (u.checks.length === 0) {
    u.blockers
      .filter((b) => !MISSING_KINDS.has(b.kind))
      .forEach((b, n) => out.push({ id: `blk-${b.modId}-${n}`, tone: 'serious', mark: '×', title: b.displayName, text: b.detail || 'Blocks this update.', state: 'fail' }));
    u.coUpdates.forEach((c, n) =>
      out.push({ id: `co-${c.modId}-${n}`, tone: 'needs', mark: '!', title: `Update ${c.displayName} too`, text: c.detail || `Update ${c.displayName} at the same time.`, state: 'warn' }),
    );
  }
  return out
    .map((c, n) => ({ c, n }))
    .sort((a, b) => CALLOUT_ORDER[a.c.state] - CALLOUT_ORDER[b.c.state] || a.n - b.n)
    .map(({ c: { state: _state, ...rest } }) => rest);
}

export type FactTone = 'good' | 'needs' | 'serious';
export type FactRow = {
  key: 'confidence' | 'checks' | 'needs' | 'bundled' | 'relied' | 'tick';
  label: string;
  value: string;
  tone?: FactTone;
  /** A second part shown after a dot, in its own tone ("1 to look at"). */
  extra?: { text: string; tone: FactTone };
};

export type OpenRowView = {
  /** The plain verdict, only when nothing needs a look. */
  lead: { text: string; tone: 'body' | 'serious' } | null;
  bundledNote?: string;
  callouts: UpdateCallout[];
  /** Checks that passed, for the list the panel opens. The flagged ones are already in the callouts. */
  passed: CheckLine[];
  flagged: number;
  facts: FactRow[];
  /** Every mod that relies on it, with how its range sees the new version. Opened from the panel past two names. */
  reliedBy: Array<{ modId: string; name: string; fit: string }>;
};

const CONFIDENCE_WORD = ['', 'Low', 'Medium', 'High'] as const;

/** Everything the opened row says, each thing once. */
export function openRowView(u: ModUpdateCard): OpenRowView {
  const callouts = updateCallouts(u);
  const lines = checkLines(u);
  const passed = lines.filter((c) => c.state === 'ok');
  const flagged = lines.length - passed.length;
  const lead = callouts.length > 0 ? null : { text: u.impactSummary, tone: u.band === 'breaking' ? ('serious' as const) : ('body' as const) };
  const bars = confidenceBars(u.confidence);

  const deps = updateDependencyRows(u);
  const needWord: Record<string, string> = {
    Install: 'not installed',
    Clashes: 'clashes',
    'Too old': 'newer version needed',
    'Update together': 'update together',
  };
  const needs = deps.needs.map((d) => (d.badge && needWord[d.badge.label] ? `${d.name} (${needWord[d.badge.label]})` : d.name));
  const anyMissing = deps.needs.some((d) => d.badge?.label === 'Install');
  const fitWord = (state: DepRow['state']) => (state === 'out_of_range' ? "doesn't fit" : state === 'ok' ? 'fits' : 'not checked');
  const reliedBy = deps.neededBy.map((d) => ({ modId: d.id, name: d.name, fit: fitWord(d.state) }));
  const misfit = reliedBy.some((r) => r.fit === "doesn't fit");
  const worst: FactTone = lines.some((c) => c.state === 'fail') ? 'serious' : 'needs';

  const checksRow: FactRow =
    lines.length === 0
      ? { key: 'checks', label: 'Checks', value: 'None ran' }
      : flagged === 0
        ? { key: 'checks', label: 'Checks', value: `${passed.length} of ${lines.length} passed`, tone: 'good' }
        : { key: 'checks', label: 'Checks', value: `${passed.length} passed`, extra: { text: `${flagged} to look at`, tone: worst } };

  const bundled = (u.bundledDeps ?? []).map((b) => b.trim()).filter(Boolean);
  const bundledNote =
    bundled.length > 0
      ? `Comes with ${joinNames(bundled)} bundled inside this update jar, so nothing extra needs installing.`
      : undefined;

  const facts: FactRow[] = [
    { key: 'confidence', label: 'Confidence', value: CONFIDENCE_WORD[bars], ...(bars === 1 ? { tone: 'needs' as const } : {}) },
    checksRow,
    { key: 'needs', label: 'Needs', value: needs.length > 0 ? needs.join(', ') : 'Nothing new', ...(anyMissing ? { tone: 'serious' as const } : {}) },
    ...(bundled.length > 0 ? [{ key: 'bundled' as const, label: 'Included in jar', value: bundled.join(', '), tone: 'good' as const }] : []),
    {
      key: 'relied',
      label: 'Relied on by',
      value: reliedBy.length === 0 ? 'No mods' : reliedBy.length <= 2 ? joinNames(reliedBy.map((r) => r.name)) : `${reliedBy.length} mods`,
      ...(misfit ? { tone: 'serious' as const } : {}),
    },
  ];
  if (!u.versionId) facts.push({ key: 'tick', label: "Can't tick", value: 'Modrinth gave no file', tone: 'needs' });
  return { lead, ...(bundledNote ? { bundledNote } : {}), callouts, passed, flagged, facts, reliedBy };
}

/** The first few release-note lines, and how many more sit behind "Show all". */
export function notesPreview(lines: readonly string[], max = 4): { shown: string[]; more: number } {
  return { shown: lines.slice(0, max), more: Math.max(0, lines.length - max) };
}
