import { ApiError } from '../../api/client';
import type { WireSparkProfile, WireSparkProfiles, WireSparkTree } from '../../api/wire.gen';
import { hrefFor, type SparkView } from '../../app/pages';
import type { Tone } from '../../kit/Tag';
import type { WireSparkCompare } from './compareTypes';
import { stampLabel } from '../settings/whenLabels';
import { chunkAria, chunkHeading } from './boardView';

export const SPARK_CAPTURE_COMMAND = '/spark profiler start --timeout 60';
export const SPARK_MODRINTH_URL = 'https://modrinth.com/mod/spark';

export type SparkInstallStatus = {
  installed: boolean;
  text: string;
  modrinthUrl?: string;
};

/** Top status line saying whether Spark is installed (with version) or linking to Modrinth. */
export function sparkInstallStatus(
  spark?: { loaded?: boolean; version?: string | null } | null,
): SparkInstallStatus | null {
  if (!spark || typeof spark.loaded !== 'boolean') return null;
  if (spark.loaded) {
    const ver = cleanText(spark.version);
    return {
      installed: true,
      text: ver ? `Spark is installed (version ${ver})` : 'Spark is installed',
    };
  }
  return {
    installed: false,
    text: "Spark isn't installed. Install it to record lag profiles",
    modrinthUrl: SPARK_MODRINTH_URL,
  };
}
export const SPARK_ALPHA_BANNER =
  'This Spark workspace is still alpha. The numbers come straight from the profile, but some views are rough.';
export const SPARK_TREE_MAX_NODES = 250000;

export const SPARK_VIEW_CHIPS: ReadonlyArray<{ id: SparkView; label: string }> = [
  { id: 'findings', label: 'Findings' },
  { id: 'mods', label: 'Mods' },
  { id: 'timeline', label: 'Timeline' },
  { id: 'world', label: 'World' },
  { id: 'technical', label: 'Technical' },
  { id: 'compare', label: 'Compare' },
];

const NOT_REPORTED = 'Not reported';

function cleanText(value: unknown, fallback = ''): string {
  if (typeof value !== 'string') return fallback;
  const cleaned = value
    .replaceAll('\u2014', '-')
    .replaceAll('\u2013', '-')
    .trim();
  return cleaned || fallback;
}

function finiteNumber(value: unknown): number | null {
  if (typeof value === 'number') return Number.isFinite(value) ? value : null;
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
}

function formatNumber(value: number | null, digits = 1): string {
  if (value === null || !Number.isFinite(value)) return NOT_REPORTED;
  return value.toLocaleString('en-US', {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
  });
}

function formatInt(value: number | null): string {
  if (value === null || !Number.isFinite(value)) return NOT_REPORTED;
  return Math.round(value).toLocaleString('en-US');
}

function formatPct(value: number | null, digits = 1): string {
  if (value === null || !Number.isFinite(value)) return NOT_REPORTED;
  return `${value.toFixed(digits).replace(/.0+$/, '')}%`;
}

/** 52 for 52.0, 18.9 stays: the board writes whole numbers without a trailing .0. */
function trimZero(text: string): string {
  return text.replace(/.0+$/, '');
}

function formatDurationSec(seconds: number | null): string {
  if (seconds === null || !Number.isFinite(seconds) || seconds <= 0) return NOT_REPORTED;
  const total = Math.round(seconds);
  const mins = Math.floor(total / 60);
  const secs = total % 60;
  if (mins <= 0) return `${secs} s`;
  if (secs === 0) return `${mins} min`;
  return `${mins} min ${secs} s`;
}

function formatTimestamp(iso: string | null | undefined, timeZone?: string): string {
  if (!iso || typeof iso !== 'string') return NOT_REPORTED;
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return NOT_REPORTED;
  try {
    return new Intl.DateTimeFormat('en-US', {
      month: 'short',
      day: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
      ...(timeZone ? { timeZone } : {}),
    }).format(new Date(ms));
  } catch {
    return new Date(ms).toISOString().slice(0, 16).replace('T', ' ');
  }
}

function formatClock(iso: string | null | undefined, timeZone?: string): string {
  if (!iso || typeof iso !== 'string') return '';
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return '';
  try {
    return new Intl.DateTimeFormat('en-GB', {
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
      ...(timeZone ? { timeZone } : {}),
    }).format(new Date(ms));
  } catch {
    return new Date(ms).toISOString().slice(11, 16);
  }
}

function safeExternalUrl(raw: unknown): string | null {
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

function dimensionName(id: string): string {
  const leaf = id.includes(':') ? id.split(':').pop() ?? id : id;
  if (leaf === 'overworld') return 'Overworld';
  if (leaf === 'the_nether' || leaf === 'nether') return 'Nether';
  if (leaf === 'the_end' || leaf === 'end') return 'End';
  return leaf.replaceAll('_', ' ');
}

function entityLabel(id: string): string {
  const leaf = id.includes(':') ? id.split(':').pop() ?? id : id;
  return leaf.replaceAll('_', ' ');
}

function profileHowLabel(entry: WireSparkProfiles['profiles'][number]): string {
  if (entry.auto_captured) return 'Started on its own when tick time went over budget';
  if (entry.source_kind === 'spark_import') return 'Imported from spark.lucko.me';
  if (entry.source_kind === 'spark_upload') return 'Uploaded or saved profile';
  return cleanText(entry.source_kind, 'Saved profile');
}

function entryIsReady(entry: WireSparkProfiles['profiles'][number]): boolean {
  const status = (entry as { status?: unknown }).status;
  return status === undefined || status === 'ready';
}

export function pickDefaultSparkPath(index?: WireSparkProfiles): string {
  if (!index || !Array.isArray(index.profiles)) return '';
  const readyPaths = index.profiles.filter(entryIsReady).map((p) => p.source_path).filter(Boolean);
  return readyPaths[0] ?? '';
}

export function isProfileMissing(requested: string, index?: WireSparkProfiles): boolean {
  const clean = requested.trim();
  if (!clean || !index) return false;
  const known = (index.profiles ?? []).map((p) => p.source_path);
  return !known.includes(clean);
}

export function sparkIngestError(err: unknown): { message: string; isTurnedOff: boolean; sourcesHref: string } {
  const sourcesHref = hrefFor('settings', { panel: 'internet' });
  if (err instanceof ApiError) {
    let serverMessage = '';
    try {
      const parsed = JSON.parse(err.body) as { message?: unknown; error?: unknown };
      if (typeof parsed.message === 'string') serverMessage = cleanText(parsed.message);
    } catch {
      /* body is plain text or empty */
    }
    if (err.status === 403 && err.code === 'turned_off') {
      return {
        message: serverMessage || 'Internet lookups are turned off in Internet use.',
        isTurnedOff: true,
        sourcesHref,
      };
    }
    if (err.status === 403) {
      return {
        message: serverMessage || 'Your account cannot import or upload Spark profiles.',
        isTurnedOff: false,
        sourcesHref,
      };
    }
    if (err.status === 413 || err.code === 'too_large') {
      return {
        message: serverMessage || 'That .sparkprofile file is too large to upload.',
        isTurnedOff: false,
        sourcesHref,
      };
    }
    if (err.status === 422 || err.code === 'parse_failed') {
      return {
        message: serverMessage || 'WatchTower could not read that Spark profile.',
        isTurnedOff: false,
        sourcesHref,
      };
    }
    if (err.status === 400 && err.code === 'invalid_spark_url') {
      return {
        message: serverMessage || 'Enter a valid spark.lucko.me profile link.',
        isTurnedOff: false,
        sourcesHref,
      };
    }
    if (err.status === 404 || err.code === 'not_found') {
      return {
        message: serverMessage || 'That Spark profile was not found.',
        isTurnedOff: false,
        sourcesHref,
      };
    }
    return {
      message: serverMessage || 'WatchTower could not use that profile.',
      isTurnedOff: false,
      sourcesHref,
    };
  }
  return {
    message: err instanceof Error ? cleanText(err.message, 'WatchTower could not use that profile.') : 'WatchTower could not use that profile.',
    isTurnedOff: false,
    sourcesHref,
  };
}

export type SparkProfileListItem = {
  sourcePath: string;
  sourceFile: string;
  when: string;
  how: string;
  selected: boolean;
  ready: boolean;
  href: string;
};

export type SparkFactItem = { label: string; value: string };

export type SparkFindingRow = {
  id: string;
  tag: string;
  tone: Tone;
  title: string;
  detail: string;
  modId?: string;
  ruleId: string;
  evidenceLines: string[];
  limitations: string[];
  highlighted: boolean;
};

export type SparkRecommendationRow = {
  id: string;
  title: string;
  detail: string;
  why: string;
  actions: string[];
  reversibleActions: string[];
  limitations: string[];
  modId?: string;
  relatedFindingId?: string;
};

export type SparkSourceRow = {
  modId: string;
  name: string;
  attribution: string;
  pct: number;
  pctText: string;
  barWidthPct: number;
  methodCount: number;
  topLabel: string;
  isTop: boolean;
  isPlatform: boolean;
  highlighted: boolean;
};

export type SparkTreeRow = {
  id: string;
  depth: number;
  label: string;
  modId: string;
  pct: number;
  pctText: string;
  ownPctText: string;
  hasChildren: boolean;
  expanded: boolean;
  truncatedChildren: number;
};

export type SparkTimelineRow = {
  window: number;
  label: string;
  startAt: string;
  endAt: string;
  msptMedian: number;
  msptMax: number;
  tps: number;
  players: number;
  overBudget: boolean;
};

export type SparkWorldDimRow = {
  id: string;
  name: string;
  entities: number;
  entitiesText: string;
  sharePct: number;
  shareText: string;
  topEntitiesNote: string;
};

export type SparkChunkCell = {
  key: string;
  chunkX: number;
  chunkZ: number;
  totalEntities: number | null;
  hasData: boolean;
  overHotspotThreshold: boolean;
  intensity: number;
  selected: boolean;
  ariaLabel: string;
  heading: string;
  dimensionName: string;
  topType: string;
  topCount: number | null;
  blockRange: string;
  nearestPlayerText: string;
  entityBreakdown: Array<{ label: string; count: number }>;
};

export type SparkViewModel = {
  status: 'loading' | 'disabled' | 'empty' | 'missing' | 'ready';
  profiles: SparkProfileListItem[];
  readyProfileCount: number;
  selectedPath: string;
  headline: string;
  subline: string;
  gradeTag: { label: string; tone: Tone };
  viewerUrl: string | null;
  findings: {
    facts: SparkFactItem[];
    biggestCosts: Array<{ modId: string; name: string; pctText: string; topLabel: string }>;
    evidenceSummary: {
      whatHappened: string;
      whySaysThis: string;
      cannotProve: string;
      doThisNext: string;
    };
    items: SparkFindingRow[];
    recommendations: SparkRecommendationRow[];
  };
  mods: {
    metric: 'own' | 'involvement';
    sources: SparkSourceRow[];
    treeRows: SparkTreeRow[];
    treeTruncated: boolean;
    returnedNodes: number;
    caveats: string[];
  };
  timeline: {
    rows: SparkTimelineRow[];
    startLabel: string;
    endLabel: string;
    minMs: number;
    maxMs: number;
    ariaLabel: string;
  };
  world: {
    dimensionsTitle: 'Entities by dimension';
    dimensions: SparkWorldDimRow[];
    composition: {
      totalEntities: string;
      itemsText: string;
      xpText: string;
      chunksWithEntities: string;
    };
    chunkTitle: string;
    gridNote: string;
    cells: SparkChunkCell[];
    selectedChunk: SparkChunkCell | null;
  };
  technical: {
    rows: Array<{ label: string; value: string }>;
  };
};

function gradeTagFor(raw: string): { label: string; tone: Tone } {
  const g = raw.toLowerCase();
  if (g === 'critical' || g === 'danger' || g === 'error') return { label: 'Critical', tone: 'serious' };
  if (g === 'degraded' || g === 'warn' || g === 'warning') return { label: 'Needs attention', tone: 'needs' };
  if (g === 'good' || g === 'healthy' || g === 'ok') return { label: 'Healthy', tone: 'good' };
  return { label: 'Analyzed', tone: 'neutral' };
}

function findingSeverityTag(raw: string): { tag: string; tone: Tone; rank: number } {
  const s = raw.toLowerCase();
  if (s === 'critical' || s === 'high' || s === 'error') return { tag: 'Big', tone: 'serious', rank: 3 };
  if (s === 'warning' || s === 'warn') return { tag: 'Big', tone: 'needs', rank: 2 };
  return { tag: 'Some', tone: 'neutral', rank: 1 };
}

type TreeNodeLike = {
  id: string;
  class?: string;
  method?: string;
  mod_id?: string;
  involvement_pct?: number;
  own_pct?: number;
  truncated_children?: number;
  children?: TreeNodeLike[];
};

function flattenTreeNodes(
  tree: WireSparkTree | undefined,
  profileCallTree: WireSparkProfile['spark_profile']['call_tree'] | undefined,
  expandedTreeIds?: ReadonlySet<string> | Record<string, boolean>,
): { rows: SparkTreeRow[]; truncated: boolean; returnedNodes: number; caveats: string[] } {
  const isExpanded = (id: string, depth: number): boolean => {
    if (!expandedTreeIds) return depth < 4;
    if (expandedTreeIds instanceof Set) return expandedTreeIds.has(id);
    return Boolean((expandedTreeIds as Record<string, boolean>)[id]);
  };

  const legacyTree = tree as unknown as { nodes?: Array<Record<string, unknown>>; caveats?: unknown[] } | undefined;
  if (tree && !tree.tree && Array.isArray(legacyTree?.nodes)) {
    const caveats = Array.isArray(legacyTree.caveats)
      ? legacyTree.caveats.map((c) => cleanText(c)).filter(Boolean)
      : [];
    const rows: SparkTreeRow[] = legacyTree.nodes.map((n, i) => {
      const pct = finiteNumber(n.pct ?? n.involvement_pct) ?? 0;
      const own = finiteNumber(n.own_pct) ?? 0;
      const cls = cleanText(n.class);
      const method = cleanText(n.method);
      const label = cleanText(n.label) || (cls && method ? `${cls.split('.').pop()}.${method}` : `Node ${i + 1}`);
      return {
        id: cleanText(n.id, `node-${i}`),
        depth: 0,
        label,
        modId: cleanText(n.mod_id, 'unknown'),
        pct,
        pctText: formatPct(pct),
        ownPctText: formatPct(own),
        hasChildren: false,
        expanded: false,
        truncatedChildren: 0,
      };
    });
    return {
      rows,
      truncated: Boolean((tree as { truncated?: boolean }).truncated),
      returnedNodes: tree.returned_nodes ?? rows.length,
      caveats,
    };
  }

  const rootTree = tree?.tree ?? profileCallTree;
  const threads = rootTree?.threads ?? [];
  const selectedThread = threads.find((t) => t.selected) ?? threads[0];
  if (!selectedThread) {
    return {
      rows: [],
      truncated: Boolean(rootTree?.truncated),
      returnedNodes: tree?.returned_nodes ?? profileCallTree?.nodes_emitted ?? 0,
      caveats: [],
    };
  }

  const rows: SparkTreeRow[] = [];
  const threadOpen = isExpanded(selectedThread.id, 0);
  const threadChildren = (selectedThread.children ?? []) as unknown as TreeNodeLike[];
  rows.push({
    id: selectedThread.id,
    depth: 0,
    label: cleanText(selectedThread.name, 'Server thread'),
    modId: 'jvm',
    pct: finiteNumber(selectedThread.involvement_pct) ?? 100,
    pctText: formatPct(finiteNumber(selectedThread.involvement_pct) ?? 100),
    ownPctText: formatPct(finiteNumber(selectedThread.own_pct) ?? 0),
    hasChildren: threadChildren.length > 0,
    expanded: threadOpen,
    truncatedChildren: finiteNumber((selectedThread as { truncated_children?: unknown }).truncated_children) ?? 0,
  });

  const walk = (nodes: TreeNodeLike[], depth: number) => {
    for (const node of nodes) {
      const children = Array.isArray(node.children) ? node.children : [];
      const open = isExpanded(node.id, depth);
      const cls = cleanText(node.class);
      const shortCls = cls.includes('.') ? cls.split('.').pop() ?? cls : cls;
      const method = cleanText(node.method);
      const label = shortCls && method ? `${shortCls}.${method}` : cleanText(node.id, 'frame');
      const pct = finiteNumber(node.involvement_pct) ?? 0;
      const own = finiteNumber(node.own_pct) ?? 0;
      rows.push({
        id: node.id,
        depth,
        label,
        modId: cleanText(node.mod_id, 'unknown'),
        pct,
        pctText: formatPct(pct),
        ownPctText: formatPct(own),
        hasChildren: children.length > 0,
        expanded: open,
        truncatedChildren: finiteNumber(node.truncated_children) ?? 0,
      });
      if (children.length > 0 && open) {
        walk(children, depth + 1);
      }
    }
  };

  if (threadOpen && threadChildren.length > 0) {
    walk(threadChildren, 1);
  }

  return {
    rows,
    truncated: Boolean(tree?.tree?.truncated ?? (tree as { truncated?: boolean } | undefined)?.truncated ?? profileCallTree?.truncated),
    returnedNodes: tree?.returned_nodes ?? profileCallTree?.nodes_emitted ?? rows.length,
    caveats: [],
  };
}

export type BuildSparkViewInput = {
  index?: WireSparkProfiles;
  profile?: WireSparkProfile;
  tree?: WireSparkTree;
  requestedPath?: string;
  selectedPath: string;
  view: SparkView;
  sourceMetric: 'own' | 'involvement';
  selectedChunkKey?: string;
  findingFilter?: string;
  sourceFilter?: string;
  timeZone?: string;
  /** Running mods from /api/overview/meta; the Mods tile reads it (the profile carries no mod count). */
  modCount?: number | null;
  /** The moment "Today" means in the profile list. Tests pin it; the page leaves it out. */
  now?: Date;
  expandedTreeIds?: ReadonlySet<string> | Record<string, boolean>;
};

export function buildSparkView(input: BuildSparkViewInput): SparkViewModel {
  const { index, profile, tree, selectedPath, view, sourceMetric, selectedChunkKey, timeZone, expandedTreeIds } = input;
  const now = input.now ?? new Date();
  const rawProfiles = index?.profiles ?? [];
  const profileItems: SparkProfileListItem[] = rawProfiles.map((p) => ({
    sourcePath: p.source_path,
    sourceFile: cleanText(p.source_file, p.source_path),
    when: stampLabel(p.captured_at || p.mtime, now, timeZone, true) || formatTimestamp(p.captured_at || p.mtime, timeZone),
    how: profileHowLabel(p),
    selected: p.source_path === selectedPath,
    ready: entryIsReady(p),
    href: hrefFor('spark', { profile: p.source_path, view }),
  }));
  const readyProfileCount = profileItems.filter((p) => p.ready).length;

  const requested = input.requestedPath ?? selectedPath;
  let status: SparkViewModel['status'] = 'loading';
  if (index) {
    if (index.spark_enabled === false || index.enabled === false) status = 'disabled';
    else if (rawProfiles.length === 0) status = 'empty';
    else if (isProfileMissing(requested, index) || !selectedPath) status = 'missing';
    else status = 'ready';
  }

  const sp = profile?.spark_profile;
  const ctx = sp?.context;
  const verdict = sp?.verdict;
  const win = sp?.window;

  const durationText = formatDurationSec(finiteNumber(win?.duration_sec));
  const msptAvg = finiteNumber(ctx?.mspt_mean_1m);
  const tps1m = finiteNumber(ctx?.tps_1m);
  const playersNum = finiteNumber(ctx?.players);
  const entitiesNum = finiteNumber(ctx?.world_entities);

  const heapUsedMb = finiteNumber(ctx?.jvm_heap?.used_mb);
  const heapMaxMb = finiteNumber(ctx?.jvm_heap?.max_mb ?? ctx?.jvm_heap?.committed_mb);
  const heapText =
    heapUsedMb !== null && heapMaxMb !== null
      ? `${(heapUsedMb / 1024).toFixed(1)} of ${(heapMaxMb / 1024).toFixed(0)} GB`
      : heapUsedMb !== null
        ? `${(heapUsedMb / 1024).toFixed(1)} GB`
        : NOT_REPORTED;

  const headline = cleanText(verdict?.headline, sp ? 'Spark profile' : 'Select a Spark profile');
  const subline = cleanText(
    verdict?.summary,
    sp
      ? `${durationText} sampled. Average tick ${formatNumber(msptAvg)} ms with ${formatInt(playersNum)} players.`
      : 'Pick a capture from the list to inspect findings, mod shares, timeline, and world hotspots.',
  );
  const gradeTag = gradeTagFor(cleanText(verdict?.grade));
  const viewerUrl = safeExternalUrl(sp?.spark_viewer_url);

  // Findings view
  const facts: SparkFactItem[] = [
    { label: 'Length', value: durationText },
    { label: 'Tick time', value: msptAvg !== null ? `${trimZero(formatNumber(msptAvg))} ms avg` : NOT_REPORTED },
    { label: 'TPS', value: formatNumber(tps1m) },
    { label: 'Players', value: formatInt(playersNum) },
    { label: 'Heap', value: heapText },
    typeof input.modCount === 'number' && Number.isFinite(input.modCount)
      ? { label: 'Mods', value: formatInt(input.modCount) }
      : { label: 'Entities', value: formatInt(entitiesNum) },
  ];

  const rawRollups = sp?.source_rollups?.length ? sp.source_rollups : sp?.mod_rollups ?? [];
  const biggestCosts = rawRollups
    .slice()
    .sort((a, b) => (finiteNumber(b.own_pct) ?? 0) - (finiteNumber(a.own_pct) ?? 0))
    .slice(0, 3)
    .map((r) => ({
      modId: cleanText(r.mod_id, 'unknown'),
      name: cleanText(r.display_name, r.mod_id || 'Unknown'),
      pctText: formatPct(finiteNumber(r.own_pct ?? r.pct)),
      topLabel: cleanText(r.top_label),
    }));

  const ev = sp?.evidence_summary;
  const evidenceSummary = {
    whatHappened: cleanText(ev?.what_happened, NOT_REPORTED),
    whySaysThis: cleanText(ev?.why_watchtower_says_this, NOT_REPORTED),
    cannotProve: cleanText(ev?.what_this_cannot_prove, NOT_REPORTED),
    doThisNext: cleanText(ev?.do_this_next, NOT_REPORTED),
  };

  const findingItems: SparkFindingRow[] = (sp?.key_findings ?? [])
    .map((f) => {
      const sev = findingSeverityTag(cleanText(f.severity));
      const evidenceLines = (f.evidence ?? [])
        .map((item) => {
          const metric = cleanText(item.metric);
          const val = item.value !== undefined && item.value !== null ? String(item.value) : '';
          const unit = cleanText(item.unit);
          const textVal = cleanText(val);
          return [metric, textVal && unit ? `${textVal} ${unit}` : textVal].filter(Boolean).join(': ');
        })
        .filter(Boolean);
      return {
        id: cleanText(f.id, 'finding'),
        tag: sev.tag,
        tone: sev.tone,
        rank: sev.rank,
        title: cleanText(f.title, 'Profile finding'),
        detail: cleanText(f.detail, NOT_REPORTED),
        modId: cleanText(f.mod_id) || undefined,
        ruleId: cleanText(f.rule_id),
        evidenceLines,
        limitations: (f.limitations ?? []).map((l) => cleanText(l)).filter(Boolean),
        highlighted: Boolean(input.findingFilter && f.id === input.findingFilter),
      };
    })
    .sort((a, b) => b.rank - a.rank || a.id.localeCompare(b.id))
    .map(({ rank: _rank, ...rest }) => rest);

  const recommendations: SparkRecommendationRow[] = (sp?.recommendations ?? [])
    .slice()
    .sort((a, b) => (finiteNumber(a.priority) ?? 99) - (finiteNumber(b.priority) ?? 99))
    .map((r) => ({
      id: cleanText(r.id, 'rec'),
      title: cleanText(r.title, 'Recommendation'),
      detail: cleanText(r.detail, NOT_REPORTED),
      why: cleanText(r.why),
      actions: (r.actions ?? []).map((a) => cleanText(a)).filter(Boolean),
      reversibleActions: (r.reversible_actions ?? []).map((a) => cleanText(a)).filter(Boolean),
      limitations: (r.limitations ?? []).map((l) => cleanText(l)).filter(Boolean),
      modId: cleanText(r.mod_id) || undefined,
      relatedFindingId: cleanText(r.related_finding_id) || undefined,
    }));

  // Mods view
  const sortedRollups = rawRollups
    .map((r) => {
      const pctVal =
        sourceMetric === 'own'
          ? finiteNumber(r.own_pct ?? r.pct) ?? 0
          : finiteNumber(r.involvement_pct ?? r.pct) ?? 0;
      return {
        modId: cleanText(r.mod_id, 'unknown'),
        name: cleanText(r.display_name, r.mod_id || 'Unknown'),
        attribution: cleanText(r.attribution, 'mod'),
        pct: pctVal,
        methodCount: finiteNumber(r.method_count) ?? 0,
        topLabel: cleanText(r.top_label),
        isPlatform: Boolean((r as { platform_or_infrastructure?: boolean }).platform_or_infrastructure),
      };
    })
    .sort((a, b) => b.pct - a.pct || a.name.localeCompare(b.name));

  const maxSourcePct = Math.max(1, ...sortedRollups.map((s) => s.pct));
  const sources: SparkSourceRow[] = sortedRollups.map((s, idx) => ({
    modId: s.modId,
    name: s.name,
    attribution: s.attribution,
    pct: s.pct,
    pctText: formatPct(s.pct),
    barWidthPct: Math.min(100, Math.max(2, Math.round((s.pct / maxSourcePct) * 100))),
    methodCount: s.methodCount,
    topLabel: s.topLabel,
    isTop: idx === 0 && s.pct > 0,
    isPlatform: s.isPlatform,
    highlighted: Boolean(input.sourceFilter && s.modId === input.sourceFilter),
  }));

  const flattenedTree = flattenTreeNodes(tree, sp?.call_tree, expandedTreeIds);

  // Timeline view
  const timelineRows: SparkTimelineRow[] = (sp?.timeline ?? []).map((pt, idx) => {
    const msptMedian = finiteNumber(pt.mspt_median) ?? 0;
    const msptMax = finiteNumber(pt.mspt_max) ?? msptMedian;
    const clock = formatClock(pt.start_at, timeZone);
    return {
      window: finiteNumber(pt.window) ?? idx + 1,
      label: clock || `W${idx + 1}`,
      startAt: cleanText(pt.start_at),
      endAt: cleanText(pt.end_at),
      msptMedian,
      msptMax,
      tps: finiteNumber(pt.tps) ?? 0,
      players: finiteNumber(pt.players) ?? 0,
      overBudget: msptMedian > 50,
    };
  });
  const timelineValues = timelineRows.map((r) => r.msptMedian);
  const tlMin = timelineValues.length > 0 ? Math.min(...timelineValues) : 0;
  const tlMax = timelineValues.length > 0 ? Math.max(...timelineValues) : 0;
  const startLabel = timelineRows[0]?.label ?? NOT_REPORTED;
  const endLabel = timelineRows[timelineRows.length - 1]?.label ?? NOT_REPORTED;

  // World view (honest Entities by dimension + 9x9 hotspot grid)
  const dimensions: SparkWorldDimRow[] = (ctx?.worlds ?? []).map((w) => {
    const entities = finiteNumber(w.entities) ?? 0;
    const sharePct = finiteNumber(w.share_pct) ?? 0;
    const topNote = (w.top_entities ?? [])
      .slice(0, 3)
      .map((e) => `${formatInt(finiteNumber(e.count))} ${entityLabel(cleanText(e.id))}`)
      .join(', ');
    return {
      id: cleanText(w.id),
      name: dimensionName(cleanText(w.id, 'unknown')),
      entities,
      entitiesText: formatInt(entities),
      sharePct,
      shareText: formatPct(sharePct),
      topEntitiesNote: topNote || 'No entity breakdown recorded',
    };
  });

  const comp = ctx?.entity_composition;
  const conc = ctx?.entity_concentration;
  const hotspots = ctx?.entity_hotspots ?? [];
  const topHotspot = hotspots
    .slice()
    .sort((a, b) => (finiteNumber(b.total_entities) ?? 0) - (finiteNumber(a.total_entities) ?? 0))[0];

  const cells: SparkChunkCell[] = [];
  let selectedChunk: SparkChunkCell | null = null;
  const hotspotDim = topHotspot ? cleanText(topHotspot.dimension, 'minecraft:overworld') : 'minecraft:overworld';
  const hotspotDimName = dimensionName(hotspotDim);

  if (topHotspot) {
    const cx0 = (finiteNumber(topHotspot.chunk_x) ?? 0) - 4;
    const cz0 = (finiteNumber(topHotspot.chunk_z) ?? 0) - 4;
    const hotspotByCoord = new Map<string, (typeof hotspots)[number]>();
    for (const h of hotspots) {
      if (cleanText(h.dimension) === hotspotDim) {
        hotspotByCoord.set(`${h.chunk_x},${h.chunk_z}`, h);
      }
    }
    const maxEntities = Math.max(1, finiteNumber(topHotspot.total_entities) ?? 1);
    const defaultKey = `${topHotspot.chunk_x},${topHotspot.chunk_z}`;
    const targetKey = selectedChunkKey || defaultKey;

    for (let dz = 0; dz < 9; dz += 1) {
      for (let dx = 0; dx < 9; dx += 1) {
        const chunkX = cx0 + dx;
        const chunkZ = cz0 + dz;
        const key = `${chunkX},${chunkZ}`;
        const match = hotspotByCoord.get(key);
        const total = match ? finiteNumber(match.total_entities) : null;
        const hasData = match !== undefined && total !== null;
        const selected = key === targetKey;
        const bxMin = match ? finiteNumber(match.block_x_min) ?? chunkX * 16 : chunkX * 16;
        const bxMax = match ? finiteNumber(match.block_x_max) ?? chunkX * 16 + 15 : chunkX * 16 + 15;
        const bzMin = match ? finiteNumber(match.block_z_min) ?? chunkZ * 16 : chunkZ * 16;
        const bzMax = match ? finiteNumber(match.block_z_max) ?? chunkZ * 16 + 15 : chunkZ * 16 + 15;
        const nearestDist = match ? finiteNumber(match.nearest_player_chunk_distance) : null;
        const sameDimPlayers = match ? finiteNumber(match.same_dimension_players) : null;
        const nearestPlayerText =
          nearestDist !== null
            ? `${Math.round(nearestDist)} chunks from nearest player`
            : sameDimPlayers === 0
              ? 'No players in this dimension'
              : NOT_REPORTED;
        const cell: SparkChunkCell = {
          key,
          chunkX,
          chunkZ,
          totalEntities: total,
          hasData,
          overHotspotThreshold: total !== null && total > 500,
          intensity: total !== null ? Math.min(1, Math.max(0.15, total / maxEntities)) : 0,
          selected,
          ariaLabel: chunkAria(chunkX, chunkZ, hasData ? total : null),
          heading: chunkHeading(chunkX, chunkZ, hasData ? total : null),
          dimensionName: hotspotDimName,
          topType: match ? entityLabel(cleanText(match.top_type, 'entity')) : 'None recorded',
          topCount: match ? finiteNumber(match.top_count) : null,
          blockRange: `x ${bxMin} to ${bxMax}, z ${bzMin} to ${bzMax}`,
          nearestPlayerText,
          entityBreakdown: (match?.entity_counts ?? []).map((e) => ({
            label: entityLabel(cleanText(e.id, 'entity')),
            count: finiteNumber(e.count) ?? 0,
          })),
        };
        cells.push(cell);
        if (selected) selectedChunk = cell;
      }
    }
    if (!selectedChunk) {
      selectedChunk = cells.find((c) => c.key === defaultKey) ?? cells[0] ?? null;
    }
  }

  // Technical view
  const sys = sp?.system;
  const gcEntries = Object.entries(sys?.gc?.collectors ?? {}).map(([name, info]) => {
    const avgMs = finiteNumber(info?.avg_time_ms);
    const cols = finiteNumber(info?.collections);
    return `${name}: ${formatInt(cols)} runs, ${formatNumber(avgMs)} ms avg`;
  });
  const propEntries = Object.entries(sp?.capture?.selected_server_properties ?? {}).map(
    ([k, v]) => `${k}=${String(v)}`,
  );

  const loaderRaw = cleanText(sp?.platform?.loader).toLowerCase();
  const loaderLabel =
    loaderRaw === 'neoforge' ? 'NeoForge' : loaderRaw === 'forge' ? 'Forge' : loaderRaw === 'fabric' ? 'Fabric' : loaderRaw ? cleanText(sp?.platform?.loader) : 'Loader';
  const young = sys?.gc?.collectors ? Object.entries(sys.gc.collectors).find(([n]) => /young/i.test(n)) : undefined;
  const old = sys?.gc?.collectors ? Object.entries(sys.gc.collectors).find(([n]) => /old/i.test(n)) : undefined;
  const gcFamily = Object.keys(sys?.gc?.collectors ?? {})[0]?.match(/^(G1|ZGC|Shenandoah|Parallel|Serial)/i)?.[1];
  const youngPauses = finiteNumber(young?.[1]?.collections);
  const oldPauses = finiteNumber(old?.[1]?.collections);
  const gcRow =
    gcFamily && youngPauses !== null
      ? `${gcFamily}, ${formatInt(youngPauses)} young pauses, ${formatInt(oldPauses ?? 0)} full`
      : gcEntries.length > 0
        ? gcEntries.join(' | ')
        : NOT_REPORTED;
  const pauseAvg = finiteNumber(young?.[1]?.avg_time_ms);
  const procCpu = finiteNumber(sys?.cpu?.process_1m);
  const hostCpu = finiteNumber(sys?.cpu?.system_1m);
  const cpuParts = [procCpu !== null ? `process ${formatPct(procCpu)}` : '', hostCpu !== null ? `whole host ${formatPct(hostCpu)}` : ''].filter(Boolean);
  const engineRaw = cleanText(sp?.platform?.engine);
  const intervalUs = finiteNumber(win?.sample_interval_us);
  const intervalMs = intervalUs !== null && intervalUs > 0 ? intervalUs / 1000 : null;
  const samplerParts = [engineRaw.replace(/-profiler$/i, ''), intervalMs !== null ? `every ${trimZero(formatNumber(intervalMs))} ms` : ''].filter(Boolean);
  const heapGbUsed = heapUsedMb !== null ? (heapUsedMb / 1024).toFixed(1) : null;
  const heapGbMax = heapMaxMb !== null ? (heapMaxMb / 1024).toFixed(0) : null;

  // The first nine rows follow DeskSpark's Technical view; the rows after them are ones the board does not draw.
  const techRows: Array<{ label: string; value: string }> = [
    { label: 'Minecraft', value: cleanText(sp?.platform?.minecraft, NOT_REPORTED) },
    { label: loaderLabel, value: cleanText(sp?.platform?.loader_version, NOT_REPORTED) },
    {
      label: 'Java',
      value: sys?.java?.version
        ? `${cleanText(sys.java.version)}${sys.java.vendor ? `, ${cleanText(sys.java.vendor)}` : ''}`
        : NOT_REPORTED,
    },
    {
      label: 'Heap',
      value: heapGbUsed !== null ? (heapGbMax !== null ? `${heapGbUsed} GB used of ${heapGbMax} GB` : `${heapGbUsed} GB used`) : NOT_REPORTED,
    },
    { label: 'Garbage collector', value: gcRow },
    { label: 'GC pause', value: pauseAvg !== null ? `${trimZero(formatNumber(pauseAvg))} ms avg` : NOT_REPORTED },
    { label: 'CPU', value: cpuParts.length > 0 ? cpuParts.join(', ') : NOT_REPORTED },
    { label: 'Sampler', value: samplerParts.length > 0 ? samplerParts.join(', ') : NOT_REPORTED },
    {
      label: 'Threads sampled',
      value: sp?.threads_analyzed?.length ? sp.threads_analyzed.map((t) => cleanText(t)).join(', ') : NOT_REPORTED,
    },
    {
      label: 'Host memory',
      value:
        finiteNumber(sys?.memory?.physical_total_gb) && (finiteNumber(sys?.memory?.physical_total_gb) ?? 0) > 0
          ? `${formatNumber(finiteNumber(sys?.memory?.physical_used_gb))} of ${formatNumber(finiteNumber(sys?.memory?.physical_total_gb), 0)} GB`
          : NOT_REPORTED,
    },
    {
      label: 'Processor',
      value: (() => {
        const model = cleanText(sys?.cpu?.model);
        if (!model) return NOT_REPORTED;
        const threads = finiteNumber(sys?.cpu?.threads);
        return threads !== null && threads > 0 ? `${model} (${formatInt(threads)} threads)` : model;
      })(),
    },
    {
      label: 'Operating system',
      value: (() => {
        const name = cleanText(sys?.os?.name);
        if (!name) return NOT_REPORTED;
        const version = cleanText(sys?.os?.version);
        const arch = cleanText(sys?.os?.arch);
        const base = [name, version].filter(Boolean).join(' ');
        return arch ? `${base} (${arch})` : base;
      })(),
    },
    { label: 'JVM flags', value: cleanText(sys?.java?.vm_args, NOT_REPORTED) },
    {
      label: 'Server properties',
      value: propEntries.length > 0 ? propEntries.join(', ') : NOT_REPORTED,
    },
  ];

  return {
    status,
    profiles: profileItems,
    readyProfileCount,
    selectedPath,
    headline,
    subline,
    gradeTag,
    viewerUrl,
    findings: {
      facts,
      biggestCosts,
      evidenceSummary,
      items: findingItems,
      recommendations,
    },
    mods: {
      metric: sourceMetric,
      sources,
      treeRows: flattenedTree.rows,
      treeTruncated: flattenedTree.truncated,
      returnedNodes: flattenedTree.returnedNodes,
      caveats: flattenedTree.caveats,
    },
    timeline: {
      rows: timelineRows,
      startLabel,
      endLabel,
      minMs: tlMin,
      maxMs: tlMax,
      ariaLabel:
        timelineRows.length > 0
          ? `Tick time while profiling from ${startLabel} to ${endLabel}, between ${tlMin.toFixed(1)} and ${tlMax.toFixed(1)} ms.`
          : 'No timeline windows recorded in this profile.',
    },
    world: {
      dimensionsTitle: 'Entities by dimension',
      dimensions,
      composition: {
        totalEntities: formatInt(finiteNumber(comp?.total_entities ?? ctx?.world_entities)),
        itemsText:
          finiteNumber(comp?.items) !== null
            ? `${formatInt(finiteNumber(comp?.items))} (${formatPct(finiteNumber(comp?.item_share_pct))})`
            : NOT_REPORTED,
        xpText:
          finiteNumber(comp?.xp_orbs) !== null
            ? `${formatInt(finiteNumber(comp?.xp_orbs))} (${formatPct(finiteNumber(comp?.xp_share_pct))})`
            : NOT_REPORTED,
        chunksWithEntities: formatInt(finiteNumber(conc?.chunks_with_entities)),
      },
      chunkTitle: `Entities per chunk, ${hotspotDimName}`,
      gridNote: topHotspot
        ? 'The 81 chunks around the busiest one. Click a square for its numbers. Only chunks Spark listed show a count.'
        : 'No chunk hotspot coordinates were recorded in this profile.',
      cells,
      selectedChunk,
    },
    technical: {
      rows: techRows,
    },
  };
}

export type SparkCompareViewModel = {
  ready: boolean;
  compatible: boolean;
  compatibilityStatus: string;
  compatibilityTone: Tone;
  warnings: string[];
  baselineLabel: string;
  targetLabel: string;
  metricDeltas: Array<{
    id: 'tps' | 'mspt_p95_ms' | 'players' | 'entities';
    label: string;
    baselineText: string;
    targetText: string;
    deltaText: string;
    tone: Tone;
  }>;
  sourceDeltas: Array<{
    sourceId: string;
    baselineText: string;
    targetText: string;
    deltaText: string;
    absDelta: number;
    tone: Tone;
  }>;
  configDeltas: Array<{
    key: string;
    baselineText: string;
    targetText: string;
  }>;
};

function shortFileFromPath(p: string | undefined): string {
  if (!p) return NOT_REPORTED;
  const clean = p.replaceAll('\\', '/');
  return clean.split('/').pop() || clean;
}

function signedDelta(delta: number, digits: number, unit = ''): string {
  if (!Number.isFinite(delta)) return NOT_REPORTED;
  const sign = delta > 0 ? '+' : '';
  return `${sign}${delta.toFixed(digits)}${unit}`;
}

export function buildSparkCompareView(compare?: WireSparkCompare, timeZone?: string): SparkCompareViewModel {
  if (!compare) {
    return {
      ready: false,
      compatible: true,
      compatibilityStatus: 'Pick a baseline profile to compare',
      compatibilityTone: 'neutral',
      warnings: [],
      baselineLabel: NOT_REPORTED,
      targetLabel: NOT_REPORTED,
      metricDeltas: [],
      sourceDeltas: [],
      configDeltas: [],
    };
  }

  const warnings = (compare.warnings ?? []).map((w) => cleanText(w)).filter(Boolean);
  const compatible = Boolean(compare.compatible);
  const compatibilityStatus = !compatible
    ? 'Not comparable'
    : warnings.length > 0
      ? 'Compatible with caveats'
      : 'Compatible';
  const compatibilityTone: Tone = !compatible ? 'serious' : warnings.length > 0 ? 'needs' : 'good';

  const baseWhen = formatTimestamp(compare.baseline?.captured_at, timeZone);
  const targWhen = formatTimestamp(compare.target?.captured_at, timeZone);
  const baselineLabel = `${shortFileFromPath(compare.baseline?.source_path)} (${baseWhen})`;
  const targetLabel = `${shortFileFromPath(compare.target?.source_path)} (${targWhen})`;

  const d = compare.deltas;
  const tpsTone = (val: number): Tone => (val <= -0.5 ? 'serious' : val >= 0.3 ? 'good' : 'neutral');
  const msptTone = (val: number): Tone => (val >= 5 ? 'serious' : val >= 1.5 ? 'needs' : val <= -2 ? 'good' : 'neutral');
  const entTone = (val: number): Tone => (val >= 1000 ? 'needs' : val <= -500 ? 'good' : 'neutral');

  const metricDeltas: SparkCompareViewModel['metricDeltas'] = [
    {
      id: 'tps',
      label: 'TPS (1m)',
      baselineText: formatNumber(finiteNumber(d?.tps?.baseline), 2),
      targetText: formatNumber(finiteNumber(d?.tps?.target), 2),
      deltaText: signedDelta(d?.tps?.delta ?? NaN, 2),
      tone: tpsTone(d?.tps?.delta ?? 0),
    },
    {
      id: 'mspt_p95_ms',
      label: 'Tick time (p95)',
      baselineText: `${formatNumber(finiteNumber(d?.mspt_p95_ms?.baseline), 2)} ms`,
      targetText: `${formatNumber(finiteNumber(d?.mspt_p95_ms?.target), 2)} ms`,
      deltaText: signedDelta(d?.mspt_p95_ms?.delta ?? NaN, 2, ' ms'),
      tone: msptTone(d?.mspt_p95_ms?.delta ?? 0),
    },
    {
      id: 'players',
      label: 'Players',
      baselineText: formatInt(finiteNumber(d?.players?.baseline)),
      targetText: formatInt(finiteNumber(d?.players?.target)),
      deltaText: signedDelta(d?.players?.delta ?? NaN, 0),
      tone: 'neutral',
    },
    {
      id: 'entities',
      label: 'Entities',
      baselineText: formatInt(finiteNumber(d?.entities?.baseline)),
      targetText: formatInt(finiteNumber(d?.entities?.target)),
      deltaText: signedDelta(d?.entities?.delta ?? NaN, 0),
      tone: entTone(d?.entities?.delta ?? 0),
    },
  ];

  const sourceDeltas = (compare.source_deltas ?? [])
    .slice()
    .sort((a, b) => Math.abs(b.delta_own_pct) - Math.abs(a.delta_own_pct))
    .slice(0, 15)
    .map((row) => ({
      sourceId: cleanText(row.source_id, 'unknown'),
      baselineText: formatPct(finiteNumber(row.baseline_own_pct)),
      targetText: formatPct(finiteNumber(row.target_own_pct)),
      deltaText: signedDelta(row.delta_own_pct, 1, '%'),
      absDelta: Math.abs(row.delta_own_pct),
      tone: (row.delta_own_pct >= 3 ? 'needs' : row.delta_own_pct <= -3 ? 'good' : 'neutral') as Tone,
    }));

  const configDeltas = (compare.config_deltas ?? []).map((row) => ({
    key: cleanText(row.key, 'setting'),
    baselineText: cleanText(row.baseline, NOT_REPORTED),
    targetText: cleanText(row.target, NOT_REPORTED),
  }));

  return {
    ready: true,
    compatible,
    compatibilityStatus,
    compatibilityTone,
    warnings,
    baselineLabel,
    targetLabel,
    metricDeltas,
    sourceDeltas,
    configDeltas,
  };
}
