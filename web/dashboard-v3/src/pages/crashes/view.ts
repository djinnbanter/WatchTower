import { ApiError } from '../../api/client';
import type {
  WireCrashes,
  WireCrashesAcks,
  WireCrashesContext,
} from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { errorText } from '../../kit/format';
import { formatVital } from '../../kit/vitalFormat';

export type CrashKind = 'all' | 'mod' | 'hang' | 'mem' | 'host' | 'start' | 'other';
export type CrashSort = 'newest' | 'oldest' | 'often' | 'kind' | 'down';
export type CrashCardTag = 'Mod' | 'Hang' | 'Memory' | 'Killed' | 'Start' | 'Crash';

export type CrashOccurrence = {
  file: string;
  time?: string;
  acknowledged: boolean;
  pageFile?: string;
  exception?: string;
  /** The member's own title, so a repeat sentence can name the cause without the newest member's wording. */
  title?: string;
  /** Watchdog limit in ms for a server hang member (CrashFingerprintGrouper.java:529, copied from the crash row). */
  watchdogMs?: number;
};

export type CrashReportRow = {
  file: string;
  time?: string;
  pageFile?: string;
  acknowledged: boolean;
  bootLabel: string;
};

export type CrashGroupCard = {
  fingerprint: string;
  tag: CrashCardTag;
  failureKind: string;
  title: string;
  cause: string;
  confidenceLabel: string;
  modLabel: string;
  modId?: string;
  installedJar?: string;
  targetVersion?: string;
  culpritClass?: string;
  doThis?: string;
  then: { text: string; href?: string }[];
  facts: { label: string; value: string }[];
  ruleLine?: string;
  ruleSummary?: string;
  category?: string;
  plainEnglish?: string;
  leadFile: string;
  /** The HTML report file beside the lead crash text, as the server names it. Absent until the server writes one. */
  leadPageFile?: string;
  memberFiles: string[];
  count: number;
  unreviewed: number;
  reviewed: boolean;
  reviewedBy?: string;
  reviewedAt?: string;
  /** Set when some reports were reviewed and a newer one is not: who reviewed and when. */
  cameBack?: { by?: string; at?: string };
  /** Longest tick of the lead report in ms, for the freeze timeline. */
  watchdogMs?: number;
  firstAt?: string;
  lastAt?: string;
  occurrences: CrashOccurrence[];
  stackText: string;
  preCrashVitals: { label: string; value: string }[];
};

export type CrashHistoryFilters = {
  q: string;
  kind: CrashKind;
  mod: string;
  status: 'any' | 'open' | 'reviewed';
  sort: CrashSort;
};

type StackFrame = string | { class?: string; method?: string; raw?: string; mod_id?: string; source?: string };
type Group = WireCrashes['groups'][number];
type Member = Group['members'][number] & {
  stack_frames?: StackFrame[];
  mod_file?: string;
};

type AckMeta = {
  by?: string;
  at?: string;
  category?: string;
  plainEnglish?: string;
};

const RULE_WORDS: Record<string, string> = {
  builtin: 'built-in',
  official: 'official',
};

const FAILURE_KIND_LABELS: Record<string, string> = {
  mod_runtime: 'Mod crash',
  host_resource: 'Host resource',
  watchdog_pregen: 'Server tick hang during pregen',
  watchdog: 'Server tick hang',
  external_kill: 'Killed by host',
};

/** Failure kinds where the server never finished starting (CrashClassifier.java:33-55). */
const START_FAILURE_KINDS = /^(mod_load_|platform_mismatch$|env_lock$|world_nbt_corrupt$|loader$)/;

const NOT_A_MOD_CLASS =
  /^(java|jdk|sun|net\.minecraft|net\.neoforged|cpw\.mods|org\.spongepowered|com\.mojang|io\.netty|com\.google|it\.unimi\.dsi\.fastutil|org\.apache|org\.slf4j|com\.electronwill|org\.objectweb\.asm)\./;
const NOT_A_MOD_ID = new Set(['', 'minecraft', 'neoforge', 'forge', 'java']);

export const NEEDS_CRASH_COPY = (n: number): string =>
  n <= 0 ? 'No crash needs you.' : n === 1 ? '1 crash needs you.' : `${n} crashes need you.`;

export function crashHeadingCopy(groups: number, reports: number): string {
  if (groups <= 0) return 'No crash needs you.';
  if (groups === 1) {
    return reports > 1 ? `1 crash, happened ${reports} times` : '1 crash needs you.';
  }
  return reports > groups ? `${groups} crashes, happened ${reports} times` : `${groups} crashes need you.`;
}

function formatClock(ms: number, tz: string): string {
  try {
    return new Intl.DateTimeFormat('en-GB', {
      timeZone: tz,
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    }).format(new Date(ms));
  } catch {
    return new Intl.DateTimeFormat('en-GB', {
      timeZone: 'UTC',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    }).format(new Date(ms));
  }
}

/**
 * Every report file in a crash group, newest first, with its timestamp and which recorded server boot it occurred in.
 */
export function crashReportRows(
  card: Pick<CrashGroupCard, 'occurrences' | 'leadFile' | 'leadPageFile' | 'lastAt' | 'reviewed'>,
  events: ReadonlyArray<{ time: string; type: string }> = [],
  tz = 'UTC',
): CrashReportRow[] {
  const startsMs = events
    .filter((e) => e.type === 'server_start')
    .map((e) => Date.parse(e.time))
    .filter((ms) => Number.isFinite(ms))
    .sort((a, b) => a - b);

  const source =
    card.occurrences.length > 0
      ? card.occurrences
      : card.leadFile
        ? [{ file: card.leadFile, time: card.lastAt, acknowledged: card.reviewed, pageFile: card.leadPageFile }]
        : [];

  return [...source]
    .sort((a, b) => compareTimeDesc(a.time, b.time))
    .map((o) => {
      const occMs = o.time ? Date.parse(o.time) : Number.NaN;
      let bootLabel = 'Boot time unknown';
      if (Number.isFinite(occMs)) {
        if (startsMs.length === 0) {
          bootLabel = 'No startup log recorded';
        } else {
          let matchedIdx = -1;
          for (let i = 0; i < startsMs.length; i++) {
            if (startsMs[i]! <= occMs) {
              matchedIdx = i;
            } else {
              break;
            }
          }
          if (matchedIdx >= 0) {
            bootLabel = `Boot #${matchedIdx + 1} (${formatClock(startsMs[matchedIdx]!, tz)})`;
          } else {
            bootLabel = 'Before first recorded boot';
          }
        }
      }
      return {
        file: o.file,
        time: o.time,
        pageFile: o.pageFile,
        acknowledged: o.acknowledged,
        bootLabel,
      };
    });
}

export function bareCrashFile(file: string | null | undefined): string {
  if (!file) return '';
  const clean = file.replace(/\\/g, '/').trim();
  return clean.startsWith('crash-reports/') ? clean.slice('crash-reports/'.length) : clean;
}

export function isCrashAcked(
  acks: Record<string, unknown> | null | undefined,
  file: string,
): boolean {
  if (!acks || !file) return false;
  const bare = bareCrashFile(file);
  return (
    Object.hasOwn(acks, bare) ||
    Object.hasOwn(acks, `crash-reports/${bare}`) ||
    Object.hasOwn(acks, file)
  );
}

function readAckEntry(raw: unknown): AckMeta {
  if (!raw || typeof raw !== 'object') return {};
  const rec = raw as Record<string, unknown>;
  let at: string | undefined;
  for (const k of ['acked_at', 'ackedAt', 'at']) {
    if (typeof rec[k] === 'string' && rec[k]) {
      at = rec[k] as string;
      break;
    }
  }
  const by = typeof rec.by === 'string' && rec.by.trim() ? rec.by.trim() : undefined;
  const category = typeof rec.category === 'string' && rec.category.trim() ? rec.category.trim() : undefined;
  const plainEnglish =
    typeof rec.plain_english === 'string' && rec.plain_english.trim() ? rec.plain_english.trim() : undefined;
  return { by, at, category, plainEnglish };
}

function ackMetaForFiles(
  acks: Record<string, unknown> | undefined,
  files: string[],
): AckMeta {
  if (!acks) return {};
  let best: AckMeta = {};
  for (const file of files) {
    const bare = bareCrashFile(file);
    for (const key of [bare, `crash-reports/${bare}`, file]) {
      if (!Object.hasOwn(acks, key)) continue;
      const meta = readAckEntry(acks[key]);
      if (!best.at || (meta.at && meta.at > best.at)) {
        best = meta;
      } else if (!best.by && meta.by) {
        best = { ...best, by: meta.by };
      }
    }
  }
  return best;
}

function compareTimeDesc(a?: string, b?: string): number {
  const sa = a ?? '';
  const sb = b ?? '';
  const ta = sa ? Date.parse(sa) : Number.NaN;
  const tb = sb ? Date.parse(sb) : Number.NaN;
  const va = Number.isFinite(ta);
  const vb = Number.isFinite(tb);
  if (va && vb && ta !== tb) return tb - ta;
  if (va !== vb) return vb ? 1 : -1;
  if (sa && !sb) return -1;
  if (!sa && sb) return 1;
  return sb.localeCompare(sa);
}

function frameText(f: unknown): string {
  if (typeof f === 'string') return f;
  if (!f || typeof f !== 'object') return '';
  const r = f as Record<string, unknown>;
  for (const v of [r.method, r.raw, r.class]) {
    if (typeof v === 'string' && v.trim()) return v;
  }
  return '';
}

const JAVA_CLASS_RE = /^[a-z_][a-z0-9_]*(\.[a-zA-Z_$][a-zA-Z0-9_$]*)+$/;

function frameClass(f: unknown): string {
  if (typeof f === 'object' && f !== null) {
    const cls = (f as { class?: unknown }).class;
    if (typeof cls === 'string' && JAVA_CLASS_RE.test(cls.trim())) return cls.trim();
  }
  let raw = frameText(f).trim().replace(/^at\s+/, '');
  raw = raw.slice(raw.lastIndexOf('/') + 1).replace(/\(.*$/, '');
  const dot = raw.lastIndexOf('.');
  const candidate = dot > 0 ? raw.slice(0, dot) : raw;
  return JAVA_CLASS_RE.test(candidate) ? candidate : '';
}

function frameModId(f: unknown): string {
  if (typeof f === 'object' && f !== null) {
    const id = (f as { mod_id?: unknown }).mod_id;
    if (typeof id === 'string' && id.trim()) return id.trim().toLowerCase();
  }
  const m = frameText(f).match(/TRANSFORMER\/([a-z0-9_]+)@/i);
  return m ? m[1]!.toLowerCase() : '';
}

export function culpritClassFromFrames(frames: unknown[]): string | null {
  let firstUsable: string | null = null;
  for (const f of frames) {
    const cls = frameClass(f);
    if (!cls || NOT_A_MOD_CLASS.test(cls)) continue;
    if (!NOT_A_MOD_ID.has(frameModId(f))) return cls;
    if (firstUsable === null) firstUsable = cls;
  }
  return firstUsable;
}

export function culpritClassFromStackText(stackText: string): string | null {
  if (!stackText.trim()) return null;
  const lines = stackText
    .split('\n')
    .map((l) => l.trim())
    .filter((l) => l.startsWith('at '));
  return culpritClassFromFrames(lines);
}

function jarKey(jarPath: string): string {
  const outer = jarPath.split('!')[0] ?? jarPath;
  const normalized = outer.replace(/\\/g, '/');
  return (normalized.split('/').pop() ?? normalized).toLowerCase();
}

export function formatFindClassResult(
  res: unknown,
  installedJar?: string,
): { text: string; waiting: boolean } {
  if (!res || typeof res !== 'object') {
    return { text: "Couldn't check the jar.", waiting: false };
  }
  const r = res as { state?: unknown; message?: unknown; error?: unknown; matches?: unknown };
  const msg = typeof r.message === 'string' && r.message.trim() ? r.message.trim() : '';
  if (r.state === 'building') {
    return {
      text: msg || 'Still reading the mod jars. Try again in a few seconds.',
      waiting: true,
    };
  }
  if (r.state === 'skipped') {
    const err = typeof r.error === 'string' && r.error.trim() ? r.error.trim() : '';
    return {
      text: err || msg || 'Mod jar indexing is turned off on this server.',
      waiting: false,
    };
  }
  const matches = Array.isArray(r.matches) ? r.matches : [];
  const base =
    msg ||
    (matches.length === 0
      ? 'Not found in installed mod jars.'
      : matches.length === 1
        ? 'Found in 1 mod jar.'
        : `Found in ${matches.length} mod jars.`);
  const installed = installedJar ? jarKey(installedJar.trim()) : '';
  if (!matches.length || !installed) {
    return { text: base, waiting: false };
  }
  const among = matches.some((m) => {
    if (!m || typeof m !== 'object') return false;
    const jar = (m as { jar?: unknown }).jar;
    return typeof jar === 'string' && jarKey(jar) === installed;
  });
  return {
    text: `${base} The installed jar is ${among ? 'one of them' : 'not one of them'}.`,
    waiting: false,
  };
}

export function findClassErrorText(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.status === 429) return 'Too many jar checks right now. Wait a minute and try again.';
    if (err.status === 403) return "Your role can't check mod jars.";
    if (err.body) {
      try {
        const parsed = JSON.parse(err.body) as { error?: unknown; message?: unknown };
        if (typeof parsed.message === 'string' && parsed.message.trim()) return parsed.message.trim();
        if (typeof parsed.error === 'string' && parsed.error.trim()) return parsed.error.trim();
      } catch {
        // Ignore non-JSON body and fall through.
      }
    }
    if (err.status === 0) {
      const copy = errorText(err);
      return `${copy.title} ${copy.detail}`;
    }
  }
  return "Couldn't check the jar.";
}

function classifyTag(
  failureKind: string,
  category: string | undefined,
  filters: string[],
  exception: string | undefined,
): CrashCardTag {
  const fk = failureKind.toLowerCase();
  const cat = (category ?? '').toLowerCase();
  const exc = (exception ?? '').toLowerCase();
  if (fk.includes('external_kill') || cat === 'external_kill' || filters.includes('host')) return 'Killed';
  if (cat === 'memory' || filters.includes('mem') || exc.includes('outofmemoryerror')) return 'Memory';
  if (fk.includes('watchdog') || fk.includes('hang') || cat === 'watchdog' || filters.includes('hang')) return 'Hang';
  if (START_FAILURE_KINDS.test(fk)) return 'Start';
  if (fk.includes('mod') || cat === 'mod_runtime' || filters.includes('mod')) return 'Mod';
  if (fk.includes('host')) return 'Killed';
  return 'Crash';
}

function crashKindBucket(tag: CrashCardTag): Exclude<CrashKind, 'all'> | 'other' {
  if (tag === 'Mod') return 'mod';
  if (tag === 'Hang') return 'hang';
  if (tag === 'Memory') return 'mem';
  if (tag === 'Killed') return 'host';
  if (tag === 'Start') return 'start';
  return 'other';
}

function formatRuleLine(ruleId?: string, ruleSource?: string, matchedPackId?: string): string | undefined {
  if (!ruleId || !ruleId.trim()) return undefined;
  const rawSource = ruleSource?.trim() || matchedPackId?.trim() || '';
  const word = (rawSource && RULE_WORDS[rawSource]) || rawSource || 'built-in';
  return `from rule ${ruleId.trim()} (${word})`;
}

function failureKindDisplay(failureKind: string, chipLabel?: string): string {
  if (chipLabel && chipLabel.trim()) return chipLabel.trim();
  if (!failureKind) return 'Not reported';
  return FAILURE_KIND_LABELS[failureKind] ?? failureKind.replace(/_/g, ' ');
}

function cleanTitle(raw: string | undefined, fallback: string): string {
  const t = (raw ?? '').trim();
  if (!t || t.toLowerCase() === 'unknown') return fallback;
  return t;
}

export function preCrashMetrics(
  ctx: WireCrashesContext | undefined,
  baseVitals: { label: string; value: string }[] = [],
): { label: string; value: string }[] {
  const out = [...baseVitals];
  const pre = ctx?.pre_crash;
  if (!pre) return out;
  if (typeof pre.tps?.last === 'number' && Number.isFinite(pre.tps.last)) {
    out.push({ label: 'TPS before crash', value: formatVital('tps', pre.tps.last) });
  }
  if (typeof pre.mspt?.last === 'number' && Number.isFinite(pre.mspt.last)) {
    const lastMs = `${Math.round(pre.mspt.last)} ms`;
    const hasMax = typeof pre.mspt.max === 'number' && Number.isFinite(pre.mspt.max);
    out.push({
      label: 'Tick time (MSPT)',
      value: hasMax ? `${lastMs} (max ${Math.round(pre.mspt.max!)} ms)` : lastMs,
    });
  }
  if (typeof pre.players?.last === 'number' && Number.isFinite(pre.players.last)) {
    out.push({ label: 'Players online', value: String(Math.round(pre.players.last)) });
  }
  if (pre.chunk_gen?.active) {
    const src = pre.chunk_gen.source || 'Active';
    const pct =
      typeof pre.chunk_gen.pct === 'number' && Number.isFinite(pre.chunk_gen.pct)
        ? `${pre.chunk_gen.pct.toFixed(1)}%`
        : 'running';
    out.push({ label: 'Chunk pregen', value: `${src} (${pct})` });
  }
  return out;
}

function buildGroupCard(
  group: Group,
  acksMap: Record<string, unknown>,
): CrashGroupCard {
  const rawMembers = (group.members ?? []) as Member[];
  const occurrences: CrashOccurrence[] = rawMembers
    .map((m) => ({
      file: m.file,
      time: m.time || undefined,
      acknowledged: Boolean(m.acknowledged) || isCrashAcked(acksMap, m.file),
      pageFile: m.page_file || undefined,
      exception: m.exception || undefined,
      title: m.title || undefined,
      watchdogMs:
        typeof m.watchdog_tick_ms === 'number' && Number.isFinite(m.watchdog_tick_ms) && m.watchdog_tick_ms > 0
          ? m.watchdog_tick_ms
          : undefined,
    }))
    .sort((a, b) => compareTimeDesc(a.time, b.time));
  const sortedMembers = [...rawMembers].sort((a, b) => compareTimeDesc(a.time, b.time));
  const lead: Member | undefined =
    sortedMembers.find((m) => !(Boolean(m.acknowledged) || isCrashAcked(acksMap, m.file))) ?? sortedMembers[0];

  const count = rawMembers.length > 0 ? rawMembers.length : group.count;
  const unreviewed =
    rawMembers.length > 0 ? occurrences.filter((o) => !o.acknowledged).length : group.unreviewed;
  const reviewed = unreviewed === 0 && count > 0;

  const memberFiles = rawMembers.map((m) => m.file).filter(Boolean);
  const leadFile = lead?.file ?? memberFiles[0] ?? '';

  const failureKind = lead?.failure_kind || group.failure_kind || '';
  const filters = lead?.fix_plan?.filters ?? [];
  const category = lead?.category || undefined;
  const exception = lead?.exception || undefined;
  const tag = classifyTag(failureKind, category, filters, exception);

  const modId =
    lead?.primary_mod_id ||
    lead?.stall_mod_id ||
    group.stall_mod_id ||
    lead?.suspect_mod_id ||
    undefined;
  const modLabel = modId || (tag === 'Memory' || tag === 'Killed' ? 'Java or host' : 'Not reported');

  const title = cleanTitle(
    lead?.title || group.label || lead?.display_label,
    'Crash group',
  );
  const cause =
    (lead?.plain_english || lead?.fix_headline || '').trim() ||
    (group.label && group.label.toLowerCase() !== 'unknown' ? group.label : 'Not reported');

  const steps =
    lead?.fix_plan?.steps && lead.fix_plan.steps.length > 0
      ? lead.fix_plan.steps
      : lead?.fix_steps ?? [];
  const doThis = (steps[0] || lead?.fix_headline || '').trim() || undefined;
  const targetVersion = lead?.mod_fix?.modrinth_compatible_version_number || undefined;

  const then: { text: string; href?: string }[] = steps.slice(1).map((text) => ({ text }));
  if (modId && modId !== 'java' && modId !== 'minecraft') {
    then.push({
      text: `Open ${modId} in Mods`,
      href: hrefFor('mods', { view: 'overview', mod: modId }),
    });
  } else if (tag === 'Memory') {
    then.push({
      text: 'Open the Spark page',
      href: hrefFor('spark'),
    });
  }

  const factsStrip: { label: string; value: string }[] = [
    { label: 'Fingerprint', value: group.fingerprint || 'Not reported' },
    { label: 'Failure kind', value: failureKindDisplay(failureKind, lead?.fix_plan?.chip_label) },
  ];
  const wherePos = lead?.ticking?.pos;
  if (wherePos) {
    factsStrip.push({ label: 'Where', value: wherePos });
  }
  factsStrip.push({ label: 'Report files', value: String(count) });

  const ruleLine = formatRuleLine(lead?.rule_id, lead?.rule_source, lead?.matched_pack_id);
  const rawRuleSummary = (lead?.rule_summary || '').replace(/`/g, '').trim();
  const ruleSummary = rawRuleSummary && rawRuleSummary !== cause ? rawRuleSummary : undefined;

  const frames = Array.isArray(lead?.stack_frames) ? lead.stack_frames : [];
  const culpritClass = culpritClassFromFrames(frames) ?? undefined;
  const stackFromFrames = frames.map((f) => frameText(f)).filter(Boolean).join('\n');
  const stackText = stackFromFrames || exception || '';

  const preCrashVitals: { label: string; value: string }[] = [];
  const watchdogMs = lead?.watchdog_tick_ms;
  if (typeof watchdogMs === 'number' && Number.isFinite(watchdogMs) && watchdogMs > 0) {
    preCrashVitals.push({ label: 'Longest tick', value: `${(watchdogMs / 1000).toFixed(2)} s` });
  }

  const ackMeta = reviewed ? ackMetaForFiles(acksMap, memberFiles) : {};
  const ackedFiles = occurrences.filter((o) => o.acknowledged).map((o) => o.file);
  const earlier = !reviewed && ackedFiles.length > 0 ? ackMetaForFiles(acksMap, ackedFiles) : undefined;
  const lastAt = group.last_at || sortedMembers[0]?.time || undefined;
  const firstAt = group.first_at || sortedMembers[sortedMembers.length - 1]?.time || undefined;

  return {
    fingerprint: group.fingerprint,
    tag,
    failureKind: failureKind || 'unknown',
    title,
    cause,
    confidenceLabel: (lead?.confidence_label || '').trim() || 'Not reported',
    modLabel,
    modId,
    installedJar: lead?.mod_file || undefined,
    targetVersion,
    culpritClass,
    doThis,
    then,
    facts: factsStrip,
    ruleLine,
    ruleSummary,
    category,
    plainEnglish: lead?.plain_english || undefined,
    leadFile,
    leadPageFile: lead?.page_file || undefined,
    memberFiles,
    count,
    unreviewed,
    reviewed,
    reviewedBy: ackMeta.by,
    reviewedAt: ackMeta.at,
    cameBack: earlier ? { by: earlier.by, at: earlier.at } : undefined,
    watchdogMs: occurrences.find((o) => o.file === leadFile)?.watchdogMs,
    firstAt,
    lastAt,
    occurrences,
    stackText,
    preCrashVitals,
  };
}

export function crashesSplit(
  crashes: WireCrashes | undefined,
  acks: WireCrashesAcks | undefined,
): { needs: CrashGroupCard[]; history: CrashGroupCard[]; totalGroups: number } {
  const acksMap = acks?.acknowledged_crashes ?? {};
  const cards = (crashes?.groups ?? []).map((g) => buildGroupCard(g, acksMap));
  cards.sort((a, b) => compareTimeDesc(a.lastAt, b.lastAt));

  return {
    needs: cards.filter((c) => !c.reviewed),
    history: cards,
    totalGroups: cards.length,
  };
}

export function filterCrashHistory(
  cards: CrashGroupCard[],
  filters: CrashHistoryFilters,
): CrashGroupCard[] {
  const q = filters.q.trim().toLowerCase();
  let out = cards.filter((c) => {
    if (filters.kind !== 'all' && crashKindBucket(c.tag) !== filters.kind) return false;
    if (filters.mod !== 'all' && c.modId !== filters.mod && c.modLabel !== filters.mod) return false;
    if (filters.status === 'open' && c.reviewed) return false;
    if (filters.status === 'reviewed' && !c.reviewed) return false;
    if (!q) return true;
    const hay = [
      c.title,
      c.cause,
      c.modLabel,
      c.modId,
      c.fingerprint,
      c.failureKind,
      c.leadFile,
      ...c.memberFiles,
      ...c.occurrences.map((o) => o.exception),
      ...c.occurrences.map((o) => o.time),
    ]
      .filter(Boolean)
      .join(' ')
      .toLowerCase();
    return hay.includes(q);
  });

  out = [...out];
  if (filters.sort === 'oldest') {
    out.sort((a, b) => -compareTimeDesc(a.lastAt, b.lastAt));
  } else if (filters.sort === 'often') {
    out.sort((a, b) => b.count - a.count || compareTimeDesc(a.lastAt, b.lastAt));
  } else if (filters.sort === 'kind') {
    out.sort((a, b) => a.tag.localeCompare(b.tag) || compareTimeDesc(a.lastAt, b.lastAt));
  } else {
    out.sort((a, b) => compareTimeDesc(a.lastAt, b.lastAt));
  }
  return out;
}

function matchesGroup(card: CrashGroupCard, target: string): boolean {
  if (card.fingerprint === target) return true;
  const targetBare = bareCrashFile(target);
  if (bareCrashFile(card.leadFile) === targetBare) return true;
  return card.memberFiles.some((f) => f === target || bareCrashFile(f) === targetBare);
}

export function resolveCrashDeepLink(
  params: { view?: string; group?: string },
  needs: CrashGroupCard[],
  history: CrashGroupCard[],
): { view: 'review' | 'reviewed'; fingerprint?: string; missing?: true } {
  const requestedView: 'review' | 'reviewed' = params.view === 'reviewed' ? 'reviewed' : 'review';
  const target = params.group?.trim();
  if (!target) return { view: requestedView };

  if (requestedView === 'reviewed') {
    const inHist = history.find((c) => matchesGroup(c, target));
    if (inHist) return { view: 'reviewed', fingerprint: inHist.fingerprint };
    return { view: 'reviewed', missing: true };
  }

  const inNeeds = needs.find((c) => matchesGroup(c, target));
  if (inNeeds) return { view: 'review', fingerprint: inNeeds.fingerprint };
  const inHist = history.find((c) => matchesGroup(c, target));
  if (inHist) return { view: 'reviewed', fingerprint: inHist.fingerprint };
  return { view: 'review', missing: true };
}
