import { ApiError } from '../../api/client';
import type {
  WireModrinthStatus,
  WireModsMutateBackups,
  WireOpsCache,
} from '../../api/wire.gen';
import { hrefFor, type ModsFilterId, type ModsSortId } from '../../app/pages';
import type { AuthSession } from '../../auth/types';
import { errorText } from '../../kit/format';
import type {
  ModForensicsConfigHealth,
  ModMutateStatus,
  ModMutateVersion,
  ModTreeNode,
  ModTreeResponse,
  ModUpdatePlan,
  ModUpdatePlanGroup,
  ModUpdatePlanStep,
  ModWorldRisk,
  ModsConfigListFile,
} from './modsTypes';
import { packLineBoard, sideFact } from './board';
import { buildProblemsBoard, type ProblemsBoard } from './problemsView';
import { filterConfigPathsForMod } from './tomlForm';
import { newestUpdatedFrom } from './detailView';

export const VIEW_ONLY_TITLE = 'Your account can view WatchTower but not change it.';
export const NO_RIGHT_TITLE = 'The owner has not given this account that right.';

export type ModCapabilities = {
  canWrite: boolean;
  canMutate: boolean;
  canDisable: boolean;
  canConfig: boolean;
  mutateBlockedTitle?: string;
  disableBlockedTitle?: string;
  configBlockedTitle?: string;
  writeBlockedTitle?: string;
};

type Role = 'owner' | 'admin' | 'viewer' | 'unknown';

function resolveRole(session?: AuthSession): Role {
  const raw = typeof session?.role === 'string' ? session.role.trim().toLowerCase() : '';
  if (raw === 'owner' || raw === 'admin' || raw === 'viewer') return raw;
  return 'unknown';
}

function hasCapability(
  session: AuthSession | undefined,
  role: Role,
  cap: string,
  flag: boolean | undefined,
): boolean {
  if (!session || !session.authenticated || role === 'unknown' || role === 'viewer') return false;
  if (role === 'owner') return true;
  if (typeof flag === 'boolean') return flag;
  return (
    Array.isArray(session.capabilities) &&
    session.capabilities.some((c) => typeof c === 'string' && c.trim() === cap)
  );
}

/** Resolve granular mod management capabilities and blocked tooltips from the session. */
export function modCapabilities(session?: AuthSession): ModCapabilities {
  if (!session || !session.authenticated) {
    return {
      canWrite: false,
      canMutate: false,
      canDisable: false,
      canConfig: false,
      mutateBlockedTitle: VIEW_ONLY_TITLE,
      disableBlockedTitle: VIEW_ONLY_TITLE,
      configBlockedTitle: VIEW_ONLY_TITLE,
      writeBlockedTitle: VIEW_ONLY_TITLE,
    };
  }
  const role = resolveRole(session);
  const canWrite = role === 'owner' || role === 'admin';
  const canMutate = hasCapability(session, role, 'mods.mutate', session.can_mutate_mods);
  const canDisable = hasCapability(session, role, 'mods.disable', session.can_disable_mods);
  const canConfig = hasCapability(session, role, 'mods.config', session.can_edit_configs);

  const blocked = (allowed: boolean): string | undefined => {
    if (allowed) return undefined;
    return canWrite ? NO_RIGHT_TITLE : VIEW_ONLY_TITLE;
  };

  return {
    canWrite,
    canMutate,
    canDisable,
    canConfig,
    mutateBlockedTitle: blocked(canMutate),
    disableBlockedTitle: blocked(canDisable),
    configBlockedTitle: blocked(canConfig),
    writeBlockedTitle: canWrite ? undefined : VIEW_ONLY_TITLE,
  };
}

/** Quarantine undo requires both `mods.mutate` and `mods.disable`; other undos need `mods.mutate`. */
export function undoAllowed(caps: ModCapabilities, backupKind?: string): boolean {
  if (backupKind === 'quarantine') return caps.canMutate && caps.canDisable;
  return caps.canMutate;
}

export type UpdateBand = 'safe' | 'caution' | 'breaking' | 'unknown';
export type SideBucket = 'server' | 'client' | 'both' | 'unknown';

export type ModSideSummary = {
  role: string;
  title: string;
  reason: string;
  advice: string;
  confidence?: string;
  signals: string[];
  /** On the keep-on-the-server list (Create, its add-ons, server-required ids). A flag, not a side. */
  keepOnServer?: true;
};

export type ModNestedJar = {
  id: string;
  displayName: string;
  version?: string;
  nestedPath?: string;
};

export type ModDependencyRef = {
  modId: string;
  type: string;
  mandatory: boolean;
  versionRange?: string;
};

export type ModLinkEntry = {
  label: string;
  href: string;
};

export type ModCatalogItem = {
  id: string;
  displayName: string;
  version: string;
  jarFile: string;
  jarRaw?: string;
  disabled: boolean;
  sideScore?: string;
  sideBucket: SideBucket;
  sideLabel: string;
  sideSummary: ModSideSummary;
  isOnModrinth: boolean;
  hasUpdate: boolean;
  latestVersion?: string;
  updateLabel?: string;
  updateBand?: UpdateBand;
  hasProblem: boolean;
  problemCount: number;
  problemLabel?: string;
  description?: string;
  modrinthProjectId?: string;
  /** 'id': matched by mod id, not by this jar file. Not in the wire contract until gen:wire runs. */
  modrinthMatch?: 'file' | 'id' | 'name';
  modrinthSlug?: string;
  modrinthUrl?: string;
  modrinthIconUrl?: string;
  modrinthCategories: string[];
  modType?: string;
  loaderHint?: string;
  isMcreator: boolean;
  nestedJars: ModNestedJar[];
  /** Name of the mod whose jar carries this one, when it is bundled and also listed on its own. */
  bundledInside?: string;
  worldRisk?: { high: boolean; level: string; reasons: string[] };
  dependencies: ModDependencyRef[];
  dependentsCount: number;
  links: ModLinkEntry[];
};

export type ModUpdateBlocker = {
  modId: string;
  displayName: string;
  kind: string;
  detail: string;
  projectId?: string;
  versionId?: string;
  requiredRange?: string;
  installedVersion?: string;
};

export type ModUpdateCoUpdate = {
  modId: string;
  displayName: string;
  current?: string;
  suggested?: string;
  detail: string;
  reason?: string;
  requiredRange?: string;
  currentVersion?: string;
  targetVersion?: string;
  targetVersionId?: string;
  projectId?: string;
  why?: string;
};

export type ModUpdateDependent = {
  modId: string;
  displayName: string;
  mandatory: boolean;
  /** The version range this mod declares on the one being updated, when it declares one. */
  range?: string;
  /** Whether the new version fits that range. Absent on rows saved by older versions. */
  inRange?: 'yes' | 'no' | 'unknown';
};

export type UpdateReason = 'needs_mod' | 'update_together' | 'others_rely' | 'could_not_check' | 'clear';
export type UpdateCheckState = 'ok' | 'warn' | 'fail' | 'unknown';

export type ModUpdateCheck = {
  id: string;
  label: string;
  state: UpdateCheckState;
  detail: string;
};

export type ModUpdateInconclusive = {
  modId: string;
  displayName: string;
  why: string;
};

export type ModUpdateCard = {
  modId: string;
  displayName: string;
  currentVersion: string;
  latestCompatible: string;
  jarFile?: string;
  band: UpdateBand;
  impactVerdict: string;
  impactSummary: string;
  confidence: string;
  label?: string;
  changelog?: string;
  modrinthUrl?: string;
  modrinthIconUrl?: string;
  versionId: string;
  impactFingerprint: string;
  blockers: ModUpdateBlocker[];
  coUpdates: ModUpdateCoUpdate[];
  dependents: ModUpdateDependent[];
  bundledDeps?: string[];
  /** Why the row has its band, from the server. Absent on rows saved by older versions. */
  reason?: UpdateReason;
  reasonLabel?: string;
  dependencyState?: string;
  checks: ModUpdateCheck[];
  inconclusive: ModUpdateInconclusive[];
  confidenceWhy?: string;
  relatedPair?: string;
  relatedPairName?: string;
  planGroupId?: string;
  planStatus?: 'ready' | 'blocked';
  planReason?: string;
};

export type UpdateBriefing = {
  lead: string;
  sections: Record<UpdateBand, string>;
  badges: Record<UpdateBand, string>;
  footer?: {
    counts: Record<UpdateBand, string>;
    swapNone: string;
    swapOne: string;
    swapMany: string;
  };
};

export type ModProblemItem = {
  id: string;
  source: 'recommendation' | 'issue' | 'connector' | 'config_health';
  modId?: string;
  modName?: string;
  category: string;
  severity: 'critical' | 'warning' | 'info';
  title: string;
  detail: string;
  fixSteps: string[];
  docUrl?: string;
  techHintId?: string;
  hints: string[];
  /** Set when the server's explainer already worded this row; it then shows as a reason, not a note. */
  reasonKind?: string;
};

export type ModLogDataFile = {
  kind: string;
  file: string;
  missingKind?: string;
  missing?: string;
  missingMod?: boolean;
  part?: string;
  form?: boolean;
  exception?: boolean;
  day?: string;
};

export type ModLogErrorItem = {
  modId: string;
  displayName: string;
  issueKey: string;
  reviewed: boolean;
  total: number;
  topCategory: string;
  categoryLabel: string;
  severity: 'critical' | 'warning' | 'info';
  source: string;
  configFile?: string;
  explanation?: string;
  sampleLines: string[];
  byCategory: Record<string, number>;
  dataFiles: ModLogDataFile[];
  topRecipes: string[];
  fixSteps: string[];
  docUrl?: string;
};

export type ModBackupItem = {
  backupId: string;
  modId: string;
  displayName: string;
  jarBasename: string;
  swappedInBasename?: string;
  createdAt: string;
  fromVersion: string;
  toVersion: string;
  actorName: string;
  kind: string;
  relativeDir: string;
};

export type ModChangeItem = {
  kind: 'added' | 'removed' | 'changed' | 'drift';
  modId: string;
  displayName: string;
  jar: string;
  prevJar?: string;
  version: string;
  prevVersion?: string;
  mtime?: number;
  size?: number;
  prevMtime?: number;
  prevSize?: number;
  changeLabel: string;
};

export type ModHistoryEntryItem = {
  kind: 'added' | 'removed' | 'updated' | 'changed_in_place' | 'disabled' | 'enabled' | 'quarantined' | 'restored';
  modId: string;
  displayName: string;
  jar: string;
  prevJar?: string;
  version?: string;
  prevVersion?: string;
  size?: number;
  prevSize?: number;
  mtime?: number;
  backupId?: string;
  undoable: boolean;
  backupKind?: string;
};

export type ModHistoryEntry = {
  id: string;
  at: string;
  source: 'watchtower' | 'manual';
  action: string;
  actor?: string;
  summary: string;
  undoable: boolean;
  backupKind?: string;
  /** The update job behind this row. The server keeps the job in memory only. */
  jobId?: string;
  items: ModHistoryEntryItem[];
};

export type ModsHistoryWire = {
  entries?: Array<Record<string, unknown>>;
  total?: number;
  retention_days?: number;
  max_entries?: number;
  scanned_at?: string;
};

export type ModsWorkspace = {
  packLine: string;
  /** NeoForge and Minecraft versions alone, for the tree's pack box. */
  packRuntime: string;
  /** The server's Minecraft version, when known. Decides which Modrinth versions fit. */
  minecraftVersion?: string;
  /** The loader WatchTower runs on. */
  loader: 'neoforge';
  mods: ModCatalogItem[];
  updates: ModUpdateCard[];
  updateBriefing: UpdateBriefing | null;
  updatePlan: ModUpdatePlan | null;
  problems: ModProblemItem[];
  logErrors: ModLogErrorItem[];
  /** One card per mod for Mods > Problems, grouped by what the owner should do. */
  problemsBoard: ProblemsBoard;
  changes: ModChangeItem[];
  history: ModHistoryEntry[];
  historyRetentionDays: number;
  historyMaxEntries: number;
  /** Modrinth lookup switch from the status route. Undefined until the status has loaded. */
  modrinthLookupOn?: boolean;
  hasChanges: boolean;
  changesSummary: string;
  backups: ModBackupItem[];
  filterCounts: Record<ModsFilterId, number>;
  tabCounts: {
    mods: number;
    updates: number;
    problems: number;
    changes: number;
  };
  needsRestart: boolean;
  restartJars: string[];
};

export type ModTreeEdgeItem = {
  modId: string;
  displayName: string;
  version?: string;
  sideLabel?: string;
  type?: string;
  mandatory: boolean;
  installed: boolean;
};

export type ModDetailHistoryItem = {
  id: string;
  kind: string;
  when: string;
  text: string;
  actor?: string;
  backup?: ModBackupItem;
  /** Set when the entry moved the jar from one version to another. */
  fromVersion?: string;
  toVersion?: string;
};

export type ModDetailView = {
  mod: ModCatalogItem;
  about: {
    description: string;
    update?: ModUpdateCard;
    worldRisk?: { high: boolean; level: string; reasons: string[] };
    nestedJars: ModNestedJar[];
    facts: Array<{ label: string; value: string }>;
    /** Mod id and jar name, shown folded under "Details". */
    details: Array<{ label: string; value: string }>;
    links: ModLinkEntry[];
  };
  dependencyTree: {
    needs: ModTreeEdgeItem[];
    usedBy: ModTreeEdgeItem[];
    impactNote: string;
    source: 'tree' | 'facts';
  };
  matchingConfigs: ModsConfigListFile[];
  history: ModDetailHistoryItem[];
  /** The version this mod was last updated from, read from History. */
  updatedFrom?: string;
};

function cleanStr(v: unknown): string {
  return typeof v === 'string' ? v.trim() : typeof v === 'number' && Number.isFinite(v) ? String(v) : '';
}

/**
 * Older builds stored TOML values with their end-of-line comment and quotes
 * (`"veil" #mandatory`). Clean them on read so stored data heals without a rescan.
 */
export function cleanToml(v: unknown): string {
  let s = cleanStr(v);
  if (!s) return '';
  let quote = '';
  for (let i = 0; i < s.length; i++) {
    const c = s[i]!;
    if (quote) {
      if (c === '\\' && quote === '"') i++;
      else if (c === quote) quote = '';
    } else if (c === '"' || c === "'") quote = c;
    else if (c === '#') {
      s = s.slice(0, i).trimEnd();
      break;
    }
  }
  if (s.length >= 2 && ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith("'") && s.endsWith("'")))) {
    s = s.slice(1, -1);
  }
  return s.trim();
}

function asRecord(v: unknown): Record<string, unknown> {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : {};
}

function asArray<T = unknown>(v: unknown): T[] {
  return Array.isArray(v) ? (v as T[]) : [];
}

function normalizeSeverity(v: unknown): 'critical' | 'warning' | 'info' {
  const s = cleanStr(v).toLowerCase();
  if (s === 'critical' || s === 'error' || s === 'high') return 'critical';
  if (s === 'warning' || s === 'warn' || s === 'medium') return 'warning';
  return 'info';
}

export function deskImpactBand(verdict: string | null | undefined): UpdateBand {
  const v = cleanStr(verdict).toLowerCase();
  if (v === 'safe') return 'safe';
  if (v === 'caution') return 'caution';
  if (v === 'break' || v === 'breaking') return 'breaking';
  return 'unknown';
}

const BANDS: UpdateBand[] = ['safe', 'caution', 'breaking', 'unknown'];

export function readUpdateBriefing(raw: unknown): UpdateBriefing | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const o = raw as Record<string, unknown>;
  if (typeof o.lead !== 'string') return null;
  const wordMap = (src: unknown): Record<UpdateBand, string> => {
    const rec = asRecord(src);
    return {
      safe: cleanStr(rec.safe),
      caution: cleanStr(rec.caution),
      breaking: cleanStr(rec.breaking),
      unknown: cleanStr(rec.unknown),
    };
  };
  const base: UpdateBriefing = {
    lead: o.lead,
    sections: wordMap(o.sections),
    badges: wordMap(o.badges),
  };
  if (o.footer && typeof o.footer === 'object' && !Array.isArray(o.footer)) {
    const f = o.footer as Record<string, unknown>;
    base.footer = {
      counts: wordMap(f),
      swapNone: cleanStr(f.swap_none),
      swapOne: cleanStr(f.swap_one),
      swapMany: cleanStr(f.swap_many),
    };
  }
  return base;
}

export function readUpdatePlan(raw: unknown): ModUpdatePlan | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const o = raw as Record<string, unknown>;
  if (!Array.isArray(o.groups)) return null;
  const groups: ModUpdatePlanGroup[] = [];
  for (const gEl of o.groups) {
    if (!gEl || typeof gEl !== 'object' || Array.isArray(gEl)) continue;
    const g = gEl as Record<string, unknown>;
    const id = cleanStr(g.id);
    if (!id) continue;
    const steps: ModUpdatePlanStep[] = asArray<Record<string, unknown>>(g.steps)
      .map((s) => ({
        mod_id: cleanStr(s.mod_id),
        ...(cleanStr(s.display_name) ? { display_name: cleanStr(s.display_name) } : {}),
        ...(cleanStr(s.project_id) ? { project_id: cleanStr(s.project_id) } : {}),
        ...(cleanStr(s.from_version) ? { from_version: cleanStr(s.from_version) } : {}),
        ...(cleanStr(s.to_version) ? { to_version: cleanStr(s.to_version) } : {}),
        ...(cleanStr(s.version_id) ? { version_id: cleanStr(s.version_id) } : {}),
        ...(cleanStr(s.jar) ? { jar: cleanStr(s.jar) } : {}),
        ...(s.added_automatically === true ? { added_automatically: true } : {}),
        ...(Array.isArray(s.needed_by) ? { needed_by: s.needed_by.map((x) => cleanStr(x)).filter(Boolean) } : {}),
        ...(cleanStr(s.why) ? { why: cleanStr(s.why) } : {}),
        ...(cleanStr(s.impact_fingerprint) ? { impact_fingerprint: cleanStr(s.impact_fingerprint) } : {}),
      }))
      .filter((s) => Boolean(s.mod_id));
    groups.push({
      id,
      status: g.status === 'blocked' ? 'blocked' : 'ready',
      ...(cleanStr(g.label) ? { label: cleanStr(g.label) } : {}),
      seed_mod_ids: asArray<unknown>(g.seed_mod_ids).map((x) => cleanStr(x)).filter(Boolean),
      steps,
      ...(cleanStr(g.reason) ? { reason: cleanStr(g.reason) } : {}),
      ...(Array.isArray(g.problems) ? { problems: g.problems.map((x) => cleanStr(x)).filter(Boolean) } : {}),
    });
  }
  const modToGroup: Record<string, string> = {};
  const rawMap = asRecord(o.mod_to_group);
  for (const [k, v] of Object.entries(rawMap)) {
    const val = cleanStr(v);
    if (k && val) modToGroup[k.toLowerCase()] = val;
  }
  return {
    ...(cleanStr(o.computed_at) ? { computed_at: cleanStr(o.computed_at) } : {}),
    groups,
    mod_to_group: modToGroup,
  };
}

export function briefingCounts(updates: ReadonlyArray<{ band: UpdateBand }>): {
  total: number;
  safe: number;
  caution: number;
  breaking: number;
  unknown: number;
} {
  const out = { total: updates.length, safe: 0, caution: 0, breaking: 0, unknown: 0 };
  for (const u of updates) {
    out[u.band] += 1;
  }
  return out;
}

const SERVER_SCORES = new Set(['server_only', 'server_required']);
const CLIENT_SCORES = new Set(['client_only', 'likely_removable', 'client_library']);

export function classifySide(
  sideScore: string,
  clientRow: Record<string, unknown> | undefined,
  isOnModrinth: boolean,
  rawSignals: unknown[],
  keepOnServer = false,
): { bucket: SideBucket; label: string; summary: ModSideSummary } {
  const clientBucket = cleanStr(clientRow?.bucket);
  const signals = [
    ...rawSignals.map(cleanStr).filter(Boolean),
    ...asArray(clientRow?.signals).map(cleanStr).filter(Boolean),
  ];
  const uniqueSignals = [...new Set(signals)];

  let bucket: SideBucket = 'unknown';
  let label = 'Unknown';
  let role = 'Unknown';
  let title = 'Side not scored yet';
  let reason = 'No client/server score for this jar yet.';
  let advice = 'Turn on Modrinth lookups in Settings, then check for updates for clearer side scoring.';

  if (SERVER_SCORES.has(sideScore)) {
    bucket = 'server';
    label = 'Server only';
    role = 'Server';
    title = 'Required on the server';
    reason = 'Server-required gameplay or library mod.';
    advice = 'Keep this jar on dedicated servers; removing it will break gameplay or other mods.';
  } else if (CLIENT_SCORES.has(sideScore) || CLIENT_SCORES.has(clientBucket)) {
    bucket = 'client';
    label = 'Client only';
    role = 'Client';
    title = clientBucket === 'client_library' ? 'Client library' : 'Likely client-only';
    reason = cleanStr(clientRow?.reason) || 'Typically client-only on a dedicated server.';
    advice =
      cleanStr(clientRow?.removal_advice) ||
      'A client-only mod that loads fine can stay unless you want to trim startup time.';
  } else if (sideScore === 'both' || sideScore === 'uncertain' || sideScore === 'test_remove') {
    bucket = 'both';
    label = sideScore === 'uncertain' ? 'Hybrid' : 'Both';
    role = 'Both';
    title = sideScore === 'uncertain' ? 'May run on both sides' : 'Runs on client and server';
    reason =
      cleanStr(clientRow?.reason) ||
      'Mod runs on both sides or has shared server and client features.';
    advice =
      cleanStr(clientRow?.removal_advice) ||
      'Keep on both server and client unless docs say otherwise.';
  } else if (isOnModrinth) {
    bucket = 'both';
    label = 'Unknown';
    title = 'No strong side signal';
    reason = 'WatchTower did not classify this mod as clearly client or server.';
    advice = 'Treat it as needed until you verify in docs or a test world.';
  }

  if (keepOnServer && bucket !== 'server') {
    advice = 'Keep this jar on the server: Create, its add-ons and the mods they need must stay installed.';
  }

  return {
    bucket,
    label,
    summary: {
      role,
      title,
      reason,
      advice,
      ...(cleanStr(clientRow?.confidence) ? { confidence: cleanStr(clientRow?.confidence) } : {}),
      signals: uniqueSignals,
      ...(keepOnServer ? { keepOnServer: true as const } : {}),
    },
  };
}

function buildLinks(raw: Record<string, unknown>): ModLinkEntry[] {
  const candidates: Array<[unknown, string]> = [
    [raw.modrinth_compatible_url || raw.modrinth_cta_url || raw.modrinth_url, 'Modrinth'],
    [raw.modrinth_wiki_url, 'Wiki'],
    [raw.modrinth_source_url, 'Source'],
    [raw.modrinth_issues_url, 'Issues'],
    [raw.modrinth_discord_url, 'Discord'],
  ];
  const out: ModLinkEntry[] = [];
  for (const [href, label] of candidates) {
    const clean = cleanStr(href);
    if (clean) out.push({ label, href: clean });
  }
  return out;
}

function resolveNestedJars(
  raw: Record<string, unknown>,
  byId: Map<string, Record<string, unknown>>,
): ModNestedJar[] {
  const jarInJar = asArray<Record<string, unknown>>(raw.jar_in_jar);
  if (jarInJar.length > 0) {
    return jarInJar
      .map((entry) => {
        const id = cleanToml(entry.id || entry.mod_id);
        if (!id) return null;
        const version = cleanToml(entry.version);
        const nestedPath = cleanStr(entry.nested_path);
        return {
          id,
          displayName: cleanToml(entry.display_name) || id,
          ...(version ? { version } : {}),
          ...(nestedPath ? { nestedPath } : {}),
        };
      })
      .filter((x): x is ModNestedJar => x !== null);
  }
  const nestedIds = asArray(raw.nested_mod_ids).map(cleanToml).filter(Boolean);
  return nestedIds.map((id) => {
    const hit = byId.get(id);
    const version = cleanStr(hit?.version);
    return {
      id,
      displayName: cleanStr(hit?.display_name || hit?.modrinth_title) || id,
      ...(version ? { version } : {}),
    };
  });
}

function normalizeDependencies(raw: unknown): ModDependencyRef[] {
  return asArray<Record<string, unknown>>(raw)
    .map((d) => {
      const modId = cleanStr(d.modId ?? d.mod_id);
      if (!modId) return null;
      const versionRange = cleanStr(d.versionRange);
      const rawType = cleanStr(d.type).toLowerCase();
      const nonMandatory = rawType === 'optional' || rawType === 'incompatible' || rawType === 'discouraged';
      const mandatory = nonMandatory ? false : d.mandatory !== false;
      const type = rawType || (mandatory ? 'required' : 'optional');
      return {
        modId,
        type,
        mandatory,
        ...(cleanStr(d.range) ? { range: cleanStr(d.range) } : {}),
        ...(d.in_range === 'yes' || d.in_range === 'no' || d.in_range === 'unknown' ? { inRange: d.in_range } : {}),
        ...(versionRange ? { versionRange } : {}),
      };
    })
    .filter((x): x is ModDependencyRef => x !== null);
}

/** Dependents of an update row. Keeps the server's range and in_range so the badge can say Fits or Wrong version. */
export function readUpdateDependents(raw: unknown): ModUpdateDependent[] {
  return asArray<Record<string, unknown>>(raw).map((d) => {
    const range = cleanStr(d.range);
    const fit = d.in_range === true ? 'yes' : d.in_range === false ? 'no' : d.in_range;
    return {
      modId: cleanStr(d.mod_id),
      displayName: cleanStr(d.display_name) || cleanStr(d.mod_id),
      mandatory: d.mandatory !== false,
      ...(range ? { range } : {}),
      ...(fit === 'yes' || fit === 'no' || fit === 'unknown' ? { inRange: fit } : {}),
    };
  });
}

function normalizeWorldRisk(raw: unknown): { high: boolean; level: string; reasons: string[] } | undefined {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return undefined;
  const r = raw as Record<string, unknown>;
  const level = cleanStr(r.level) || (r.high === true ? 'high' : 'none');
  const high = r.high === true || level === 'high';
  const reasons = asArray(r.reasons).map(cleanStr).filter(Boolean);
  if (!high && level === 'none' && reasons.length === 0) return undefined;
  return { high, level, reasons };
}

function buildProblemsList(
  recommendations: Record<string, unknown>[],
  modIssues: Record<string, unknown>[],
  connectorWarnings: Record<string, unknown>[],
  configHealthIssues: Array<{ mod_id: string; path: string; reason: string; severity: string }>,
  nameById: Map<string, string>,
): ModProblemItem[] {
  const out: ModProblemItem[] = [];
  const seenModCat = new Map<string, ModProblemItem>();

  for (let i = 0; i < recommendations.length; i++) {
    const r = recommendations[i]!;
    const category = cleanStr(r.category) || 'issue';
    if (category === 'client_on_server') continue;
    const modId = cleanStr(r.mod_id);
    const fixSteps = asArray(r.fix_steps).map(cleanStr).filter(Boolean);
    if (fixSteps.length === 0 && cleanStr(r.fix)) fixSteps.push(cleanStr(r.fix));
    if (cleanStr(r.install_hint) && !fixSteps.includes(cleanStr(r.install_hint))) {
      fixSteps.push(cleanStr(r.install_hint));
    }
    const item: ModProblemItem = {
      id: `rec:${modId || i}:${category}`,
      source: 'recommendation',
      ...(modId ? { modId, modName: cleanStr(r.display_name) || nameById.get(modId) || modId } : {}),
      category,
      severity: normalizeSeverity(r.severity),
      title: cleanStr(r.why) || cleanStr(r.display_name) || 'Mod issue detected',
      detail: cleanStr(r.explanation) || cleanStr(r.why) || 'Check this mod configuration and jars.',
      fixSteps,
      ...(cleanStr(r.doc_url) ? { docUrl: cleanStr(r.doc_url) } : {}),
      hints: [],
    };
    out.push(item);
    if (modId) seenModCat.set(`${modId.toLowerCase()}:${category}`, item);
  }

  for (let i = 0; i < modIssues.length; i++) {
    const iss = modIssues[i]!;
    if (iss.resolved === true) continue;
    const modId = cleanStr(iss.mod_id);
    const category = cleanStr(iss.top_category) || 'issue';
    const docUrl = cleanStr(iss.doc_url);
    const techHintId = cleanStr(iss.tech_hint_id);
    const existing = modId ? seenModCat.get(`${modId.toLowerCase()}:${category}`) : undefined;
    if (existing) {
      if (!existing.docUrl && docUrl) existing.docUrl = docUrl;
      if (!existing.techHintId && techHintId) existing.techHintId = techHintId;
      continue;
    }
    const fixSteps = [
      ...asArray(iss.issue_steps).map(cleanStr),
      ...asArray(iss.fix_steps).map(cleanStr),
    ].filter(Boolean);
    const installHint = cleanStr(iss.install_hint);
    if (installHint && !fixSteps.includes(installHint)) fixSteps.push(installHint);
    const parentNote = cleanStr(iss.parent_note);
    if (parentNote && !fixSteps.includes(parentNote)) fixSteps.push(parentNote);
    const hints = asArray(iss.hints).map(cleanStr).filter(Boolean);
    out.push({
      id: cleanStr(iss.id) || `issue:${modId || i}`,
      source: 'issue',
      ...(modId ? { modId, modName: nameById.get(modId) || modId } : {}),
      category,
      severity: normalizeSeverity(iss.severity),
      title: cleanStr(iss.title) || 'Mod issue',
      detail: cleanStr(iss.narrative) || cleanStr(iss.summary) || cleanStr(iss.title) || 'No details reported.',
      fixSteps,
      ...(docUrl ? { docUrl } : {}),
      ...(techHintId ? { techHintId } : {}),
      hints,
      ...(cleanStr(iss.reason_kind) ? { reasonKind: cleanStr(iss.reason_kind) } : {}),
    });
  }

  for (let i = 0; i < connectorWarnings.length; i++) {
    const cw = connectorWarnings[i]!;
    const modId = cleanStr(cw.mod_id || cw.id);
    out.push({
      id: `connector:${modId || i}`,
      source: 'connector',
      ...(modId ? { modId, modName: cleanStr(cw.display_name) || nameById.get(modId) || modId } : {}),
      category: 'connector',
      severity: normalizeSeverity(cw.severity || 'warning'),
      title: cleanStr(cw.title) || `${modId || 'Mod'} uses Sinytra Connector`,
      detail: cleanStr(cw.detail || cw.message || cw.reason) || 'Fabric mod running through Connector.',
      fixSteps: asArray(cw.fix_steps).map(cleanStr).filter(Boolean),
      hints: [],
    });
  }

  for (let i = 0; i < configHealthIssues.length; i++) {
    const ch = configHealthIssues[i]!;
    const modId = cleanStr(ch.mod_id);
    out.push({
      id: `cfg:${modId || i}:${ch.path}`,
      source: 'config_health',
      ...(modId ? { modId, modName: nameById.get(modId) || modId } : {}),
      category: 'config_health',
      severity: normalizeSeverity(ch.severity),
      title: `${ch.path}: config warning`,
      detail: cleanStr(ch.reason) || 'Config check reported a warning.',
      fixSteps: [`Review ${ch.path} in Configs.`],
      hints: [],
    });
  }

  return out;
}

function buildLogErrorsList(
  opsLogEntries: Record<string, unknown>[],
  factsLogEntries: Record<string, unknown>[],
  recommendations: Record<string, unknown>[],
  modIssues: Record<string, unknown>[],
  ackedIssues: Record<string, unknown> | undefined,
  nameById: Map<string, string>,
): ModLogErrorItem[] {
  const ackedSet = new Set(
    Object.keys(ackedIssues ?? {}).map((k) => k.trim().toLowerCase()).filter(Boolean),
  );
  const byId = new Map<string, ModLogErrorItem>();

  const upsert = (raw: Record<string, unknown>, fromReport: boolean) => {
    const modId = cleanStr(raw.mod_id || raw.id);
    if (!modId) return;
    const prev = byId.get(modId);
    const total = typeof raw.total === 'number' && Number.isFinite(raw.total) ? raw.total : prev?.total ?? 0;
    const sampleLines = [
      ...(fromReport ? asArray(raw.sample_lines).map(cleanStr) : prev?.sampleLines ?? []),
      ...(!fromReport ? asArray(raw.sample_lines).map(cleanStr) : []),
      cleanStr(raw.sample_line),
    ].filter(Boolean);
    const uniqueSamples = [...new Set(sampleLines)].slice(0, 8);

    const rawCat = asRecord(raw.by_category);
    const byCategory: Record<string, number> = { ...(prev?.byCategory ?? {}) };
    for (const [k, v] of Object.entries(rawCat)) {
      if (typeof v === 'number' && Number.isFinite(v)) byCategory[k] = v;
    }

    const dataFiles: ModLogDataFile[] = asArray<Record<string, unknown>>(raw.data_files).map((df) => ({
      kind: cleanStr(df.kind) || 'file',
      file: cleanStr(df.file),
      ...(cleanStr(df.missing_kind) ? { missingKind: cleanStr(df.missing_kind) } : {}),
      ...(cleanStr(df.missing) ? { missing: cleanStr(df.missing) } : {}),
      ...(typeof df.missing_mod === 'boolean' ? { missingMod: df.missing_mod } : {}),
      ...(cleanStr(df.part) ? { part: cleanStr(df.part) } : {}),
      ...(typeof df.form === 'boolean' ? { form: df.form } : {}),
      ...(typeof df.exception === 'boolean' ? { exception: df.exception } : {}),
      ...(cleanStr(df.day) ? { day: cleanStr(df.day) } : {}),
    })).filter((df) => Boolean(df.file));

    const issueKey = `mod:${modId}`;
    const reviewed = ackedSet.has(issueKey.toLowerCase()) || ackedSet.has(modId.toLowerCase());
    const topCategory = cleanStr(raw.top_category) || prev?.topCategory || 'logger_error';
    const categoryLabel =
      cleanStr(raw.category_label) || prev?.categoryLabel || topCategory.replace(/_/g, ' ');

    byId.set(modId, {
      modId,
      displayName: cleanStr(raw.display_name) || prev?.displayName || nameById.get(modId) || modId,
      issueKey,
      reviewed,
      total: fromReport || !prev ? total : Math.max(prev.total, total),
      topCategory,
      categoryLabel,
      severity: normalizeSeverity(raw.severity || prev?.severity || 'warning'),
      source: cleanStr(raw.source) || prev?.source || 'scan',
      ...(cleanStr(raw.config_file) || prev?.configFile ? { configFile: cleanStr(raw.config_file) || prev?.configFile } : {}),
      ...(cleanStr(raw.explanation) || prev?.explanation ? { explanation: cleanStr(raw.explanation) || prev?.explanation } : {}),
      sampleLines: uniqueSamples,
      byCategory,
      dataFiles: dataFiles.length > 0 ? dataFiles : prev?.dataFiles ?? [],
      topRecipes: asArray(raw.top_recipes).map(cleanStr).filter(Boolean).slice(0, 8),
      fixSteps: prev?.fixSteps ?? [],
      ...(prev?.docUrl ? { docUrl: prev.docUrl } : {}),
    });
  };

  for (const row of factsLogEntries) upsert(row, true);
  for (const row of opsLogEntries) upsert(row, false);

  const recById = new Map<string, Record<string, unknown>>();
  for (const r of recommendations) {
    if (cleanStr(r.category) === 'client_on_server') continue;
    const id = cleanStr(r.mod_id);
    if (id) recById.set(id, r);
  }
  const issueById = new Map<string, Record<string, unknown>>();
  for (const iss of modIssues) {
    if (iss.resolved === true) continue;
    const id = cleanStr(iss.mod_id);
    if (id && !issueById.has(id)) issueById.set(id, iss);
  }

  for (const item of byId.values()) {
    const rec = recById.get(item.modId);
    const iss = issueById.get(item.modId);
    if (rec) {
      item.severity = normalizeSeverity(rec.severity || item.severity);
      if (!item.explanation && cleanStr(rec.explanation)) item.explanation = cleanStr(rec.explanation);
      const steps = asArray(rec.fix_steps).map(cleanStr).filter(Boolean);
      if (!steps.length && cleanStr(rec.fix)) steps.push(cleanStr(rec.fix));
      item.fixSteps = steps;
      if (cleanStr(rec.doc_url)) item.docUrl = cleanStr(rec.doc_url);
    } else if (iss) {
      item.severity = normalizeSeverity(iss.severity || item.severity);
      if (!item.explanation && cleanStr(iss.summary || iss.narrative)) {
        item.explanation = cleanStr(iss.summary || iss.narrative);
      }
      const steps = [
        ...asArray(iss.issue_steps).map(cleanStr),
        ...asArray(iss.fix_steps).map(cleanStr),
      ].filter(Boolean);
      const installHint = cleanStr(iss.install_hint);
      if (installHint && !steps.includes(installHint)) steps.push(installHint);
      const parentNote = cleanStr(iss.parent_note);
      if (parentNote && !steps.includes(parentNote)) steps.push(parentNote);
      item.fixSteps = steps;
      if (cleanStr(iss.doc_url)) item.docUrl = cleanStr(iss.doc_url);
    }
  }

  return [...byId.values()].sort((a, b) => b.total - a.total || a.modId.localeCompare(b.modId));
}

function buildChangesSummary(added: number, removed: number, changed: number, drift: number): string {
  const parts: string[] = [];
  if (added > 0) parts.push(added === 1 ? '1 jar added' : `${added} jars added`);
  if (removed > 0) parts.push(removed === 1 ? '1 removed' : `${removed} removed`);
  if (changed > 0) parts.push(changed === 1 ? '1 changed' : `${changed} changed`);
  if (drift > 0) parts.push(drift === 1 ? '1 drifted' : `${drift} drifted`);
  if (parts.length === 0) return 'No jar changes since the previous report.';
  return `${parts.join(', ')} since the previous report.`;
}

export type ModsWorkspaceInput = {
  ops?: WireOpsCache;
  history?: ModsHistoryWire;
  backups?: WireModsMutateBackups;
  modrinthStatus?: WireModrinthStatus;
  mutateStatus?: ModMutateStatus;
  configHealth?: ModForensicsConfigHealth;
  ackedIssues?: Record<string, unknown>;
};

export function parseModHistory(
  wire: ModsHistoryWire | undefined,
  nameById: Map<string, string>,
): { entries: ModHistoryEntry[]; retentionDays: number; maxEntries: number } {
  const raw = asRecord(wire);
  const retentionDays =
    typeof raw.retention_days === 'number' && Number.isFinite(raw.retention_days) ? raw.retention_days : 90;
  const maxEntries =
    typeof raw.max_entries === 'number' && Number.isFinite(raw.max_entries) ? raw.max_entries : 500;
  const entries: ModHistoryEntry[] = asArray<Record<string, unknown>>(raw.entries).map((e, idx) => {
    const source: 'watchtower' | 'manual' = cleanStr(e.source) === 'watchtower' ? 'watchtower' : 'manual';
    const action = cleanStr(e.action) || (source === 'watchtower' ? 'update' : 'disk_change');
    const items: ModHistoryEntryItem[] = asArray<Record<string, unknown>>(e.items).map((it) => {
      const modId = cleanStr(it.mod_id || it.id);
      const jar = cleanStr(it.jar || it.prev_jar) || 'Not reported';
      const prevJar = cleanStr(it.prev_jar) || undefined;
      const kindRaw = cleanStr(it.kind);
      const kind: ModHistoryEntryItem['kind'] =
        kindRaw === 'added' ||
        kindRaw === 'removed' ||
        kindRaw === 'updated' ||
        kindRaw === 'disabled' ||
        kindRaw === 'enabled' ||
        kindRaw === 'quarantined' ||
        kindRaw === 'restored'
          ? kindRaw
          : 'changed_in_place';
      const version = cleanStr(it.version) || undefined;
      const prevVersion = cleanStr(it.prev_version) || undefined;
      const backupId = cleanStr(it.backup_id) || undefined;
      const backupKind = cleanStr(it.backup_kind) || undefined;
      return {
        kind,
        modId,
        displayName: cleanStr(it.display_name) || nameById.get(modId) || modId || jar,
        jar,
        ...(prevJar ? { prevJar } : {}),
        ...(version ? { version } : {}),
        ...(prevVersion ? { prevVersion } : {}),
        ...(typeof it.size === 'number' && Number.isFinite(it.size) ? { size: it.size } : {}),
        ...(typeof it.prev_size === 'number' && Number.isFinite(it.prev_size) ? { prevSize: it.prev_size } : {}),
        ...(typeof it.mtime === 'number' && Number.isFinite(it.mtime) ? { mtime: it.mtime } : {}),
        ...(backupId ? { backupId } : {}),
        undoable: it.undoable === true,
        ...(backupKind ? { backupKind } : {}),
      };
    });
    return {
      id: cleanStr(e.id) || `mh-${idx}`,
      at: cleanStr(e.at),
      source,
      action,
      ...(cleanStr(e.actor) ? { actor: cleanStr(e.actor) } : {}),
      summary: cleanStr(e.summary) || 'Mod change recorded',
      undoable: e.undoable === true || items.some((i) => i.undoable),
      ...(cleanStr(e.backup_kind) ? { backupKind: cleanStr(e.backup_kind) } : {}),
      ...(cleanStr(e.job_id) ? { jobId: cleanStr(e.job_id) } : {}),
      items,
    };
  });
  return { entries, retentionDays, maxEntries };
}

/** Build the complete normalized Mods workspace view-model from live server queries. */
export function buildModsWorkspace(input: ModsWorkspaceInput): ModsWorkspace {
  const ops = asRecord(input.ops);

  const runningList = asArray<Record<string, unknown>>(asRecord(ops.running_mods).mods);
  const lightModsList = asArray<Record<string, unknown>>(asRecord(ops.mods_light).mods);
  const scanModsList = asArray<Record<string, unknown>>(asRecord(ops.modrinth_scan).mods);

  const clientOnlyList = asArray<Record<string, unknown>>(asRecord(ops.mods_light).client_only_mods);
  const clientById = new Map<string, Record<string, unknown>>();
  for (const c of clientOnlyList) {
    const id = cleanStr(c.mod_id);
    if (id) clientById.set(id, c);
  }

  const loaderHintsByJar = new Map<string, string>();
  for (const h of asArray<Record<string, unknown>>(asRecord(ops.mods_inventory).loader_hints)) {
    const jar = cleanStr(h.jar);
    const hint = cleanStr(h.loader_hint);
    if (jar && hint) loaderHintsByJar.set(jar, hint);
  }

  // Merge live layers by mod id: running_mods -> mods_light -> modrinth_scan
  const mergedById = new Map<string, Record<string, unknown>>();
  const applyLayer = (rows: Record<string, unknown>[]) => {
    for (const row of rows) {
      const id = cleanToml(row.id || row.mod_id);
      if (!id) continue;
      const prev = mergedById.get(id) ?? {};
      mergedById.set(id, { ...prev, ...row, id });
    }
  };
  applyLayer(runningList);
  applyLayer(lightModsList);
  applyLayer(scanModsList);

  const nestedIds = new Set<string>();
  for (const m of mergedById.values()) {
    for (const nid of asArray(m.nested_mod_ids)) {
      const s = cleanToml(nid).toLowerCase();
      if (s) nestedIds.add(s);
    }
    for (const j of asArray<Record<string, unknown>>(m.jar_in_jar)) {
      const s = cleanToml(j.id || j.mod_id).toLowerCase();
      if (s) nestedIds.add(s);
    }
  }

  const visibleEntries = [...mergedById.values()].filter((m) => {
    if (m.nested === true || Boolean(m.parent_jar)) return false;
    const id = cleanStr(m.id).toLowerCase();
    const hasStandaloneJar = Boolean(cleanStr(m.jar_file || m.jar));
    if (nestedIds.has(id) && !hasStandaloneJar) return false;
    return true;
  });

  const nameById = new Map<string, string>();
  for (const m of visibleEntries) {
    const id = cleanStr(m.id);
    const name = cleanStr(m.modrinth_title) || cleanToml(m.display_name) || id;
    nameById.set(id, name);
  }

  // Which visible mod carries each bundled id, for "Bundled inside <parent>".
  const parentNameByNestedId = new Map<string, string>();
  for (const m of visibleEntries) {
    const parentName = nameById.get(cleanStr(m.id)) || cleanStr(m.id);
    for (const nid of asArray(m.nested_mod_ids)) {
      const k = cleanToml(nid).toLowerCase();
      if (k && !parentNameByNestedId.has(k)) parentNameByNestedId.set(k, parentName);
    }
    for (const j of asArray<Record<string, unknown>>(m.jar_in_jar)) {
      const k = cleanToml(j.id || j.mod_id).toLowerCase();
      if (k && !parentNameByNestedId.has(k)) parentNameByNestedId.set(k, parentName);
    }
  }

  const modIssues = asArray<Record<string, unknown>>(asRecord(ops.mod_issues).entries);
  const cwBlock = ops.connector_warnings;
  const connectorWarnings = asArray<Record<string, unknown>>(
    Array.isArray(cwBlock) ? cwBlock : asRecord(cwBlock).entries,
  );
  const configHealthIssues = input.configHealth?.issues ?? [];

  const problems = buildProblemsList(
    [],
    modIssues,
    connectorWarnings,
    configHealthIssues,
    nameById,
  );

  const opsLogEntries = asArray<Record<string, unknown>>(asRecord(ops.mod_log_errors).entries);
  const logErrors = buildLogErrorsList(
    opsLogEntries,
    [],
    [],
    modIssues,
    input.ackedIssues,
    nameById,
  );

  const problemsByMod = new Map<string, ModProblemItem[]>();
  for (const p of problems) {
    if (!p.modId) continue;
    const list = problemsByMod.get(p.modId) ?? [];
    list.push(p);
    problemsByMod.set(p.modId, list);
  }
  const activeLogErrByMod = new Map<string, ModLogErrorItem>();
  for (const e of logErrors) {
    if (!e.reviewed) activeLogErrByMod.set(e.modId, e);
  }

  // Updates & Briefing (live ops.modrinth_scan only)
  const scanObj = asRecord(ops.modrinth_scan);
  const rawUpdateRows = asArray<Record<string, unknown>>(scanObj.updates);
  const updateBriefing = readUpdateBriefing(scanObj.update_briefing);
  const updatePlan = readUpdatePlan(scanObj.update_plan);

  const updatesByMod = new Map<string, ModUpdateCard>();
  const updates: ModUpdateCard[] = [];
  for (const row of rawUpdateRows) {
    const modId = cleanStr(row.mod_id || row.id);
    if (!modId) continue;
    const rawMod = mergedById.get(modId);
    const band = deskImpactBand(cleanStr(row.impact_verdict));
    const relatedPair = cleanStr(row.related_pair) || undefined;
    const partnerName = relatedPair ? nameById.get(relatedPair) || relatedPair : undefined;
    const card: ModUpdateCard = {
      modId,
      displayName: cleanStr(row.title || row.display_name) || nameById.get(modId) || modId,
      currentVersion: cleanStr(row.current_version || rawMod?.version) || 'Not reported',
      latestCompatible: cleanStr(row.latest_compatible || rawMod?.modrinth_compatible_version_number) || 'Not reported',
      ...(cleanStr(rawMod?.jar_file || rawMod?.jar) ? { jarFile: cleanStr(rawMod?.jar_file || rawMod?.jar) } : {}),
      band,
      impactVerdict: cleanStr(row.impact_verdict) || 'unknown',
      impactSummary: cleanStr(row.impact_summary) || 'No pack impact summary reported.',
      confidence: cleanStr(row.confidence) || 'low',
      ...(cleanStr(row.label) ? { label: cleanStr(row.label) } : {}),
      ...(cleanStr(row.changelog || rawMod?.modrinth_compatible_changelog)
        ? { changelog: cleanStr(row.changelog || rawMod?.modrinth_compatible_changelog) }
        : {}),
      ...(cleanStr(row.modrinth_compatible_url || rawMod?.modrinth_compatible_url || rawMod?.modrinth_url)
        ? { modrinthUrl: cleanStr(row.modrinth_compatible_url || rawMod?.modrinth_compatible_url || rawMod?.modrinth_url) }
        : {}),
      ...(cleanStr(rawMod?.modrinth_icon_url) ? { modrinthIconUrl: cleanStr(rawMod?.modrinth_icon_url) } : {}),
      versionId: versionIdFromUpdateRow(row) || cleanStr(rawMod?.modrinth_compatible_version_id),
      impactFingerprint: cleanStr(row.impact_fingerprint),
      blockers: asArray<Record<string, unknown>>(row.blockers).map((b) => ({
        modId: cleanStr(b.mod_id),
        displayName: cleanStr(b.display_name) || cleanStr(b.mod_id),
        kind: cleanStr(b.kind),
        detail: cleanStr(b.detail),
        ...(cleanStr(b.project_id || b.modrinth_project_id)
          ? { projectId: cleanStr(b.project_id || b.modrinth_project_id) }
          : {}),
        ...(cleanStr(b.version_id || b.modrinth_version_id)
          ? { versionId: cleanStr(b.version_id || b.modrinth_version_id) }
          : {}),
        ...(cleanStr(b.required_range) ? { requiredRange: cleanStr(b.required_range) } : {}),
        ...(cleanStr(b.installed_version) ? { installedVersion: cleanStr(b.installed_version) } : {}),
      })),
      coUpdates: asArray<Record<string, unknown>>(row.co_updates).map((c) => ({
        modId: cleanStr(c.mod_id),
        displayName: cleanStr(c.display_name) || cleanStr(c.mod_id),
        ...(cleanStr(c.current) ? { current: cleanStr(c.current) } : {}),
        ...(cleanStr(c.suggested) ? { suggested: cleanStr(c.suggested) } : {}),
        detail: cleanStr(c.detail || c.why),
        ...(cleanStr(c.reason) ? { reason: cleanStr(c.reason) } : {}),
        ...(cleanStr(c.required_range) ? { requiredRange: cleanStr(c.required_range) } : {}),
        ...(cleanStr(c.current_version || c.current) ? { currentVersion: cleanStr(c.current_version || c.current) } : {}),
        ...(cleanStr(c.target_version || c.suggested) ? { targetVersion: cleanStr(c.target_version || c.suggested) } : {}),
        ...(cleanStr(c.target_version_id || c.modrinth_version_id) ? { targetVersionId: cleanStr(c.target_version_id || c.modrinth_version_id) } : {}),
        ...(cleanStr(c.project_id) ? { projectId: cleanStr(c.project_id) } : {}),
        ...(cleanStr(c.why || c.detail) ? { why: cleanStr(c.why || c.detail) } : {}),
      })),
      dependents: readUpdateDependents(row.dependents),
      ...(Array.isArray(row.bundled_deps)
        ? (() => {
            const bundled = row.bundled_deps.map((b) => cleanStr(b)).filter(Boolean);
            return bundled.length > 0 ? { bundledDeps: bundled } : {};
          })()
        : {}),
      ...readImpactWhy(row),
      ...(relatedPair ? { relatedPair, relatedPairName: partnerName } : {}),
      ...(cleanStr(row.plan_group_id) ? { planGroupId: cleanStr(row.plan_group_id) } : {}),
      ...(row.plan_status === 'ready' || row.plan_status === 'blocked' ? { planStatus: row.plan_status } : {}),
      ...(cleanStr(row.plan_reason) ? { planReason: cleanStr(row.plan_reason) } : {}),
    };
    updates.push(card);
    updatesByMod.set(modId, card);
  }

  for (const rawMod of visibleEntries) {
    const modId = cleanStr(rawMod.id);
    if (!modId || rawMod.modrinth_outdated !== true || updatesByMod.has(modId)) continue;
    const latest = cleanStr(rawMod.modrinth_compatible_version_number);
    if (!latest) continue;
    const card: ModUpdateCard = {
      modId,
      displayName: nameById.get(modId) || modId,
      currentVersion: cleanStr(rawMod.version) || 'Not reported',
      latestCompatible: latest,
      ...(cleanStr(rawMod.jar_file || rawMod.jar) ? { jarFile: cleanStr(rawMod.jar_file || rawMod.jar) } : {}),
      band: 'unknown',
      impactVerdict: 'unknown',
      impactSummary: cleanStr(rawMod.modrinth_update_label) || 'No pack impact summary reported.',
      confidence: 'low',
      ...(cleanStr(rawMod.modrinth_compatible_changelog)
        ? { changelog: cleanStr(rawMod.modrinth_compatible_changelog) }
        : {}),
      ...(cleanStr(rawMod.modrinth_compatible_url || rawMod.modrinth_url)
        ? { modrinthUrl: cleanStr(rawMod.modrinth_compatible_url || rawMod.modrinth_url) }
        : {}),
      ...(cleanStr(rawMod.modrinth_icon_url) ? { modrinthIconUrl: cleanStr(rawMod.modrinth_icon_url) } : {}),
      versionId: cleanStr(rawMod.modrinth_compatible_version_id),
      impactFingerprint: '',
      blockers: [],
      coUpdates: [],
      dependents: [],
      checks: [],
      inconclusive: [],
    };
    updates.push(card);
    updatesByMod.set(modId, card);
  }

  // Catalog items (never reading author, jar_size, file_size, size_bytes, or mb)
  const mods: ModCatalogItem[] = visibleEntries.map((m) => {
    const id = cleanStr(m.id);
    const jarRaw = cleanStr(m.jar_file || m.jar) || undefined;
    const disabled = m.disabled === true || Boolean(jarRaw && jarRaw.endsWith('.disabled'));
    const jarDisplay = jarRaw
      ? jarRaw.endsWith('.disabled')
        ? jarRaw.slice(0, -'.disabled'.length)
        : jarRaw
      : 'Not reported';

    const modrinthProjectId = cleanStr(m.modrinth_project_id) || undefined;
    const modrinthSlug = cleanStr(m.modrinth_slug) || undefined;
    const modrinthUrl = cleanStr(m.modrinth_url) || undefined;
    const rawMatch = (m as Record<string, unknown>).modrinth_match;
    const modrinthMatch = rawMatch === 'id' || rawMatch === 'file' || rawMatch === 'name' ? rawMatch : undefined;
    const isOnModrinth = Boolean(modrinthProjectId || modrinthSlug || modrinthUrl);

    const sideInfo = classifySide(
      cleanStr(m.side_score),
      clientById.get(id),
      isOnModrinth,
      asArray(m.side_signals),
      m.keep_on_server === true,
    );
    const updateCard = updatesByMod.get(id);
    const hasUpdate = m.modrinth_outdated === true || Boolean(updateCard);
    const latestVersion = updateCard?.latestCompatible || cleanStr(m.modrinth_compatible_version_number) || undefined;

    const modProblems = problemsByMod.get(id) ?? [];
    const activeLog = activeLogErrByMod.get(id);
    const problemCount = modProblems.length + (activeLog ? 1 : 0);
    const hasProblem = problemCount > 0;
    const problemLabel = modProblems[0]?.title ?? (activeLog ? activeLog.categoryLabel : undefined);

    const description = cleanStr(m.modrinth_description || m.description) || undefined;
    const loaderHint =
      cleanStr(m.loader_hint) || (jarRaw ? loaderHintsByJar.get(jarRaw) : undefined) || undefined;
    const dependentsCount =
      typeof m.dependents_count === 'number' && Number.isFinite(m.dependents_count) ? m.dependents_count : 0;

    return {
      id,
      displayName: nameById.get(id) || id,
      version: cleanToml(m.version) || 'Not reported',
      jarFile: jarDisplay,
      ...(jarRaw ? { jarRaw } : {}),
      disabled,
      ...(cleanStr(m.side_score) ? { sideScore: cleanStr(m.side_score) } : {}),
      sideBucket: sideInfo.bucket,
      sideLabel: sideInfo.label,
      sideSummary: sideInfo.summary,
      isOnModrinth,
      hasUpdate,
      ...(latestVersion ? { latestVersion } : {}),
      ...(cleanStr(m.modrinth_update_label) ? { updateLabel: cleanStr(m.modrinth_update_label) } : {}),
      ...(updateCard ? { updateBand: updateCard.band } : {}),
      hasProblem,
      problemCount,
      ...(problemLabel ? { problemLabel } : {}),
      ...(description ? { description } : {}),
      ...(modrinthProjectId ? { modrinthProjectId } : {}),
      ...(modrinthMatch ? { modrinthMatch } : {}),
      ...(modrinthSlug ? { modrinthSlug } : {}),
      ...(modrinthUrl ? { modrinthUrl } : {}),
      ...(cleanStr(m.modrinth_icon_url) ? { modrinthIconUrl: cleanStr(m.modrinth_icon_url) } : {}),
      modrinthCategories: asArray(m.modrinth_categories).map(cleanStr).filter(Boolean),
      ...(cleanStr(m.mod_type) ? { modType: cleanStr(m.mod_type) } : {}),
      ...(loaderHint ? { loaderHint } : {}),
      isMcreator: m.is_mcreator === true,
      nestedJars: resolveNestedJars(m, mergedById),
      ...(parentNameByNestedId.get(id.toLowerCase()) && parentNameByNestedId.get(id.toLowerCase()) !== nameById.get(id)
        ? { bundledInside: parentNameByNestedId.get(id.toLowerCase()) }
        : {}),
      ...(normalizeWorldRisk(m.world_risk) ? { worldRisk: normalizeWorldRisk(m.world_risk) } : {}),
      dependencies: normalizeDependencies(m.dependencies),
      dependentsCount,
      links: buildLinks(m),
    };
  });

  // Backups
  const backups: ModBackupItem[] = asArray<Record<string, unknown>>(input.backups?.backups).map((b) => {
    const modId = cleanStr(b.mod_id);
    const swapped = cleanStr(b.swapped_in_basename);
    return {
      backupId: cleanStr(b.backup_id),
      modId,
      displayName: nameById.get(modId) || modId || 'Unknown mod',
      jarBasename: cleanStr(b.jar_basename) || 'Not reported',
      ...(swapped ? { swappedInBasename: swapped } : {}),
      createdAt: cleanStr(b.created_at) || 'Not reported',
      fromVersion: cleanStr(b.from_version) || 'Not reported',
      toVersion: cleanStr(b.to_version) || 'Not reported',
      actorName: cleanStr(b.actor_name) || 'WatchTower',
      kind: cleanStr(b.kind) || 'swap',
      relativeDir: cleanStr(b.relative_dir),
    };
  });

  // Inventory diff changes
  const diff = asRecord(asRecord(ops.mods_inventory).diff);
  const changes: ModChangeItem[] = [];
  const pushDiff = (rows: unknown[], kind: ModChangeItem['kind'], label: string) => {
    for (const rawRow of rows) {
      const r = asRecord(rawRow);
      const modId = cleanStr(r.mod_id || r.id);
      const jar = cleanStr(r.jar) || 'Not reported';
      const prevJar = cleanStr(r.prev_jar) || undefined;
      const version = cleanStr(r.version) || 'Not reported';
      const prevVersion = cleanStr(r.prev_version) || undefined;
      changes.push({
        kind,
        modId,
        displayName: cleanStr(r.display_name) || nameById.get(modId) || modId || jar,
        jar,
        ...(prevJar ? { prevJar } : {}),
        version,
        ...(prevVersion ? { prevVersion } : {}),
        ...(typeof r.mtime === 'number' && Number.isFinite(r.mtime) ? { mtime: r.mtime } : {}),
        ...(typeof r.size === 'number' && Number.isFinite(r.size) ? { size: r.size } : {}),
        ...(typeof r.prev_mtime === 'number' && Number.isFinite(r.prev_mtime) ? { prevMtime: r.prev_mtime } : {}),
        ...(typeof r.prev_size === 'number' && Number.isFinite(r.prev_size) ? { prevSize: r.prev_size } : {}),
        changeLabel: label,
      });
    }
  };
  pushDiff(asArray(diff.removed), 'removed', 'Removed');
  pushDiff(asArray(diff.added), 'added', 'Added');
  pushDiff(asArray(diff.changed), 'changed', 'Updated');
  pushDiff(asArray(diff.drift), 'drift', 'File changed');

  const hasChanges = diff.has_changes === true || changes.length > 0;
  const changesSummary =
    cleanStr(asRecord(ops.mods_inventory).tldr) ||
    buildChangesSummary(
      asArray(diff.added).length,
      asArray(diff.removed).length,
      asArray(diff.changed).length,
      asArray(diff.drift).length,
    );

  // Filter counts
  const filterCounts: Record<ModsFilterId, number> = {
    all: mods.length,
    problems: mods.filter((m) => m.hasProblem).length,
    updates: mods.filter((m) => m.hasUpdate).length,
    off: mods.filter((m) => m.disabled).length,
    server: mods.filter((m) => m.sideBucket === 'server').length,
    client: mods.filter((m) => m.sideBucket === 'client').length,
    unknown: mods.filter((m) => !m.isOnModrinth).length,
  };

  // Pack summary line
  const neoVer = cleanStr(mergedById.get('neoforge')?.version);
  const mcVer =
    cleanStr(mergedById.get('minecraft')?.version) || cleanStr(input.modrinthStatus?.stats?.minecraft_version);
  const packRuntime = [neoVer ? `NeoForge ${neoVer}` : '', mcVer ? `Minecraft ${mcVer}` : ''].filter(Boolean).join(' · ');

  const parsedHistory = parseModHistory(input.history, nameById);

  const problemsBoard = buildProblemsBoard({
    logRows: opsLogEntries,
    issueRows: modIssues.filter((i) => i.resolved !== true),
    problems,
    serverSummary: asRecord(ops.mod_log_errors).summary,
    ackedKeys: new Set(
      Object.keys(input.ackedIssues ?? {})
        .map((k) => k.trim().toLowerCase())
        .filter(Boolean),
    ),
    nameById,
  });
  const restartJars = (input.mutateStatus?.needs_restart_detail?.jars ?? []).filter(Boolean);

  return {
    packLine: packLineBoard({
      neoforge: neoVer || undefined,
      minecraft: mcVer || undefined,
      total: mods.length,
      server: filterCounts.server,
      client: filterCounts.client,
      unknown: mods.filter((m) => m.sideBucket === 'unknown').length,
    }),
    packRuntime,
    ...(mcVer ? { minecraftVersion: mcVer } : {}),
    loader: 'neoforge' as const,
    mods,
    updates,
    updateBriefing,
    updatePlan,
    problems,
    logErrors,
    problemsBoard,
    changes,
    history: parsedHistory.entries,
    historyRetentionDays: parsedHistory.retentionDays,
    historyMaxEntries: parsedHistory.maxEntries,
    ...(typeof input.modrinthStatus?.enabled === 'boolean' ? { modrinthLookupOn: input.modrinthStatus.enabled } : {}),
    hasChanges,
    changesSummary,
    backups,
    filterCounts,
    tabCounts: {
      mods: mods.length,
      updates: updates.length,
      problems: problemsBoard.needs.length + problemsBoard.look.length,
      changes: input.history !== undefined ? parsedHistory.entries.length : changes.length + backups.length,
    },
    needsRestart: Boolean(input.mutateStatus?.needs_restart),
    restartJars,
  };
}

function matchesFilter(mod: ModCatalogItem, filter: ModsFilterId): boolean {
  switch (filter) {
    case 'problems':
      return mod.hasProblem;
    case 'updates':
      return mod.hasUpdate;
    case 'off':
      return mod.disabled;
    case 'server':
      return mod.sideBucket === 'server';
    case 'client':
      return mod.sideBucket === 'client';
    case 'unknown':
      return !mod.isOnModrinth;
    case 'all':
    default:
      return true;
  }
}

const SIDE_RANK: Record<SideBucket, number> = {
  server: 0,
  both: 1,
  client: 2,
  unknown: 3,
};

/** Filter and sort installed mods by search query, filter chip, and backed sort option. */
export function filterAndSortMods(
  mods: ModCatalogItem[],
  opts: { query: string; filter: ModsFilterId; sort: ModsSortId },
): ModCatalogItem[] {
  const q = opts.query.trim().toLowerCase();
  const filtered = mods.filter((m) => {
    if (!matchesFilter(m, opts.filter)) return false;
    if (!q) return true;
    return (
      m.displayName.toLowerCase().includes(q) ||
      m.id.toLowerCase().includes(q) ||
      m.jarFile.toLowerCase().includes(q) ||
      (m.modrinthSlug ? m.modrinthSlug.toLowerCase().includes(q) : false)
    );
  });

  const byName = (a: ModCatalogItem, b: ModCatalogItem) =>
    a.displayName.localeCompare(b.displayName, undefined, { sensitivity: 'base' }) ||
    a.id.localeCompare(b.id);

  return filtered.sort((a, b) => {
    switch (opts.sort) {
      case 'side': {
        const d = SIDE_RANK[a.sideBucket] - SIDE_RANK[b.sideBucket];
        return d !== 0 ? d : byName(a, b);
      }
      case 'problems': {
        const ap = a.hasProblem ? 0 : 1;
        const bp = b.hasProblem ? 0 : 1;
        if (ap !== bp) return ap - bp;
        if (a.problemCount !== b.problemCount) return b.problemCount - a.problemCount;
        return byName(a, b);
      }
      case 'updates': {
        const au = a.hasUpdate ? 0 : 1;
        const bu = b.hasUpdate ? 0 : 1;
        return au !== bu ? au - bu : byName(a, b);
      }
      case 'name':
      default:
        return byName(a, b);
    }
  });
}

function dedupeEdges(edges: ModTreeEdgeItem[]): ModTreeEdgeItem[] {
  const seen = new Set<string>();
  const out: ModTreeEdgeItem[] = [];
  for (const e of edges) {
    if (!e.modId || seen.has(e.modId)) continue;
    seen.add(e.modId);
    out.push(e);
  }
  return out.sort((a, b) => a.displayName.localeCompare(b.displayName));
}

function edgeFromTreeNode(
  node: ModTreeNode,
  byId: Map<string, ModCatalogItem>,
  fallbackTypeByModId?: Map<string, string>,
): ModTreeEdgeItem {
  const installedMod = byId.get(node.mod_id);
  const version = cleanStr(node.version) || installedMod?.version;
  const type = (cleanStr(node.type) || fallbackTypeByModId?.get(node.mod_id) || '').toLowerCase();
  const nonMandatory = type === 'optional' || type === 'incompatible' || type === 'discouraged';
  return {
    modId: node.mod_id,
    displayName: cleanStr(node.display_name) || installedMod?.displayName || node.mod_id,
    ...(version && version !== 'Not reported' ? { version } : {}),
    ...(installedMod?.sideLabel ? { sideLabel: installedMod.sideLabel } : {}),
    ...(type ? { type } : {}),
    mandatory: nonMandatory ? false : node.mandatory !== false,
    installed: Boolean(installedMod),
  };
}

/** Build the One mod detail view-model (About, Dependency tree, Configs, History). */
export function buildModDetail(input: {
  mod: ModCatalogItem;
  workspace: ModsWorkspace;
  tree?: ModTreeResponse;
  factsMods: ModCatalogItem[];
  backups?: WireModsMutateBackups;
  configs?: ModsConfigListFile[];
}): ModDetailView {
  const { mod, workspace, tree, factsMods } = input;
  const byId = new Map(factsMods.map((m) => [m.id, m]));
  const update = workspace.updates.find((u) => u.modId === mod.id);

  // Dependency tree: prefer /api/mods/tree when available, fall back to facts dependencies
  let needs: ModTreeEdgeItem[];
  let usedBy: ModTreeEdgeItem[];
  let source: 'tree' | 'facts';

  if (tree) {
    source = 'tree';
    const depTypeById = new Map(mod.dependencies.map((d) => [d.modId, d.type.toLowerCase()]));
    const nodesOf = (branch: ModTreeNode | ModTreeNode[] | undefined): ModTreeNode[] =>
      Array.isArray(branch) ? branch : branch?.children ?? [];
    needs = dedupeEdges(nodesOf(tree.dependencies).map((n) => edgeFromTreeNode(n, byId, depTypeById)));
    usedBy = dedupeEdges(nodesOf(tree.dependents).map((n) => edgeFromTreeNode(n, byId)));
  } else {
    source = 'facts';
    needs = dedupeEdges(
      mod.dependencies.map((d) => {
        const hit = byId.get(d.modId);
        return {
          modId: d.modId,
          displayName: hit?.displayName || d.modId,
          ...(hit?.version && hit.version !== 'Not reported' ? { version: hit.version } : {}),
          ...(hit?.sideLabel ? { sideLabel: hit.sideLabel } : {}),
          type: d.type,
          mandatory: d.mandatory,
          installed: Boolean(hit),
        };
      }),
    );
    usedBy = dedupeEdges(
      factsMods
        .filter(
          (other) =>
            other.id !== mod.id &&
            other.dependencies.some((d) => {
              const t = d.type.toLowerCase();
              return d.modId === mod.id && t !== 'incompatible' && t !== 'discouraged';
            }),
        )
        .map((other) => ({
          modId: other.id,
          displayName: other.displayName,
          ...(other.version !== 'Not reported' ? { version: other.version } : {}),
          sideLabel: other.sideLabel,
          mandatory: other.dependencies.some((d) => {
            const t = d.type.toLowerCase();
            return d.modId === mod.id && t !== 'incompatible' && t !== 'discouraged' && d.mandatory;
          }),
          installed: true,
        })),
    );
  }

  const hard = usedBy.filter((e) => e.mandatory).map((e) => e.displayName);
  const impactNote =
    hard.length > 0
      ? `${hard.length > 3 ? hard.slice(0, 3).join(', ') + ' and ' + (hard.length - 3) + ' more' : hard.join(', ')} ${hard.length === 1 ? 'needs' : 'need'} ${mod.displayName}. Turning it off would stop the server while it starts.`
      : usedBy.length > 0
        ? `Only optional mods use ${mod.displayName}. Turning it off breaks no other mod.`
        : `Nothing else in the pack needs ${mod.displayName}. Turning it off breaks no other mod.`;

  const matchingConfigs = filterConfigPathsForMod(input.configs ?? [], {
    id: mod.id,
    modrinth_slug: mod.modrinthSlug,
  });

  // Merge WatchTower backups + inventory diff entries for this mod
  const backupSource: ModBackupItem[] = input.backups
    ? asArray<Record<string, unknown>>(input.backups.backups)
        .filter((b) => cleanStr(b.mod_id) === mod.id)
        .map((b) => ({
          backupId: cleanStr(b.backup_id),
          modId: mod.id,
          displayName: mod.displayName,
          jarBasename: cleanStr(b.jar_basename) || 'Not reported',
          ...(cleanStr(b.swapped_in_basename) ? { swappedInBasename: cleanStr(b.swapped_in_basename) } : {}),
          createdAt: cleanStr(b.created_at) || 'Not reported',
          fromVersion: cleanStr(b.from_version) || 'Not reported',
          toVersion: cleanStr(b.to_version) || 'Not reported',
          actorName: cleanStr(b.actor_name) || 'WatchTower',
          kind: cleanStr(b.kind) || 'swap',
          relativeDir: cleanStr(b.relative_dir),
        }))
    : workspace.backups.filter((b) => b.modId === mod.id);

  const history: ModDetailHistoryItem[] = [];
  for (const bak of backupSource) {
    let actionText: string;
    if (bak.kind === 'quarantine') {
      actionText = `Quarantined ${bak.jarBasename} by ${bak.actorName}`;
    } else if (bak.kind === 'install') {
      actionText = `Installed ${bak.toVersion} in WatchTower by ${bak.actorName}`;
    } else if (bak.kind === 'undo') {
      actionText = `Undid change to ${bak.toVersion} in WatchTower by ${bak.actorName}`;
    } else {
      actionText = `Updated ${bak.fromVersion} to ${bak.toVersion} in WatchTower by ${bak.actorName}`;
    }
    history.push({
      id: `bak:${bak.backupId || bak.createdAt}`,
      kind: bak.kind,
      when: bak.createdAt,
      text: actionText,
      actor: bak.actorName,
      backup: bak,
      ...(bak.kind === 'swap' && bak.fromVersion !== 'Not reported'
        ? { fromVersion: bak.fromVersion, toVersion: bak.toVersion }
        : {}),
    });
  }
  for (const ch of workspace.changes.filter((c) => c.modId === mod.id)) {
    const text =
      ch.kind === 'changed' && ch.prevVersion
        ? `Jar changed on disk: ${ch.prevVersion} to ${ch.version}`
        : `${ch.changeLabel}: ${ch.jar}`;
    history.push({
      id: `diff:${ch.kind}:${ch.jar}`,
      kind: ch.kind,
      when: ch.mtime ? new Date(ch.mtime * 1000).toISOString() : 'Since previous report',
      text,
      ...(ch.kind === 'changed' && ch.prevVersion ? { fromVersion: ch.prevVersion, toVersion: ch.version } : {}),
    });
  }

  const updatedFrom = newestUpdatedFrom(history);

  return {
    mod,
    about: {
      description: mod.description || 'No description reported for this mod.',
      ...(update ? { update } : {}),
      ...(mod.worldRisk ? { worldRisk: mod.worldRisk } : {}),
      nestedJars: mod.nestedJars,
      // Version and side live in the header (chips and words); each fact shows once.
      facts: [
        ...(mod.bundledInside ? [{ label: 'Bundled inside', value: mod.bundledInside }] : []),
        ...(mod.isOnModrinth ? [] : [{ label: 'Source', value: 'Not found on Modrinth' }]),
      ],
      details: [
        { label: 'Mod id', value: mod.id },
        ...(mod.jarFile && mod.jarFile !== 'Not reported' ? [{ label: 'Jar', value: mod.jarFile }] : []),
      ],
      links: mod.links,
    },
    dependencyTree: {
      needs,
      usedBy,
      impactNote,
      source,
    },
    matchingConfigs,
    history,
    ...(updatedFrom ? { updatedFrom } : {}),
  };
}

/** Extract the Modrinth compatible/target version id from an update row. */
const UPDATE_REASONS: ReadonlySet<string> = new Set(['needs_mod', 'update_together', 'others_rely', 'could_not_check', 'clear']);
const CHECK_STATES: ReadonlySet<string> = new Set(['ok', 'warn', 'fail', 'unknown']);

/** The extra fields of an update row. Every field is optional on the wire: rows saved by older versions carry none of them. */
export function readImpactWhy(
  row: Record<string, unknown>,
): Pick<ModUpdateCard, 'checks' | 'inconclusive'> & Partial<Pick<ModUpdateCard, 'reason' | 'reasonLabel' | 'dependencyState' | 'confidenceWhy'>> {
  const reason = cleanStr(row.impact_reason);
  const checks: ModUpdateCheck[] = asArray<Record<string, unknown>>(row.impact_checks)
    .map((c) => ({
      id: cleanStr(c.id),
      label: cleanStr(c.label),
      state: (CHECK_STATES.has(cleanStr(c.state)) ? cleanStr(c.state) : 'unknown') as UpdateCheckState,
      detail: cleanStr(c.detail),
    }))
    .filter((c) => c.id && c.label);
  const inconclusive: ModUpdateInconclusive[] = asArray<Record<string, unknown>>(row.impact_inconclusive).map((i) => ({
    modId: cleanStr(i.mod_id),
    displayName: cleanStr(i.display_name) || cleanStr(i.mod_id),
    why: cleanStr(i.why),
  }));
  return {
    ...(UPDATE_REASONS.has(reason) ? { reason: reason as UpdateReason } : {}),
    ...(cleanStr(row.impact_label) ? { reasonLabel: cleanStr(row.impact_label) } : {}),
    ...(cleanStr(row.dependency_state) ? { dependencyState: cleanStr(row.dependency_state) } : {}),
    ...(cleanStr(row.confidence_why) ? { confidenceWhy: cleanStr(row.confidence_why) } : {}),
    checks,
    inconclusive,
  };
}

export function versionIdFromUpdateRow(row: Record<string, unknown> | null | undefined): string {
  if (!row) return '';
  return (
    cleanStr(row.compatible_version_id) ||
    cleanStr(row.modrinth_compatible_version_id) ||
    cleanStr(row.latest_compatible_version_id) ||
    cleanStr(row.version_id) ||
    cleanStr(row.versionId)
  );
}

/** Extract the impact fingerprint for a single mod swap. */
export function swapFingerprintFor(
  row: Record<string, unknown> | null | undefined,
  versions: Array<Record<string, unknown>>,
  versionId: string,
): string {
  if (!versionId) return '';
  if (row && versionIdFromUpdateRow(row) === versionId) {
    const own = cleanStr(row.impact_fingerprint || row.impactFingerprint);
    if (own) return own;
  }
  for (const v of versions) {
    if ((cleanStr(v.id) || cleanStr(v.version_id)) === versionId) {
      return cleanStr(v.impact_fingerprint);
    }
  }
  return '';
}

/** Map batch steps to per-step impact fingerprints from update rows. */
export function batchFingerprintsFor(
  steps: Array<{ mod_id: string; modrinth_version_id: string }>,
  rows: Array<Record<string, unknown> | null | undefined>,
): Array<{ mod_id: string; version_id: string; fingerprint: string }> {
  const byId = new Map<string, Record<string, unknown>>();
  for (const row of rows) {
    if (!row) continue;
    const id = cleanStr(row.mod_id || row.id || row.modId);
    if (id) byId.set(id, row);
  }
  return steps.map((s) => {
    const hit = byId.get(s.mod_id);
    return {
      mod_id: s.mod_id,
      version_id: s.modrinth_version_id,
      fingerprint: cleanStr(hit?.impact_fingerprint || hit?.impactFingerprint),
    };
  });
}

/** Prefer `files[].primary === true`, else first file; return sha512 or undefined. */
export function primaryFileSha512(version: ModMutateVersion | null | undefined): string | undefined {
  const files = version?.files ?? [];
  const primary = files.find((f) => f?.primary) ?? files[0];
  const sha = cleanStr(primary?.hashes?.sha512);
  return sha || undefined;
}

function parseApiBody(err: unknown): { status?: number; code?: string; json: Record<string, unknown> } {
  if (!(err instanceof ApiError)) return { json: {} };
  let json: Record<string, unknown> = {};
  if (err.body) {
    try {
      const parsed = JSON.parse(err.body);
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        json = parsed as Record<string, unknown>;
      }
    } catch {
      // Ignore non-JSON body.
    }
  }
  const code = err.code || cleanStr(json.error) || cleanStr(json.error_code) || undefined;
  return { status: err.status, code, json };
}

/** Extract world-risk confirmation gate details from an API error. */
export function parseWorldRiskError(err: unknown): {
  isWorldRisk: boolean;
  reasons: string[];
  message: string;
} {
  const { code, json } = parseApiBody(err);
  const isWorldRisk = code === 'world_risk_confirm_required';
  const wr = asRecord(json.world_risk);
  const reasons = asArray(wr.reasons).map(cleanStr).filter(Boolean);
  const message =
    cleanStr(json.message) ||
    (isWorldRisk
      ? 'This mod may affect existing world data if disabled or removed. Review the reasons below before confirming.'
      : '');
  return { isWorldRisk, reasons, message };
}

/** Classify mod mutation / disable API errors into calm messages and the Settings, Internet use deep link (v2 INTERNET_USE_HREF). */
export function modMutationError(err: unknown): {
  code?: string;
  message: string;
  isFeatureDisabled: boolean;
  isDisableDisabled: boolean;
  isBusy: boolean;
  isFingerprintMismatch: boolean;
  sourcesHref: string;
} {
  const sourcesHref = hrefFor('settings', { panel: 'internet' });
  if (err instanceof ApiError) {
    const { status, code, json } = parseApiBody(err);
    const isFeatureDisabled = code === 'feature_disabled' || code === 'turned_off';
    const isDisableDisabled = code === 'mod_disable_disabled';
    const isBusy = code === 'mutate_busy';
    const isFingerprintMismatch =
      code === 'impact_fingerprint_mismatch' || code === 'impact_fingerprint_required';

    if (isFeatureDisabled) {
      return {
        code,
        message: 'Mod downloads are off. Turn them on in Settings, Internet use.',
        isFeatureDisabled: true,
        isDisableDisabled: false,
        isBusy: false,
        isFingerprintMismatch: false,
        sourcesHref,
      };
    }
    if (isDisableDisabled) {
      return {
        code,
        message: 'Turning mods on or off is disabled on this server.',
        isFeatureDisabled: false,
        isDisableDisabled: true,
        isBusy: false,
        isFingerprintMismatch: false,
        sourcesHref,
      };
    }
    if (isBusy) {
      return {
        code,
        message: 'Another mod change is already running. Wait for it to finish and try again.',
        isFeatureDisabled: false,
        isDisableDisabled: false,
        isBusy: true,
        isFingerprintMismatch: false,
        sourcesHref,
      };
    }
    if (isFingerprintMismatch) {
      return {
        code,
        message: 'Pack impact changed since you opened this update. Refresh updates and try again.',
        isFeatureDisabled: false,
        isDisableDisabled: false,
        isBusy: false,
        isFingerprintMismatch: true,
        sourcesHref,
      };
    }
    if (code === 'non_safe_confirm_required') {
      return {
        code,
        message: 'Some selected updates are not marked Safe. Allow non-safe updates to continue.',
        isFeatureDisabled: false,
        isDisableDisabled: false,
        isBusy: false,
        isFingerprintMismatch: false,
        sourcesHref,
      };
    }
    if (status === 403 || code === 'capability_required' || code === 'read_only_account') {
      return {
        code,
        message: 'Your account does not have permission for this mod change.',
        isFeatureDisabled: false,
        isDisableDisabled: false,
        isBusy: false,
        isFingerprintMismatch: false,
        sourcesHref,
      };
    }
    const serverMsg = cleanStr(json.message);
    if (serverMsg) {
      return {
        code,
        message: serverMsg,
        isFeatureDisabled: false,
        isDisableDisabled: false,
        isBusy: false,
        isFingerprintMismatch: false,
        sourcesHref,
      };
    }
  }
  const copy = errorText(err);
  return {
    message: `${copy.title} ${copy.detail}`,
    isFeatureDisabled: false,
    isDisableDisabled: false,
    isBusy: false,
    isFingerprintMismatch: false,
    sourcesHref,
  };
}

export { BANDS as UPDATE_BANDS };
