import { useMemo, useState, useEffect, useCallback, useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Button } from '@/components/ui/button';
import { MetaButton } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { cn, asRecord } from '@/lib/utils';
import { finiteNum } from '@/lib/insights-map';
import { openIssueCount } from '@/lib/ops-issues';
import { api } from '@/api/client';
import { invalidate, keys } from '@/api/query-keys';
import {
  acksMapFromResponse,
  buildActiveItems,
  buildReviewedItems,
  canonicalIssueParam,
  filterItems,
  findIssue,
  formatAge,
  resolveDeepLinkView,
  sourceLabel,
  type IssueItem,
  type IssueSeverity,
} from '@/features/issues/helpers';
import { Plate } from './Plate';
import { PageHeader } from './PageHero';
import { DeskPage } from './layout/DeskPage';
import {
  AlertTriangle,
  CheckCircle2,
  ChevronRight,
  ChevronLeft,
  Search,
  Copy,
  Check,
  ShieldAlert,
  ArrowRight,
  Sparkles,
  Terminal,
  Activity,
  Wrench,
  RotateCcw,
} from 'lucide-react';
import { useNav, isPageReady, type PageId } from '@/nav';
import { useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';

const HEAD = 'flex h-10 shrink-0 items-center justify-between border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';
const QUEUE_PLATE =
  'flex max-h-[min(36rem,calc(100dvh-12rem))] flex-col overflow-hidden bg-[color:var(--wt-bg1)] lg:sticky lg:top-0 lg:max-h-[calc(100dvh-13rem)]';
const QUEUE_BODY = 'min-h-0 flex-1 overflow-y-auto overscroll-contain';

type Filter = 'all' | IssueSeverity;
type CaseTab = 'plan' | 'evidence' | 'vitals';
type ViewTab = 'active' | 'reviewed' | 'tools';

function parseViewTab(view: string | undefined): ViewTab {
  if (view === 'reviewed' || view === 'tools') return view;
  return 'active';
}

function metricsHasFinite(metrics: Record<string, unknown> | null | undefined): boolean {
  if (!metrics) return false;
  return Object.values(metrics).some((v) => finiteNum(v) != null);
}

function evidenceLines(item: IssueItem): string[] {
  const lines: string[] = [];
  if (item.sample) lines.push(item.sample);
  if (item.hints.length) lines.push(...item.hints);
  return lines;
}

function evidenceText(item: IssueItem): string {
  const lines = evidenceLines(item);
  if (lines.length) return lines.join('\n');
  return 'No evidence on this issue.';
}

export function Issues() {
  const { setPage, params, setRoute } = useNav();
  const queryClient = useQueryClient();
  const canWrite = useCanWrite();

  const peekQ = useQuery({ queryKey: keys.issuesPeek, queryFn: api.issuesPeek, retry: false });
  const opsQ = useQuery({ queryKey: keys.opsCache, queryFn: api.opsCache, retry: false });
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });
  const acksQ = useQuery({ queryKey: keys.issuesAcks, queryFn: api.issuesAcks, retry: false });

  const peek = asRecord(peekQ.data);
  const ops = asRecord(opsQ.data);
  const facts = asRecord(factsQ.data);
  const acks = acksMapFromResponse(acksQ.data);
  const suppressedIds = new Set<string>();

  const activeAll = useMemo(
    () => buildActiveItems({ peek, ops, facts, acks, suppressedIds }),
    [peek, ops, facts, acks],
  );
  const reviewedAll = useMemo(
    () => buildReviewedItems({ peek, ops, facts, acks }),
    [peek, ops, facts, acks],
  );

  const topTab = parseViewTab(params.view);
  const [caseTab, setCaseTab] = useState<CaseTab>('plan');
  const [search, setSearch] = useState('');
  const [filter, setFilter] = useState<Filter>('all');
  const [copiedSteps, setCopiedSteps] = useState(false);
  const [copiedEvidence, setCopiedEvidence] = useState(false);
  const [hangDumpLoading, setHangDumpLoading] = useState(false);
  const [hangDumpContent, setHangDumpContent] = useState<string | null>(null);
  const [hangDumpUnavailable, setHangDumpUnavailable] = useState(false);

  useEffect(() => {
    if (!params.issue || params.view) return;
    const resolved = resolveDeepLinkView(params.issue, activeAll, reviewedAll, suppressedIds);
    setRoute({ tab: 'issues', view: resolved, issue: params.issue }, true);
  }, [params.issue, params.view, activeAll, reviewedAll, setRoute]);

  const switchTab = useCallback(
    (view: ViewTab) => {
      let issue: string | undefined;
      if (view === 'active') {
        issue = findIssue(activeAll, params.issue) ? params.issue : undefined;
      } else if (view === 'reviewed') {
        issue = findIssue(reviewedAll, params.issue) ? params.issue : undefined;
      } else {
        issue = undefined;
      }
      setRoute({ tab: 'issues', view, issue });
    },
    [activeAll, reviewedAll, params.issue, setRoute],
  );

  const activeFiltered = useMemo(() => {
    const searched = filterItems(activeAll, { search });
    if (filter === 'all') return searched;
    return searched.filter((i) => i.severity === filter);
  }, [activeAll, search, filter]);

  const reviewedFiltered = useMemo(
    () => filterItems(reviewedAll, { search }),
    [reviewedAll, search],
  );

  const currentList = topTab === 'reviewed' ? reviewedFiltered : activeFiltered;

  const selected =
    findIssue(currentList, params.issue) ??
    findIssue(activeAll, params.issue) ??
    findIssue(reviewedAll, params.issue) ??
    currentList[0];

  const showVitals = selected ? metricsHasFinite(selected.metrics) : false;

  useEffect(() => {
    if (selected && !metricsHasFinite(selected.metrics) && caseTab === 'vitals') {
      setCaseTab('plan');
    }
  }, [selected, caseTab]);

  useEffect(() => {
    setHangDumpLoading(false);
    setHangDumpContent(null);
    setHangDumpUnavailable(false);
  }, [selected?.key]);

  const softHangDumpPath =
    selected && typeof selected.metrics?.soft_hang_dump_path === 'string'
      ? selected.metrics.soft_hang_dump_path.trim()
      : '';

  const openHangDump = useCallback(async () => {
    if (!softHangDumpPath) return;
    const segment = softHangDumpPath.replace(/\\/g, '/').split('/').filter(Boolean).pop() ?? '';
    if (
      !segment ||
      segment.includes('..') ||
      segment.includes('/') ||
      segment.includes('\\')
    ) {
      setHangDumpContent(null);
      setHangDumpUnavailable(true);
      return;
    }
    setHangDumpLoading(true);
    setHangDumpUnavailable(false);
    setHangDumpContent(null);
    try {
      const res = await api.softHangDump(segment);
      const content = typeof res.content === 'string' ? res.content : null;
      if (content == null) {
        setHangDumpUnavailable(true);
      } else {
        setHangDumpContent(content);
      }
    } catch {
      setHangDumpUnavailable(true);
    } finally {
      setHangDumpLoading(false);
    }
  }, [softHangDumpPath]);

  const selectIssue = useCallback(
    (item: IssueItem | null) => {
      const view: ViewTab = topTab === 'tools' ? 'active' : topTab;
      setRoute({
        tab: 'issues',
        view,
        issue: item ? canonicalIssueParam(item) : undefined,
      });
    },
    [setRoute, topTab],
  );

  const runInvalidate = () => {
    for (const queryKey of invalidate.afterIssueAck) {
      void queryClient.invalidateQueries({ queryKey });
    }
  };

  const ackMutation = useMutation({
    mutationFn: (payload: Record<string, unknown>) => api.ackIssue(payload),
    onSuccess: runInvalidate,
  });
  const ackAllMutation = useMutation({
    mutationFn: (payload: Record<string, unknown>) => api.acknowledgeAllIssues(payload),
    onSuccess: runInvalidate,
  });
  const suppressMutation = useMutation({
    mutationFn: (payload: Record<string, unknown>) => api.suppressIssue(payload),
    onSuccess: runInvalidate,
  });

  const markReviewed = (item: IssueItem) => {
    const next = currentList.find((i) => i.key !== item.key);
    ackMutation.mutate(
      { id: item.key, key: item.key, reviewed: true, ack: true },
      {
        onSuccess: () => {
          runInvalidate();
          selectIssue(next ?? null);
        },
      },
    );
  };

  const moveToActive = (item: IssueItem) => {
    ackMutation.mutate({ id: item.key, key: item.key, reviewed: false, ack: false });
  };

  const handleMarkAllOpen = () => {
    ackAllMutation.mutate({ ids: activeFiltered.map((i) => i.key) });
  };

  const handleSuppress = (item: IssueItem) => {
    if (!item.issueId) return;
    const next = currentList.find((i) => i.key !== item.key);
    suppressMutation.mutate(
      {
        issue_id: item.issueId,
        id: item.issueId,
        message: item.title,
        severity: item.severity,
      },
      {
        onSuccess: () => {
          runInvalidate();
          selectIssue(next ?? null);
        },
      },
    );
  };

  const selectedIndex = selected
    ? Math.max(0, currentList.findIndex((i) => i.key === selected.key))
    : 0;
  const queueRef = useRef<HTMLDivElement>(null);

  const selectAt = useCallback(
    (index: number) => {
      const item = currentList[index];
      if (item) selectIssue(item);
    },
    [currentList, selectIssue],
  );

  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      if (['input', 'textarea', 'select'].includes((e.target as HTMLElement)?.tagName?.toLowerCase())) return;
      if (e.key === 'j' || e.key === 'ArrowDown') {
        if (selectedIndex < currentList.length - 1) {
          e.preventDefault();
          selectAt(selectedIndex + 1);
        }
      } else if (e.key === 'k' || e.key === 'ArrowUp') {
        if (selectedIndex > 0) {
          e.preventDefault();
          selectAt(selectedIndex - 1);
        }
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [selectedIndex, currentList.length, selectAt]);

  useEffect(() => {
    const root = queueRef.current;
    if (!root) return;
    const row = root.querySelector('[data-queue-active="true"]');
    if (!(row instanceof HTMLElement)) return;
    const c = row.getBoundingClientRect();
    const r = root.getBoundingClientRect();
    if (c.top < r.top) root.scrollTop -= r.top - c.top;
    else if (c.bottom > r.bottom) root.scrollTop += c.bottom - r.bottom;
  }, [selected?.key]);

  const copyNumberedSteps = (steps: string[]) => {
    const text = steps.map((s, i) => `${i + 1}. ${s}`).join('\n');
    void navigator.clipboard.writeText(text);
    setCopiedSteps(true);
    setTimeout(() => setCopiedSteps(false), 2000);
  };

  const copyRawEvidence = (item: IssueItem) => {
    void navigator.clipboard.writeText(evidenceText(item));
    setCopiedEvidence(true);
    setTimeout(() => setCopiedEvidence(false), 2000);
  };

  const openLabel = opsQ.isError ? '—' : opsQ.isSuccess ? String(openIssueCount(opsQ.data)) : '';
  const loadError = peekQ.isError || opsQ.isError || acksQ.isError;

  const primaryTab = selected?.primaryAction?.tab;
  const canJumpToTab = primaryTab && isPageReady(primaryTab as PageId);

  return (
    <DeskPage>
      <PageHeader
        group="Triage"
        title="Fix Queue & Incidents"
        sub="Prioritized operational problems. Select a case from the queue to review plain-English root causes, step-by-step fix guides, raw evidence, and correlated telemetry."
      />

      {loadError && (
        <Plate key="load-error" className="border-rose-500/40 bg-rose-500/10 px-4 py-3">
          <p className="m-0 font-mono text-xs font-bold text-rose-400">Could not load issues</p>
        </Plate>
      )}

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className="p-3 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] flex flex-wrap items-center justify-between gap-3 font-mono text-xs">
          <div className="flex items-center gap-1">
            <button
              type="button"
              onClick={() => switchTab('active')}
              className={cn(
                'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98]',
                topTab === 'active'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]',
              )}
            >
              Active Queue{openLabel ? ` (${openLabel})` : ''}
            </button>
            <button
              type="button"
              onClick={() => switchTab('reviewed')}
              className={cn(
                'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98]',
                topTab === 'reviewed'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]',
              )}
            >
              Reviewed / Parked ({reviewedAll.length})
            </button>
            <button
              type="button"
              onClick={() => switchTab('tools')}
              className={cn(
                'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98]',
                topTab === 'tools'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]',
              )}
            >
              Tools
            </button>
          </div>

          <div className="relative min-w-[14rem] flex-1 sm:flex-initial">
            <Search size={13} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
            <input
              type="text"
              placeholder="Search issues, root cause, or evidence..."
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              className="w-full bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] pl-8 pr-3 py-1.5 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:outline-none focus:border-primary"
            />
          </div>
        </div>

        {topTab !== 'tools' && (
          <div className="px-4 py-2.5 bg-[color:var(--wt-bg3)] flex flex-wrap items-center justify-between gap-2 border-b border-[color:var(--wt-line)] font-mono text-xs">
            <div className="flex items-center gap-1.5">
              <span className="text-muted-foreground text-[0.68rem] uppercase font-bold mr-1">Filter Severity:</span>
              {(['all', 'critical', 'warning', 'info'] as const).map((f) => {
                const count = (topTab === 'reviewed' ? reviewedAll : activeAll).filter(
                  (i) => f === 'all' || i.severity === f,
                ).length;
                return (
                  <button
                    key={f}
                    type="button"
                    onClick={() => setFilter(f)}
                    className={cn(
                      'px-2.5 py-0.5 border text-[0.68rem] uppercase font-bold transition-all cursor-pointer active:scale-[0.98]',
                      filter === f
                        ? f === 'critical'
                          ? 'border-rose-500/60 bg-rose-500/15 text-rose-400'
                          : f === 'warning'
                            ? 'border-amber-500/60 bg-amber-500/15 text-amber-400'
                            : 'border-primary bg-primary/10 text-primary'
                        : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg0)]',
                    )}
                  >
                    {f} ({count})
                  </button>
                );
              })}
            </div>

            <div className="flex items-center gap-3">
              <span className="text-[0.68rem] text-muted-foreground">
                Showing <span className="font-bold text-foreground">{currentList.length}</span> cases
              </span>
              {topTab === 'active' && activeFiltered.length > 0 && (
                <MetaButton
                  type="button"
                  onClick={handleMarkAllOpen}
                  disabled={!canWrite || ackAllMutation.isPending}
                  title={canWrite ? undefined : VIEW_ONLY_TITLE}
                  className="text-[0.68rem] py-0.5 px-2.5 font-bold active:scale-[0.98]"
                >
                  <Check size={11} className="inline mr-1 text-emerald-400" />
                  Mark All Reviewed ({activeFiltered.length})
                </MetaButton>
              )}
            </div>
          </div>
        )}
      </Plate>

      {topTab === 'tools' ? (
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
          <Plate powerBeam={true} className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <ShieldAlert className="h-4 w-4 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Issue suppressions
                </h3>
              </div>
              <Badge variant="outline" className="font-mono text-xs">
                Not listed this sprint
              </Badge>
            </div>
            <div className="p-4 space-y-3 font-mono text-xs">
              <p className="text-[0.72rem] text-muted-foreground leading-relaxed m-0">
                Suppression rules are not listed on this page yet. &quot;Suppress Rule&quot; on a case file records a server-side rule, but the row stays in Active until ops-cache reflects it or you mark it reviewed.
              </p>
            </div>
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Wrench className="h-4 w-4 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Triage Automation Tools
                </h3>
              </div>
            </div>
            <div className="p-4 space-y-4 font-mono text-xs">
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2">
                <span className="font-bold text-foreground block">Bulk Acknowledge All Active Issues</span>
                <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">
                  Instantly park all currently open issues into the Reviewed Archive to clear the triage deck.
                </p>
                <MetaButton
                  type="button"
                  disabled={!canWrite || activeFiltered.length === 0 || ackAllMutation.isPending}
                  title={canWrite ? undefined : VIEW_ONLY_TITLE}
                  onClick={handleMarkAllOpen}
                  className="text-xs py-1 px-3 font-bold active:scale-[0.98]"
                >
                  <Check size={12} className="inline mr-1.5 text-emerald-400" />
                  Mark All ({activeFiltered.length}) Active Issues Reviewed
                </MetaButton>
              </div>

              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2">
                <span className="font-bold text-foreground block">Triage Polling Interval</span>
                <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">
                  WatchTower continuous triage engine samples ops-cache every 10 seconds and peek diagnostics every 15 seconds.
                </p>
                <Badge variant="outline" className="text-emerald-400 border-emerald-500/40 font-mono text-[0.68rem]">
                  Live Poller Active (10s)
                </Badge>
              </div>
            </div>
          </Plate>
        </div>
      ) : (
        <div className="grid gap-4 lg:grid-cols-12 items-start">
          <div className="lg:col-span-4 space-y-3">
            <Plate className={QUEUE_PLATE}>
              <div className={HEAD}>
                <div className="flex items-center gap-2">
                  <AlertTriangle className="h-3.5 w-3.5 text-primary shrink-0" />
                  <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                    {topTab === 'reviewed' ? 'Reviewed Archive' : 'Triage Queue'} ({currentList.length})
                  </h3>
                </div>
                <span className="font-mono text-[0.68rem] text-muted-foreground">
                  <kbd className="border border-border px-1 py-0.2 bg-[color:var(--wt-bg0)] text-foreground">j</kbd> /{' '}
                  <kbd className="border border-border px-1 py-0.2 bg-[color:var(--wt-bg0)] text-foreground">k</kbd> to step
                </span>
              </div>

              <div ref={queueRef} className={QUEUE_BODY}>
                <div className="divide-y divide-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
                {currentList.length === 0 ? (
                  <div className="p-8 text-center space-y-2 font-mono">
                    <CheckCircle2 size={28} className="mx-auto text-emerald-400" />
                    <p className="font-heading text-sm font-bold text-foreground m-0">Queue Clear</p>
                    <p className="text-[0.72rem] text-muted-foreground max-w-[28ch] mx-auto m-0">
                      No issues matching the current filter.
                    </p>
                  </div>
                ) : (
                  currentList.map((issue, idx) => {
                    const isSelected = issue.key === selected?.key;
                    return (
                      <div
                        key={issue.key}
                        data-queue-active={isSelected ? 'true' : undefined}
                        onClick={() => selectIssue(issue)}
                        className={cn(
                          'p-3.5 sm:p-4 space-y-2 cursor-pointer transition-all',
                          isSelected
                            ? 'bg-primary/10 border-l-3 border-l-primary shadow-inner'
                            : 'hover:bg-[color:var(--wt-bg0)]',
                        )}
                      >
                        <div className="flex items-center justify-between gap-1 text-xs">
                          <div className="flex items-center gap-1.5 min-w-0">
                            <span className="font-mono text-[0.68rem] text-muted-foreground font-bold shrink-0">
                              #{String(idx + 1).padStart(2, '0')}
                            </span>
                            <Badge
                              variant="outline"
                              className={cn(
                                'text-[0.65rem] uppercase font-bold px-1.5 py-0 shrink-0',
                                issue.severity === 'critical'
                                  ? 'text-rose-400 border-rose-500/40 bg-rose-500/10'
                                  : issue.severity === 'warning'
                                    ? 'text-amber-400 border-amber-500/40 bg-amber-500/10'
                                    : 'text-sky-400 border-sky-500/40 bg-sky-500/10',
                              )}
                            >
                              {issue.severity}
                            </Badge>
                            <span className="text-[0.7rem] text-muted-foreground font-mono truncate">
                              {sourceLabel(issue.source)}
                            </span>
                          </div>

                          <span className="text-[0.68rem] font-mono text-muted-foreground tabular-nums shrink-0">
                            {formatAge(issue.when) ?? '—'}
                          </span>
                        </div>

                        <h4
                          className={cn(
                            'font-sans text-sm font-semibold m-0 leading-snug',
                            isSelected ? 'text-foreground font-bold' : 'text-foreground/90',
                          )}
                        >
                          {issue.title}
                        </h4>

                        <p className="text-xs font-sans text-muted-foreground m-0 line-clamp-1 leading-normal">
                          {issue.summary}
                        </p>
                      </div>
                    );
                  })
                )}
              </div>
              </div>
            </Plate>
          </div>

          <div className="lg:col-span-8 space-y-3">
            {selected ? (
              <Plate powerBeam={true} className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className="p-4 sm:p-5 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] space-y-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      <Badge
                        variant="outline"
                        className={cn(
                          'text-[0.68rem] uppercase font-bold px-2 py-0.5',
                          selected.severity === 'critical'
                            ? 'text-rose-400 border-rose-500/40 bg-rose-500/10'
                            : selected.severity === 'warning'
                              ? 'text-amber-400 border-amber-500/40 bg-amber-500/10'
                              : 'text-sky-400 border-sky-500/40 bg-sky-500/10',
                        )}
                      >
                        {selected.severity} INCIDENT
                      </Badge>
                      <span className="text-xs text-muted-foreground font-mono">
                        {sourceLabel(selected.source)}
                        {selected.when ? ` · First seen ${formatAge(selected.when) ?? selected.when}` : ''}
                      </span>
                    </div>

                    <div className="flex items-center gap-1.5 font-mono text-xs">
                      <button
                        type="button"
                        disabled={selectedIndex <= 0}
                        onClick={() => selectAt(selectedIndex - 1)}
                        className="px-2.5 py-1 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] text-muted-foreground hover:text-foreground disabled:opacity-40 cursor-pointer disabled:cursor-not-allowed transition-colors"
                        title="Previous Case (k)"
                      >
                        <ChevronLeft size={13} className="inline mr-0.5" />
                        Prev
                      </button>
                      <span className="px-1.5 text-muted-foreground text-xs tabular-nums">
                        {selectedIndex + 1} of {currentList.length}
                      </span>
                      <button
                        type="button"
                        disabled={selectedIndex >= currentList.length - 1}
                        onClick={() => selectAt(selectedIndex + 1)}
                        className="px-2.5 py-1 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] text-muted-foreground hover:text-foreground disabled:opacity-40 cursor-pointer disabled:cursor-not-allowed transition-colors"
                        title="Next Case (j)"
                      >
                        Next
                        <ChevronRight size={13} className="inline ml-0.5" />
                      </button>
                    </div>
                  </div>

                  <h2 className="m-0 font-sans text-lg sm:text-xl font-bold text-foreground leading-snug">
                    {selected.title}
                  </h2>

                  <p className="m-0 font-sans text-sm text-muted-foreground leading-relaxed">
                    {selected.detail ?? selected.summary}
                  </p>

                  <div className="pt-2 flex flex-wrap items-center gap-1.5 border-t border-[color:var(--wt-line)] font-mono text-xs">
                    <button
                      type="button"
                      onClick={() => setCaseTab('plan')}
                      className={cn(
                        'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98] inline-flex items-center gap-1.5',
                        caseTab === 'plan'
                          ? 'border-primary bg-primary/10 text-primary'
                          : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)] hover:text-foreground',
                      )}
                    >
                      <Sparkles size={12} className="text-primary" />
                      <span>1. Action Plan & Remediation</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => setCaseTab('evidence')}
                      className={cn(
                        'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98] inline-flex items-center gap-1.5',
                        caseTab === 'evidence'
                          ? 'border-primary bg-primary/10 text-primary'
                          : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)] hover:text-foreground',
                      )}
                    >
                      <Terminal size={12} />
                      <span>2. Raw Evidence Log ({evidenceLines(selected).length || 1})</span>
                    </button>
                    {showVitals && (
                      <button
                        type="button"
                        onClick={() => setCaseTab('vitals')}
                        className={cn(
                          'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98] inline-flex items-center gap-1.5',
                          caseTab === 'vitals'
                            ? 'border-primary bg-primary/10 text-primary'
                            : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)] hover:text-foreground',
                        )}
                      >
                        <Activity size={12} />
                        <span>3. Incident Vitals Snapshot</span>
                      </button>
                    )}
                  </div>
                </div>

                <div className="p-4 sm:p-5">
                  {caseTab === 'plan' && (
                    <div className="space-y-5">
                      <div
                        className={cn(
                          'p-4 border rounded-none flex flex-col md:flex-row md:items-center justify-between gap-4',
                          selected.severity === 'critical'
                            ? 'bg-rose-500/10 border-rose-500/40 text-foreground'
                            : selected.severity === 'warning'
                              ? 'bg-amber-500/10 border-amber-500/40 text-foreground'
                              : 'bg-primary/10 border-primary/40 text-foreground',
                        )}
                      >
                        <div className="space-y-1 max-w-[52ch]">
                          <div className="flex items-center gap-1.5">
                            <Sparkles
                              size={13}
                              className={selected.severity === 'critical' ? 'text-rose-400' : 'text-primary'}
                            />
                            <span className="font-mono text-xs font-bold uppercase tracking-wide">
                              Recommended Fix
                            </span>
                          </div>
                          <p className="font-sans text-sm font-medium text-foreground leading-relaxed m-0">
                            {selected.steps[0] ?? selected.summary}
                          </p>
                        </div>

                        {selected.primaryAction && canJumpToTab && (
                          <button
                            type="button"
                            onClick={() => setPage(primaryTab as PageId)}
                            className="inline-flex items-center justify-center gap-2 px-3.5 py-2 bg-primary hover:bg-primary/90 text-primary-foreground font-mono text-xs font-bold transition-all cursor-pointer active:scale-[0.98] shrink-0"
                          >
                            <span>{selected.primaryAction.label}</span>
                            <ArrowRight size={13} />
                          </button>
                        )}
                      </div>

                      {softHangDumpPath.length > 0 && (
                        <div className="space-y-2">
                          <MetaButton
                            type="button"
                            onClick={() => void openHangDump()}
                            disabled={hangDumpLoading}
                            className="text-xs py-2 px-3 font-mono active:scale-[0.98]"
                          >
                            <Terminal size={12} className="inline mr-1.5" />
                            Open hang dump
                          </MetaButton>
                          {hangDumpUnavailable && (
                            <p className="font-sans text-sm text-muted-foreground m-0">
                              Hang dump not available.
                            </p>
                          )}
                          {hangDumpContent != null && (
                            <pre
                              className="max-h-80 overflow-auto border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 font-mono text-xs text-foreground whitespace-pre-wrap"
                            >
                              {hangDumpContent}
                            </pre>
                          )}
                        </div>
                      )}

                      {selected.steps.length > 0 && (
                        <div className="space-y-2.5">
                          <div className="flex items-center justify-between">
                            <span className="font-mono text-xs font-bold text-muted-foreground uppercase tracking-wide">
                              Step-by-Step Remediation Guide
                            </span>
                            <span className="font-mono text-[0.68rem] text-muted-foreground">
                              {selected.steps.length} Actions Required
                            </span>
                          </div>

                          <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] divide-y divide-[color:var(--wt-line)]">
                            {selected.steps.map((step, i) => (
                              <div
                                key={step}
                                className="p-3.5 sm:p-4 flex items-start gap-3.5 hover:bg-[color:var(--wt-bg1)] transition-colors"
                              >
                                <span className="flex h-6 w-6 shrink-0 items-center justify-center bg-primary/15 border border-primary/40 font-mono text-xs font-bold text-primary">
                                  {i + 1}
                                </span>
                                <div className="font-sans text-sm text-foreground leading-relaxed pt-0.5">
                                  {step}
                                </div>
                              </div>
                            ))}
                          </div>
                        </div>
                      )}

                      <div className="pt-4 flex flex-wrap items-center justify-between gap-3 border-t border-[color:var(--wt-line)]">
                        <div className="flex flex-wrap items-center gap-2.5">
                          {topTab === 'reviewed' ? (
                            <Button
                              type="button"
                              onClick={() => moveToActive(selected)}
                              disabled={!canWrite || ackMutation.isPending}
                              title={canWrite ? undefined : VIEW_ONLY_TITLE}
                              className="text-xs py-2 px-3.5 bg-primary text-primary-foreground font-mono font-bold active:scale-[0.98] cursor-pointer"
                            >
                              <RotateCcw size={13} className="inline mr-1.5" />
                              Move Back to Active Queue
                            </Button>
                          ) : (
                            <Button
                              type="button"
                              onClick={() => markReviewed(selected)}
                              disabled={!canWrite || ackMutation.isPending}
                              title={canWrite ? undefined : VIEW_ONLY_TITLE}
                              className="text-xs py-2 px-3.5 bg-emerald-500 hover:bg-emerald-600 text-white font-mono font-bold active:scale-[0.98] cursor-pointer shadow-sm"
                            >
                              <Check size={13} className="inline mr-1.5" />
                              Mark Case Reviewed & Advance
                            </Button>
                          )}

                          {selected.steps.length > 0 && (
                            <MetaButton
                              type="button"
                              onClick={() => copyNumberedSteps(selected.steps)}
                              className="text-xs py-2 px-3 font-mono active:scale-[0.98]"
                            >
                              {copiedSteps ? (
                                <Check size={12} className="inline mr-1.5 text-emerald-400" />
                              ) : (
                                <Copy size={12} className="inline mr-1.5" />
                              )}
                              {copiedSteps ? 'Steps Copied to Clipboard!' : 'Copy Fix Steps'}
                            </MetaButton>
                          )}
                        </div>

                        {selected.issueId && (
                          <MetaButton
                            type="button"
                            onClick={() => handleSuppress(selected)}
                            title="Records a server suppress rule; row stays in Active until ops-cache updates or you mark reviewed."
                            className="text-xs py-2 px-3 text-muted-foreground hover:text-rose-400 active:scale-[0.98]"
                          >
                            <ShieldAlert size={12} className="inline mr-1.5" />
                            Suppress Rule
                          </MetaButton>
                        )}
                      </div>
                    </div>
                  )}

                  {caseTab === 'evidence' && (
                    <div className="space-y-3 font-mono text-xs">
                      <div className="flex items-center justify-between">
                        <span className="font-mono text-xs text-muted-foreground uppercase font-bold">
                          Raw Server Log Snippets & Diagnostic Proof
                        </span>
                        <MetaButton
                          type="button"
                          onClick={() => copyRawEvidence(selected)}
                          className="text-xs py-1 px-2.5 font-mono active:scale-[0.98]"
                        >
                          {copiedEvidence ? (
                            <Check size={11} className="inline mr-1 text-emerald-400" />
                          ) : (
                            <Copy size={11} className="inline mr-1" />
                          )}
                          {copiedEvidence ? 'Evidence Copied!' : 'Copy Raw Log'}
                        </MetaButton>
                      </div>

                      <div className="p-3.5 bg-black/90 border border-[color:var(--wt-line)] font-mono text-xs leading-relaxed text-muted-foreground overflow-x-auto space-y-2 max-h-96 overflow-y-auto">
                        {evidenceLines(selected).length > 0 ? (
                          evidenceLines(selected).map((line, idx) => (
                            <div key={idx} className="flex items-start gap-2.5">
                              <span className="text-primary/70 shrink-0 font-bold select-none">&gt;</span>
                              <span className="text-zinc-300 select-all font-mono text-xs">{line}</span>
                            </div>
                          ))
                        ) : (
                          <div className="flex items-start gap-2.5">
                            <span className="text-primary/70 shrink-0 font-bold select-none">&gt;</span>
                            <span className="text-zinc-300 select-all font-mono text-xs">
                              No evidence on this issue.
                            </span>
                          </div>
                        )}
                      </div>
                    </div>
                  )}

                  {caseTab === 'vitals' && showVitals && selected.metrics && (
                    <div className="space-y-4 font-mono text-xs">
                      <span className="font-mono text-xs text-muted-foreground uppercase font-bold block">
                        Correlated Server Telemetry at Time of Incident
                      </span>

                      <div className="grid grid-cols-2 sm:grid-cols-4 gap-3">
                        {Object.entries(selected.metrics)
                          .filter(([, v]) => finiteNum(v) != null)
                          .map(([key, value]) => (
                            <div
                              key={key}
                              className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 space-y-1"
                            >
                              <span className="text-[0.68rem] text-muted-foreground block uppercase">{key}</span>
                              <span className="font-bold text-foreground text-sm tabular-nums">
                                {finiteNum(value)}
                              </span>
                            </div>
                          ))}
                      </div>
                    </div>
                  )}
                </div>
              </Plate>
            ) : (
              <Plate className="p-12 text-center space-y-2 bg-[color:var(--wt-bg1)] font-mono">
                <CheckCircle2 size={36} className="mx-auto text-emerald-400" />
                <h3 className="font-heading text-base font-bold text-foreground m-0">No Case Selected</h3>
                <p className="text-xs text-muted-foreground max-w-[32ch] mx-auto m-0">
                  Select an incident from the queue on the left to review its forensic case file and remediation steps.
                </p>
              </Plate>
            )}
          </div>
        </div>
      )}
    </DeskPage>
  );
}
