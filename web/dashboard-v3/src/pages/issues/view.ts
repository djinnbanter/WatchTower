import type { WireIssuesAcks, WireOpsCache } from '../../api/wire.gen';
import { formatVital } from '../../kit/vitalFormat';
import { actionFor } from './links';

export type Severity = 'critical' | 'warning' | 'info';

export type IssueCard = {
  key: string;
  kind: string;
  tag: string;
  severity: Severity;
  title: string;
  cause?: string;
  detail?: string;
  issueId?: string;
  doThis?: string;
  then: { text: string; href?: string }[];
  source: string;
  when?: string;
  firstSeen?: string;
  lastSeen?: string;
  evidence: string[];
  metrics: { label: string; value: string }[];
  reviewed: boolean;
  reviewedAt?: string;
  hangDump: boolean;
  hangDumpFile?: string;
  ruleLine?: string;
};

export type HistoryFilters = {
  q: string;
  kind: string | 'all';
  status: 'any' | 'open' | 'reviewed';
  sort: 'newest' | 'oldest' | 'kind';
};

type Row = WireOpsCache['issues_list'][number] & {
  resolved_at?: string;
  evidence_refs?: string[];
};
type LiveRow = NonNullable<WireOpsCache['issues_live']>[number];
type AckRecord = {
  ackedAt?: string;
  acked_at?: string;
  at?: string;
  by?: string;
  title?: string;
  severity?: string;
  evidence?: string | string[];
};

export const NEEDS_COPY = (n: number): string =>
  n <= 0 ? 'Nothing needs you right now.' : n === 1 ? '1 thing needs you.' : `${n} things need you.`;

const KIND_TAGS: Record<string, string> = {
  lag: 'Lag', crash: 'Crash', mod: 'Mod', boot_warn: 'Startup', boot_err: 'Startup', log_stale: 'Logs',
};
const SOURCE_TAGS: Record<string, string> = {
  ops: 'Scan', updates: 'Update', backups: 'Backup', event: 'Event', catchup: 'Install', report: 'Install',
};
const SOURCE_LABELS: Record<string, string> = {
  live: 'Live peek', ops: 'Scan', event: 'Event', catchup: 'Install', report: 'Install', updates: 'Update',
  crashes: 'Crash', backups: 'Backup', boot: 'Boot',
};
const RULE_WORDS: Record<string, string> = { builtin: 'built-in', official: 'official' };
const KEY_KINDS = ['lag', 'crash', 'mod'];

export function tagFor(kind: string, source: string): string {
  if (kind !== 'issue') return KIND_TAGS[kind] ?? 'WatchTower';
  return SOURCE_TAGS[source] ?? 'WatchTower';
}

const sourceLabel = (s: string): string => SOURCE_LABELS[s] ?? 'WatchTower';
const bareId = (key: string): string => (key.startsWith('issue:') ? key.slice(6) : key);
const severityOf = (s: string): Severity => (s === 'critical' || s === 'warning' ? s : 'info');

function ackTime(rec: unknown): string | undefined {
  if (!rec || typeof rec !== 'object') return undefined;
  const r = rec as Record<string, unknown>;
  for (const k of ['ackedAt', 'acked_at', 'at']) {
    if (typeof r[k] === 'string' && r[k]) return r[k] as string;
  }
  return undefined;
}

function ruleLine(id?: string, source?: string): string | undefined {
  if (!id) return undefined;
  return `from rule ${id} (${(source && RULE_WORDS[source]) || 'built-in'})`;
}

function metricsOf(m: Row['metrics']): { label: string; value: string }[] {
  const out: { label: string; value: string }[] = [];
  if (!m) return out;
  if (Number.isFinite(m.tps)) out.push({ label: 'TPS', value: formatVital('tps', m.tps) });
  if (Number.isFinite(m.mspt)) out.push({ label: 'MSPT', value: formatVital('mspt', m.mspt) });
  if (Number.isFinite(m.players_online)) out.push({ label: 'Players online', value: formatVital('players', m.players_online) });
  return out;
}

function hangDumpSegment(raw: unknown): string | undefined {
  if (typeof raw !== 'string') return undefined;
  const trimmed = raw.trim();
  if (!trimmed || trimmed.includes('..')) return undefined;
  const seg = trimmed.replace(/\\/g, '/').split('/').filter(Boolean).pop();
  return seg || undefined;
}

/** 'java.lang.IllegalStateException: Chunky is not loaded.' is evidence, not something to do. */
export function looksLikeExceptionLine(text: string | undefined): boolean {
  if (!text) return false;
  return /^\s*(?:[a-z_][\w$]*\.)+[A-Za-z_][\w$]*(?:Exception|Error|Throwable)\b/.test(text);
}

export const CRASH_ACTION = 'Open Crashes to see what caused it and how to fix it.';

function cardFromRow(row: Row, live: LiveRow[] | undefined, reviewed: boolean, reviewedAt?: string): IssueCard {
  const lv = live?.find((l) => l.key === row.key || l.id === (row.issue_id ?? bareId(row.key)));
  const hangDumpFile = hangDumpSegment(row.metrics?.soft_hang_dump_path);
  const act = actionFor(row.link, row.link_mod);
  const isCrash = row.kind === 'crash';
  const rawLines = [row.summary, row.detail, ...(row.steps ?? [])];
  const exceptionLines = isCrash ? rawLines.filter((l): l is string => looksLikeExceptionLine(l)) : [];
  const steps = (row.steps ?? []).filter((t) => !(isCrash && looksLikeExceptionLine(t)));
  const summary = isCrash && looksLikeExceptionLine(row.summary) ? '' : row.summary;
  const detail = isCrash && looksLikeExceptionLine(row.detail) ? '' : row.detail;
  return {
    key: row.key,
    kind: row.kind,
    tag: tagFor(row.kind, row.source),
    severity: severityOf(row.severity),
    title: row.title,
    cause: summary || detail || undefined,
    detail: detail || undefined,
    issueId: row.issue_id || (row.kind === 'issue' ? bareId(row.key) : undefined),
    doThis: isCrash ? (steps[0] ?? CRASH_ACTION) : (steps[0] ?? (row.summary || undefined)),
    then: [
      ...steps.slice(1).map((text) => ({ text })),
      ...(act ? [{ text: act.label, href: act.href }] : []),
    ],
    source: sourceLabel(row.source),
    when: row.when || undefined,
    firstSeen: lv?.first_seen,
    lastSeen: lv?.last_seen,
    evidence: [...exceptionLines, ...(row.hints ?? []), ...new Set([...(row.evidence_refs ?? []), ...(lv?.evidence_refs ?? [])])],
    metrics: metricsOf(row.metrics),
    reviewed,
    reviewedAt,
    hangDump: Boolean(hangDumpFile),
    hangDumpFile,
    ruleLine: ruleLine(row.rule_id, row.rule_source),
  };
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

/** A lag issue in the queue is still going, so it counts as now and leads, as the board and History do. */
const byWhenDesc = (a: IssueCard, b: IssueCard): number => {
  const live = Number(b.kind === 'lag') - Number(a.kind === 'lag');
  return live !== 0 ? live : compareTimeDesc(a.when, b.when);
};

function extraQueueNote(open: number | null, other: number): string | undefined {
  if (open === null || other <= 0) return undefined;
  return other === 1
    ? 'The count includes 1 startup warning or live check.'
    : `The count includes ${other} startup warnings and live checks.`;
}

/** Crash reports live on the Crashes page. Pass forIssuesPage to leave the crash card out of the Issues queue; Overview keeps it. */
export function issuesNow(
  ops: WireOpsCache,
  acks: WireIssuesAcks,
  opts: { forIssuesPage?: boolean } = {},
): { needs: IssueCard[]; worth: IssueCard[]; extraNote?: string } {
  const acked = acks.acknowledged_issues ?? {};
  const active = (ops.issues_list ?? []).filter(
    (r) => r.in_queue && (r.ledger || !(r.key in acked)) && !(opts.forIssuesPage && r.kind === 'crash'),
  );
  const cards = active.map((r) => cardFromRow(r, ops.issues_live, false)).sort(byWhenDesc);
  const open = ops.status?.open_issue_count;
  const other = active.filter((r) => r.kind !== 'issue').length;
  return {
    needs: cards.filter((c) => c.severity !== 'info'),
    worth: cards.filter((c) => c.severity === 'info'),
    extraNote: extraQueueNote(typeof open === 'number' ? open : null, other),
  };
}

/** One line for the Issues page when crash reports are waiting on the Crashes page. */
export function crashesWaitingLine(ops: WireOpsCache | undefined): { text: string; href: string } | undefined {
  const status = ops?.status as { unreviewed_crashes?: number } | undefined;
  const n = status?.unreviewed_crashes ?? 0;
  if (!(n > 0)) return undefined;
  return {
    text: n === 1 ? '1 crash report is waiting on the Crashes page' : `${n} crash reports are waiting on the Crashes page`,
    href: '?tab=crashes&view=review',
  };
}

function kindOfKey(key: string): string {
  const p = key.split(':')[0] ?? '';
  return KEY_KINDS.includes(p) ? p : 'issue';
}

function ackEvidence(raw: unknown): string[] {
  if (typeof raw === 'string') return raw.trim() ? [raw.trim()] : [];
  if (Array.isArray(raw)) {
    return raw.filter((x): x is string => typeof x === 'string' && x.trim().length > 0).map((x) => x.trim());
  }
  return [];
}

function ackOnlyCard(key: string, rec: unknown, at?: string): IssueCard {
  const r = rec && typeof rec === 'object' ? (rec as AckRecord) : {};
  const kind = kindOfKey(key);
  const retainedTitle = typeof r.title === 'string' && r.title.trim() ? r.title.trim() : '';
  const retainedSeverity = typeof r.severity === 'string' ? r.severity.trim() : '';
  return {
    key,
    kind,
    tag: tagFor(kind, ''),
    severity: severityOf(retainedSeverity || 'info'),
    title: retainedTitle || key,
    cause: retainedTitle ? undefined : 'Marked reviewed.',
    issueId: kind === 'issue' ? bareId(key) : undefined,
    then: [],
    source: 'WatchTower',
    evidence: ackEvidence(r.evidence),
    metrics: [],
    reviewed: true,
    reviewedAt: at,
    hangDump: false,
  };
}

function matches(c: IssueCard, q: string): boolean {
  const n = q.trim().toLowerCase();
  if (!n) return true;
  return [c.title, c.cause, c.detail, c.key, c.kind, c.issueId, c.source]
    .some((s) => s && s.toLowerCase().includes(n));
}

export function searchCards(cards: IssueCard[], q: string): IssueCard[] {
  return cards.filter((c) => matches(c, q));
}

export function filterBySeverity(cards: IssueCard[], sev: 'all' | Severity): IssueCard[] {
  return sev === 'all' ? cards : cards.filter((c) => c.severity === sev);
}

/** Reviewed keys, resolved ledger rows, and open rows from live ops-cache. A key the ledger holds open is not reviewed. */
export function issuesHistory(
  acks: WireIssuesAcks,
  f: HistoryFilters,
  ops?: WireOpsCache,
): IssueCard[] {
  const acked = acks.acknowledged_issues ?? {};
  const list = (ops?.issues_list ?? []) as Row[];
  const rows = new Map(list.map((r) => [r.key, r]));
  const seen = new Set<string>();
  const cards: IssueCard[] = [];

  for (const [key, rec] of Object.entries(acked)) {
    const row = rows.get(key);
    if (row?.ledger && (row.status === 'open' || row.status === 'resolved')) continue;
    seen.add(key);
    cards.push(row
      ? cardFromRow(row, ops?.issues_live, true, ackTime(rec))
      : ackOnlyCard(key, rec, ackTime(rec)));
  }

  for (const row of list) {
    if (seen.has(row.key)) continue;
    if (row.ledger && row.status === 'resolved') {
      seen.add(row.key);
      const resolvedAt = row.resolved_at || row.when || ackTime(acked[row.key]);
      cards.push(cardFromRow(row, ops?.issues_live, true, resolvedAt));
    } else if (row.in_queue) {
      seen.add(row.key);
      cards.push(cardFromRow(row, ops?.issues_live, false));
    }
  }

  let out = cards.filter((c) => matches(c, f.q));
  if (f.kind !== 'all') out = out.filter((c) => c.kind === f.kind);
  if (f.status === 'open') out = out.filter((c) => !c.reviewed);
  if (f.status === 'reviewed') out = out.filter((c) => c.reviewed);
  const stamp = (c: IssueCard): string => c.reviewedAt ?? c.when ?? '';
  out.sort((a, b) => compareTimeDesc(stamp(a), stamp(b)));
  if (f.sort === 'oldest') out.reverse();
  if (f.sort === 'kind') out.sort((a, b) => a.kind.localeCompare(b.kind));
  return out;
}

export function resolveDeepLink(
  param: string | null | undefined,
  now: IssueCard[],
  history: IssueCard[],
): { view: 'active' | 'reviewed'; key?: string; missing?: true } {
  if (!param) return { view: 'active' };
  const hit = (c: IssueCard): boolean =>
    c.key === param || c.issueId === param || c.key === `issue:${param}` || bareId(c.key) === param;
  const live = now.find(hit);
  if (live) return { view: 'active', key: live.key };
  const old = history.find(hit);
  if (old) return { view: 'reviewed', key: old.key };
  return { view: 'active', missing: true };
}

export function ackBody(key: string, reviewed: boolean): { id: string; reviewed: boolean } {
  return { id: key, reviewed };
}
