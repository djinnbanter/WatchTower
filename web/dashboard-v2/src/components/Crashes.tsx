import { useMemo, useState, useEffect, useCallback, useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Button } from '@/components/ui/button';
import { MetaButton } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { cn, asArray, asRecord, str } from '@/lib/utils';
import { finiteNum } from '@/lib/insights-map';
import { api } from '@/api/client';
import { invalidate, keys } from '@/api/query-keys';
import { groupCrashes, mergeCrashRows, type CrashRow, type GroupedCrashes } from '@/features/crashes/groups';
import {
  enrichGroups,
  filterEnriched,
  formatAge,
  groupEnrichedByDay,
  groupTitle,
  isModRelated,
  kindChip,
  KIND_FILTERS,
  leadMember,
  type EnrichedCrash,
  type KindFilter,
} from '@/features/crashes/helpers';
import { buildFixPlan } from '@/features/crashes/fix-plan';
import { Plate } from './Plate';
import { PageHeader } from './PageHero';
import { DeskPage } from './layout/DeskPage';
import {
  Bug,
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
  FileCode,
} from 'lucide-react';
import { useNav } from '../nav';
import { useCanReviewCrashes, useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';

const HEAD = 'flex h-10 shrink-0 items-center justify-between border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';
const QUEUE_PLATE =
  'flex max-h-[min(36rem,calc(100dvh-12rem))] flex-col overflow-hidden bg-[color:var(--wt-bg1)] lg:sticky lg:top-0 lg:max-h-[calc(100dvh-13rem)]';
const QUEUE_BODY = 'min-h-0 flex-1 overflow-y-auto overscroll-contain';

type CaseTab = 'fix' | 'stack' | 'vitals' | 'details';

function crashAcksMap(data: unknown): Record<string, unknown> {
  const root = asRecord(data);
  if ('acknowledged_crashes' in root) return asRecord(root.acknowledged_crashes);
  return root;
}

function groupedFromPayload(data: unknown, acks: Record<string, unknown>): GroupedCrashes {
  const rec = asRecord(data);
  if (Array.isArray(rec.groups)) {
    return rec as unknown as GroupedCrashes;
  }
  const rows = mergeCrashRows(
    asArray<CrashRow>(rec.summaries),
    asArray<CrashRow>(rec.entries),
  );
  return groupCrashes(rows, acks);
}

function stackFromGroup(row: EnrichedCrash): string {
  const summary = row.summary;
  const lead = leadMember(row.group);
  const frames = asArray(summary.stack_frames).length
    ? asArray(summary.stack_frames)
    : asArray(lead?.summary && asRecord(lead.summary).stack_frames);
  const joined = frames
    .map((f) => (typeof f === 'string' ? f : str(asRecord(f).raw, str(asRecord(f).class))))
    .filter(Boolean)
    .join('\n');
  return (
    str(summary.stack_trace) ||
    str(summary.stack) ||
    str(summary.exception) ||
    joined
  );
}

function crashVitalsFinite(row: EnrichedCrash, ctx: Record<string, unknown>): boolean {
  const summary = row.summary;
  const candidates = [
    summary.mspt,
    summary.tps,
    summary.heap_used,
    summary.players,
    summary.watchdog_tick_ms,
    row.group.members[0] && (row.group.members[0] as { watchdog_tick_ms?: number }).watchdog_tick_ms,
    ctx.mspt,
    ctx.tps,
    ctx.heap_used_gb,
    ctx.players,
  ];
  return candidates.some((v) => finiteNum(v) != null);
}

function chipToneClass(tone: 'danger' | 'warn' | 'neutral'): string {
  if (tone === 'danger') return 'text-rose-400 border-rose-500/40 bg-rose-500/10';
  if (tone === 'warn') return 'text-amber-400 border-amber-500/40 bg-amber-500/10';
  return 'text-sky-400 border-sky-500/40 bg-sky-500/10';
}

export function Crashes() {
  const { setPage } = useNav();
  const queryClient = useQueryClient();
  const canWrite = useCanWrite();
  const canReviewCrashes = useCanReviewCrashes();
  const canAckCrashes = canWrite && canReviewCrashes;

  const crashesQ = useQuery({ queryKey: keys.crashes, queryFn: api.crashesGrouped, retry: false });
  const acksQ = useQuery({ queryKey: keys.crashesAcks, queryFn: api.crashesAcks, retry: false });
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });

  const acks = crashAcksMap(acksQ.data);
  const grouped = groupedFromPayload(crashesQ.data, acks);
  const enrichedAll = useMemo(
    () => enrichGroups(grouped, asRecord(factsQ.data)),
    [grouped, factsQ.data],
  );

  const mods = useMemo(
    () => asArray<Record<string, unknown>>(asRecord(asRecord(factsQ.data).optional).mods),
    [factsQ.data],
  );

  const [topTab, setTopTab] = useState<'inbox' | 'reviewed' | 'tools'>('inbox');
  const [caseTab, setCaseTab] = useState<CaseTab>('fix');
  const [search, setSearch] = useState('');
  const [kindFilter, setKindFilter] = useState<KindFilter>('all');
  const [selectedFp, setSelectedFp] = useState<string>('');
  const [copiedStack, setCopiedStack] = useState(false);
  const [copiedSteps, setCopiedSteps] = useState(false);
  const [verifiedJar, setVerifiedJar] = useState(false);

  const inboxBase = useMemo(
    () =>
      filterEnriched(enrichedAll, {
        search,
        needsReviewOnly: true,
      }),
    [enrichedAll, search],
  );

  const reviewedBase = useMemo(
    () =>
      filterEnriched(enrichedAll, {
        search,
        reviewedOnly: true,
      }),
    [enrichedAll, search],
  );

  const inboxItems = useMemo(
    () => filterEnriched(inboxBase, { kind: kindFilter }),
    [inboxBase, kindFilter],
  );

  const reviewedItems = useMemo(
    () => filterEnriched(reviewedBase, { kind: kindFilter }),
    [reviewedBase, kindFilter],
  );

  const openCount = useMemo(
    () => enrichedAll.filter((r) => r.group.unreviewed > 0).length,
    [enrichedAll],
  );

  const reviewedCount = useMemo(
    () => enrichedAll.filter((r) => !(r.group.unreviewed > 0)).length,
    [enrichedAll],
  );

  const currentList = topTab === 'reviewed' ? reviewedItems : inboxItems;

  useEffect(() => {
    if (currentList.length > 0 && !currentList.some((r) => r.group.fingerprint === selectedFp)) {
      setSelectedFp(currentList[0]!.group.fingerprint);
    }
  }, [currentList, selectedFp]);

  const selectedIndex = Math.max(0, currentList.findIndex((r) => r.group.fingerprint === selectedFp));
  const selected: EnrichedCrash | undefined = currentList[selectedIndex] || currentList[0];

  const file = selected ? (leadMember(selected.group)?.file || '') : '';
  const contextQ = useQuery({
    queryKey: keys.crashContext(file),
    queryFn: () => api.crashContext(file),
    enabled: Boolean(file),
    retry: false,
  });

  const selectedContext = useMemo(() => {
    const payload = asRecord(contextQ.data);
    const inner = asRecord(payload.pre_crash);
    return Object.keys(inner).length > 0 ? inner : payload;
  }, [contextQ.data]);

  const fixPlan = useMemo(
    () => (selected ? buildFixPlan(selected.summary, mods) : null),
    [selected, mods],
  );

  const showVitals = selected ? crashVitalsFinite(selected, selectedContext) : false;

  useEffect(() => {
    if (caseTab === 'vitals' && !showVitals) setCaseTab('fix');
  }, [caseTab, showVitals]);

  const selectAt = useCallback(
    (index: number) => {
      const item = currentList[index];
      if (item) {
        setSelectedFp(item.group.fingerprint);
        setVerifiedJar(false);
      }
    },
    [currentList],
  );
  const queueRef = useRef<HTMLDivElement>(null);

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
  }, [selectedFp]);

  const runCrashInvalidate = () => {
    for (const queryKey of invalidate.afterCrashAck) {
      void queryClient.invalidateQueries({ queryKey });
    }
  };

  const ackMutation = useMutation({
    mutationFn: (payload: { file: string; reviewed: boolean }) => api.ackCrash(payload),
    onSuccess: runCrashInvalidate,
  });

  const ackAllMutation = useMutation({
    mutationFn: () => api.acknowledgeAllCrashes({ scope: 'unreviewed' }),
    onSuccess: runCrashInvalidate,
  });

  const markGroupReviewed = (row: EnrichedCrash) => {
    const file = leadMember(row.group)?.file;
    if (!file) return;
    ackMutation.mutate(
      { file, reviewed: true },
      {
        onSuccess: () => {
          const next = currentList.find((r) => r.group.fingerprint !== row.group.fingerprint);
          if (next) setSelectedFp(next.group.fingerprint);
        },
      },
    );
  };

  const markGroupUnreviewed = (row: EnrichedCrash) => {
    const file = leadMember(row.group)?.file;
    if (!file) return;
    ackMutation.mutate({ file, reviewed: false });
  };

  const handleAcknowledgeAll = () => {
    ackAllMutation.mutate();
  };

  const handleCopyStack = () => {
    if (!selected) return;
    const text = stackFromGroup(selected) || 'No stack in this group.';
    void navigator.clipboard.writeText(text);
    setCopiedStack(true);
    setTimeout(() => setCopiedStack(false), 2000);
  };

  const handleCopySteps = (steps: string[]) => {
    const text = steps.map((s, i) => `${i + 1}. ${s}`).join('\n');
    void navigator.clipboard.writeText(text);
    setCopiedSteps(true);
    setTimeout(() => setCopiedSteps(false), 2000);
  };

  const dayBands = useMemo(() => groupEnrichedByDay(currentList), [currentList]);

  const kindBaseList = topTab === 'reviewed' ? reviewedBase : inboxBase;

  const emptyQueueTitle =
    enrichedAll.length === 0 ? 'No crash groups yet.' : topTab === 'inbox' ? 'Inbox clear.' : 'No matching cases.';

  const stackText = selected ? stackFromGroup(selected) : '';
  const chip = selected ? kindChip(selected.group, selected.summary) : null;
  const modLabel =
    str(selected?.summary.primary_mod_id) ||
    str(selected?.summary.stall_mod_id) ||
    str(selected?.summary.suspect_mod_id) ||
    chip?.label ||
    '—';
  const modFix = asRecord(selected?.summary.mod_fix);
  const installedJar = str(selected?.summary.mod_file) || str(modFix.mod_file);
  const targetVersion = str(modFix.compatible_version) || str(modFix.target_version);
  const detailText = str(selected?.summary.plain_english) || fixPlan?.headline || '';
  const fixSteps = fixPlan?.steps ?? [];
  const confidence = str(selected?.summary.confidence);

  const vitals = useMemo(() => {
    if (!selected) return [];
    const s = selected.summary;
    const c = selectedContext;
    const items: { label: string; value: string }[] = [];
    const mspt = finiteNum(s.mspt) ?? finiteNum(c.mspt);
    if (mspt != null) items.push({ label: 'Tick Duration (MSPT)', value: `${mspt.toFixed(1)} ms` });
    const tps = finiteNum(s.tps) ?? finiteNum(c.tps);
    if (tps != null) items.push({ label: 'TPS', value: tps.toFixed(1) });
    const heap = finiteNum(s.heap_used) ?? finiteNum(c.heap_used_gb);
    if (heap != null) items.push({ label: 'Heap (GB)', value: heap.toFixed(2) });
    const players = finiteNum(s.players) ?? finiteNum(c.players);
    if (players != null) items.push({ label: 'Online Players', value: String(Math.round(players)) });
    const watchdog =
      finiteNum(s.watchdog_tick_ms) ??
      finiteNum(selected.group.members[0] && (selected.group.members[0] as { watchdog_tick_ms?: number }).watchdog_tick_ms);
    if (watchdog != null) items.push({ label: 'Watchdog Tick (ms)', value: String(Math.round(watchdog)) });
    return items;
  }, [selected, selectedContext]);

  if (crashesQ.isError) {
    return (
      <DeskPage>
        <PageHeader
          group="Triage"
          title="Crash Forensics & Inbox"
          sub="Automated crash report ingestion, signature fingerprint deduplication, official Mojang deobfuscation, and actionable fix plans."
        />
        <Plate className="p-8 text-center font-mono">
          <p className="font-heading text-sm font-bold text-foreground m-0">Could not load crashes</p>
        </Plate>
      </DeskPage>
    );
  }

  return (
    <DeskPage>
      <PageHeader
        group="Triage"
        title="Crash Forensics & Inbox"
        sub="Automated crash report ingestion, signature fingerprint deduplication, official Mojang deobfuscation, and actionable fix plans."
      />

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className="p-3 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] flex flex-wrap items-center justify-between gap-3 font-mono text-xs">
          <div className="flex items-center gap-1">
            <button
              type="button"
              onClick={() => setTopTab('inbox')}
              className={cn(
                'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98]',
                topTab === 'inbox'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]',
              )}
            >
              Crash Inbox ({openCount})
            </button>
            <button
              type="button"
              onClick={() => setTopTab('reviewed')}
              className={cn(
                'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98]',
                topTab === 'reviewed'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]',
              )}
            >
              Reviewed Archive ({reviewedCount})
            </button>
            <button
              type="button"
              onClick={() => setTopTab('tools')}
              className={cn(
                'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98]',
                topTab === 'tools'
                  ? 'border-primary bg-primary/10 text-primary'
                  : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]',
              )}
            >
              Tools & Scanner
            </button>
          </div>

          <div className="relative min-w-[14rem] flex-1 sm:flex-initial">
            <Search size={13} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
            <input
              type="text"
              placeholder="Search culprit mod, exception, stack..."
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              className="w-full bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] pl-8 pr-3 py-1.5 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:outline-none focus:border-primary"
            />
          </div>
        </div>

        {topTab !== 'tools' && (
          <div className="px-4 py-2.5 bg-[color:var(--wt-bg3)] flex flex-wrap items-center justify-between gap-2 border-b border-[color:var(--wt-line)] font-mono text-xs">
            <div className="flex items-center gap-1.5">
              <span className="text-muted-foreground text-[0.68rem] uppercase font-bold mr-1">Classification:</span>
              {KIND_FILTERS.map((k) => {
                const count =
                  k.value === 'all'
                    ? kindBaseList.length
                    : filterEnriched(kindBaseList, { kind: k.value }).length;
                return (
                  <button
                    key={k.value}
                    type="button"
                    onClick={() => setKindFilter(k.value)}
                    className={cn(
                      'px-2.5 py-0.5 border text-[0.68rem] uppercase font-bold transition-all cursor-pointer active:scale-[0.98]',
                      kindFilter === k.value
                        ? 'border-primary bg-primary/10 text-primary'
                        : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg0)]',
                    )}
                  >
                    {k.label} ({count})
                  </button>
                );
              })}
            </div>

            <div className="flex items-center gap-3">
              <span className="text-[0.68rem] text-muted-foreground">
                Showing <span className="font-bold text-foreground">{currentList.length}</span> cases
              </span>
              {topTab === 'inbox' && openCount > 0 && (
                <MetaButton
                  type="button"
                  onClick={handleAcknowledgeAll}
                  disabled={!canAckCrashes || ackAllMutation.isPending}
                  title={canAckCrashes ? undefined : VIEW_ONLY_TITLE}
                  className="text-[0.68rem] py-0.5 px-2.5 font-bold active:scale-[0.98]"
                >
                  <Check size={11} className="inline mr-1 text-emerald-400" />
                  Acknowledge All Open ({openCount})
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
                <Wrench className="h-4 w-4 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Crash Report Scanner & Mappings
                </h3>
              </div>
              <Badge variant="outline" className="text-emerald-400 border-emerald-500/40 font-mono text-xs">
                Official Mojang 1.21.1
              </Badge>
            </div>
            <div className="p-4 space-y-4 font-mono text-xs">
              <p className="text-[0.72rem] text-muted-foreground leading-relaxed m-0">
                WatchTower monitors the server&apos;s crash-reports/ directory continuously and matches stack frames against official Mojang deobfuscation maps.
              </p>
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2">
                <span className="font-bold text-foreground block">Trigger Manual Disk Scan</span>
                <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">
                  Force a full re-scan of historical crash report files and regenerate signature fingerprints.
                </p>
                <MetaButton type="button" className="text-xs py-1 px-3 font-bold active:scale-[0.98]">
                  <Search size={12} className="inline mr-1.5 text-primary" />
                  Scan crash-reports/ Folder Now
                </MetaButton>
              </div>
            </div>
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <ShieldAlert className="h-4 w-4 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">Bulk Review & Archival</h3>
              </div>
            </div>
            <div className="p-4 space-y-4 font-mono text-xs">
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2">
                <span className="font-bold text-foreground block">Acknowledge All Unreviewed Crashes</span>
                <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">
                  Move all currently open crash cases into the Reviewed Archive.
                </p>
                <MetaButton
                  type="button"
                  disabled={!canAckCrashes || openCount === 0 || ackAllMutation.isPending}
                  title={canAckCrashes ? undefined : VIEW_ONLY_TITLE}
                  onClick={handleAcknowledgeAll}
                  className="text-xs py-1 px-3 font-bold active:scale-[0.98]"
                >
                  <Check size={12} className="inline mr-1.5 text-emerald-400" />
                  Acknowledge All ({openCount}) Open Crashes
                </MetaButton>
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
                  <Bug className="h-3.5 w-3.5 text-primary shrink-0" />
                  <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                    {topTab === 'reviewed' ? 'Reviewed Archive' : 'Crash Inbox'} ({currentList.length})
                  </h3>
                </div>
                <span className="font-mono text-[0.68rem] text-muted-foreground">
                  <kbd className="border border-border px-1 py-0.2 bg-[color:var(--wt-bg0)] text-foreground">j</kbd> /{' '}
                  <kbd className="border border-border px-1 py-0.2 bg-[color:var(--wt-bg0)] text-foreground">k</kbd> to step
                </span>
              </div>

              <div ref={queueRef} className={QUEUE_BODY}>
              {dayBands.length === 0 ? (
                <div className="p-8 text-center space-y-2 font-mono">
                  <CheckCircle2 size={28} className="mx-auto text-emerald-400" />
                  <p className="font-heading text-sm font-bold text-foreground m-0">{emptyQueueTitle}</p>
                </div>
              ) : (
                dayBands.map((band) => (
                  <div key={band.key} className="border-b border-[color:var(--wt-line)] last:border-b-0">
                    <div className="sticky top-0 z-10 bg-[color:var(--wt-bg0)] px-3.5 py-1.5 border-b border-[color:var(--wt-line)] font-mono text-[0.68rem] uppercase font-bold text-muted-foreground flex items-center justify-between">
                      <span>{band.label}</span>
                      <span>
                        {band.items.length} {band.items.length === 1 ? 'group' : 'groups'}
                      </span>
                    </div>

                    <div className="divide-y divide-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
                      {band.items.map((row) => {
                        const isSelected = row.group.fingerprint === selected?.group.fingerprint;
                        const rowChip = kindChip(row.group, row.summary);
                        const rowMod =
                          str(row.summary.primary_mod_id) ||
                          str(row.summary.stall_mod_id) ||
                          str(row.summary.suspect_mod_id) ||
                          rowChip.label;
                        const title = groupTitle(row.group, row.summary);
                        const preview = str(row.summary.plain_english) || buildFixPlan(row.summary, mods).headline;
                        return (
                          <div
                            key={row.group.fingerprint}
                            data-queue-active={isSelected ? 'true' : undefined}
                            onClick={() => {
                              setSelectedFp(row.group.fingerprint);
                              setVerifiedJar(false);
                            }}
                            className={cn(
                              'p-3.5 sm:p-4 space-y-2 cursor-pointer transition-all',
                              isSelected
                                ? 'bg-primary/10 border-l-3 border-l-primary shadow-inner'
                                : 'hover:bg-[color:var(--wt-bg0)]',
                            )}
                          >
                            <div className="flex items-center justify-between gap-1 text-xs">
                              <div className="flex items-center gap-1.5 min-w-0">
                                <Badge
                                  variant="outline"
                                  className={cn('text-[0.65rem] font-bold px-1.5 py-0 shrink-0', chipToneClass(rowChip.tone))}
                                >
                                  ★ {rowMod}
                                </Badge>
                                {row.group.count > 1 && (
                                  <Badge
                                    variant="outline"
                                    className="text-[0.6rem] font-mono px-1 py-0 border-primary/40 bg-primary/10 text-primary"
                                  >
                                    {row.group.count}×
                                  </Badge>
                                )}
                                {str(row.summary.confidence) && (
                                  <span className="text-[0.7rem] text-muted-foreground font-mono truncate">
                                    {str(row.summary.confidence)}
                                  </span>
                                )}
                              </div>
                              <span className="text-[0.68rem] font-mono text-muted-foreground tabular-nums shrink-0">
                                {formatAge(row.group.last_at)}
                              </span>
                            </div>

                            <h4
                              className={cn(
                                'font-sans text-sm font-semibold m-0 leading-snug',
                                isSelected ? 'text-foreground font-bold' : 'text-foreground/90',
                              )}
                            >
                              {title}
                            </h4>

                            {preview && (
                              <p className="text-xs font-sans text-muted-foreground m-0 line-clamp-1 leading-normal">
                                {preview}
                              </p>
                            )}
                          </div>
                        );
                      })}
                    </div>
                  </div>
                ))
              )}
              </div>
            </Plate>
          </div>

          <div className="lg:col-span-8 space-y-3">
            {selected ? (
              <Plate powerBeam={true} className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className="p-4 sm:p-5 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] space-y-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      {chip && (
                        <Badge
                          variant="outline"
                          className={cn('text-[0.68rem] uppercase font-bold px-2 py-0.5', chipToneClass(chip.tone))}
                        >
                          ★ {modLabel} · {chip.label}
                        </Badge>
                      )}
                      <span className="text-xs text-muted-foreground font-mono">
                        {confidence && `${confidence} · `}
                        {selected.group.count}× Crashes
                        {selected.group.unreviewed > 0 && ` · ${selected.group.unreviewed} unreviewed`}
                      </span>
                    </div>

                    <div className="flex items-center gap-1.5 font-mono text-xs">
                      <button
                        type="button"
                        disabled={selectedIndex <= 0}
                        onClick={() => selectAt(selectedIndex - 1)}
                        className="px-2.5 py-1 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] text-muted-foreground hover:text-foreground disabled:opacity-40 cursor-pointer disabled:cursor-not-allowed transition-colors"
                        title="Previous Crash (k)"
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
                        title="Next Crash (j)"
                      >
                        Next
                        <ChevronRight size={13} className="inline ml-0.5" />
                      </button>
                    </div>
                  </div>

                  <h2 className="m-0 font-sans text-lg sm:text-xl font-bold text-foreground leading-snug">
                    {groupTitle(selected.group, selected.summary)}
                  </h2>

                  {detailText && (
                    <p className="m-0 font-sans text-sm text-muted-foreground leading-relaxed">{detailText}</p>
                  )}

                  <div className="pt-2 flex flex-wrap items-center gap-1.5 border-t border-[color:var(--wt-line)] font-mono text-xs">
                    <button
                      type="button"
                      onClick={() => setCaseTab('fix')}
                      className={cn(
                        'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98] inline-flex items-center gap-1.5',
                        caseTab === 'fix'
                          ? 'border-primary bg-primary/10 text-primary'
                          : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)] hover:text-foreground',
                      )}
                    >
                      <Sparkles size={12} className="text-primary" />
                      <span>1. Actionable Fix & Remediation</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => setCaseTab('stack')}
                      className={cn(
                        'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98] inline-flex items-center gap-1.5',
                        caseTab === 'stack'
                          ? 'border-primary bg-primary/10 text-primary'
                          : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)] hover:text-foreground',
                      )}
                    >
                      <Terminal size={12} />
                      <span>2. Deobfuscated Stack Trace</span>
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
                        <span>3. Pre-Crash Vitals & TPS Chart</span>
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => setCaseTab('details')}
                      className={cn(
                        'px-3 py-1.5 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98] inline-flex items-center gap-1.5',
                        caseTab === 'details'
                          ? 'border-primary bg-primary/10 text-primary'
                          : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)] hover:text-foreground',
                      )}
                    >
                      <FileCode size={12} />
                      <span>{showVitals ? '4' : '3'}. Owning Jar & Technical Details</span>
                    </button>
                  </div>
                </div>

                <div className="p-4 sm:p-5">
                  {caseTab === 'fix' && (
                    <div className="space-y-5">
                      <div
                        className={cn(
                          'p-4 border rounded-none flex flex-col md:flex-row md:items-center justify-between gap-4',
                          chip?.tone === 'warn'
                            ? 'bg-amber-500/10 border-amber-500/40 text-foreground'
                            : chip?.tone === 'danger'
                              ? 'bg-rose-500/10 border-rose-500/40 text-foreground'
                              : 'bg-primary/10 border-primary/40 text-foreground',
                        )}
                      >
                        <div className="space-y-1 max-w-[52ch]">
                          <div className="flex items-center gap-1.5">
                            <Sparkles size={13} className="text-primary" />
                            <span className="font-mono text-xs font-bold uppercase tracking-wide">Recommended Fix</span>
                          </div>
                          <p className="font-sans text-sm font-medium text-foreground leading-relaxed m-0">
                            {fixPlan?.headline || '—'}
                          </p>
                        </div>

                        {selected && isModRelated(selected.group, selected.summary) && (
                          <button
                            type="button"
                            onClick={() => setPage('mods')}
                            className="inline-flex items-center justify-center gap-2 px-3.5 py-2 bg-primary hover:bg-primary/90 text-primary-foreground font-mono text-xs font-bold transition-all cursor-pointer active:scale-[0.98] shrink-0"
                          >
                            <span>Open Mods Desk</span>
                            <ArrowRight size={13} />
                          </button>
                        )}
                      </div>

                      {(installedJar || targetVersion) && (
                        <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 font-mono text-xs">
                          <span className="text-[0.68rem] text-muted-foreground uppercase font-bold block mb-2">
                            Version Upgrade Remediation Path
                          </span>
                          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                            {installedJar && (
                              <div className="p-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
                                <span className="text-muted-foreground text-[0.68rem] block">Installed Mod Jar:</span>
                                <span className="font-bold text-rose-400 text-xs block truncate mt-0.5">{installedJar}</span>
                              </div>
                            )}
                            {targetVersion && (
                              <div className="p-2 border border-emerald-500/40 bg-emerald-500/10">
                                <span className="text-emerald-400 text-[0.68rem] block font-bold">Target Fixed Version:</span>
                                <span className="font-bold text-emerald-400 text-xs block truncate mt-0.5">{targetVersion}</span>
                              </div>
                            )}
                          </div>
                        </div>
                      )}

                      {fixSteps.length > 0 && (
                        <div className="space-y-2.5">
                          <div className="flex items-center justify-between">
                            <span className="font-mono text-xs font-bold text-muted-foreground uppercase tracking-wide">
                              Step-by-Step Remediation Guide
                            </span>
                            <span className="font-mono text-[0.68rem] text-muted-foreground">
                              {fixSteps.length} Actions Required
                            </span>
                          </div>

                          <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] divide-y divide-[color:var(--wt-line)]">
                            {fixSteps.map((step, i) => (
                              <div
                                key={`${i}-${step.slice(0, 24)}`}
                                className="p-3.5 sm:p-4 flex items-start gap-3.5 hover:bg-[color:var(--wt-bg1)] transition-colors"
                              >
                                <span className="flex h-6 w-6 shrink-0 items-center justify-center bg-primary/15 border border-primary/40 font-mono text-xs font-bold text-primary">
                                  {i + 1}
                                </span>
                                <div className="font-sans text-sm text-foreground leading-relaxed pt-0.5">{step}</div>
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
                              disabled={!canAckCrashes || ackMutation.isPending}
                              title={canAckCrashes ? undefined : VIEW_ONLY_TITLE}
                              onClick={() => markGroupUnreviewed(selected)}
                              className="text-xs py-2 px-3.5 bg-primary text-primary-foreground font-mono font-bold active:scale-[0.98] cursor-pointer"
                            >
                              <RotateCcw size={13} className="inline mr-1.5" />
                              Move Back to Crash Inbox
                            </Button>
                          ) : (
                            <Button
                              type="button"
                              disabled={!canAckCrashes || ackMutation.isPending}
                              title={canAckCrashes ? undefined : VIEW_ONLY_TITLE}
                              onClick={() => markGroupReviewed(selected)}
                              className="text-xs py-2 px-3.5 bg-emerald-500 hover:bg-emerald-600 text-white font-mono font-bold active:scale-[0.98] cursor-pointer shadow-sm"
                            >
                              <Check size={13} className="inline mr-1.5" />
                              Mark Crash Reviewed & Advance
                            </Button>
                          )}

                          {fixSteps.length > 0 && (
                            <MetaButton
                              type="button"
                              onClick={() => handleCopySteps(fixSteps)}
                              className="text-xs py-2 px-3 font-mono active:scale-[0.98]"
                            >
                              {copiedSteps ? (
                                <Check size={12} className="inline mr-1.5 text-emerald-400" />
                              ) : (
                                <Copy size={12} className="inline mr-1.5" />
                              )}
                              {copiedSteps ? 'Steps Copied!' : 'Copy Fix Steps'}
                            </MetaButton>
                          )}
                        </div>

                        {installedJar && (
                          <MetaButton
                            type="button"
                            onClick={() => setVerifiedJar(true)}
                            className="text-xs py-2 px-3 text-muted-foreground hover:text-foreground active:scale-[0.98]"
                          >
                            <FileCode size={12} className="inline mr-1.5 text-primary" />
                            {verifiedJar ? `Verified: ${installedJar}` : 'Verify Owning Jar on Disk'}
                          </MetaButton>
                        )}
                      </div>
                    </div>
                  )}

                  {caseTab === 'stack' && (
                    <div className="space-y-3 font-mono text-xs">
                      <div className="flex items-center justify-between">
                        <span className="font-mono text-xs text-muted-foreground uppercase font-bold">
                          Official Mojang Deobfuscated Call Stack
                        </span>
                        <MetaButton
                          type="button"
                          onClick={handleCopyStack}
                          className="text-xs py-1 px-2.5 font-mono active:scale-[0.98]"
                        >
                          {copiedStack ? (
                            <Check size={11} className="inline mr-1 text-emerald-400" />
                          ) : (
                            <Copy size={11} className="inline mr-1" />
                          )}
                          {copiedStack ? 'Stack Trace Copied!' : 'Copy Stack Trace'}
                        </MetaButton>
                      </div>

                      <div className="p-3.5 bg-black/90 border border-[color:var(--wt-line)] font-mono text-xs leading-relaxed text-zinc-300 overflow-x-auto select-all max-h-96 overflow-y-auto">
                        <pre className="m-0 font-mono text-xs text-zinc-300 whitespace-pre">
                          {stackText || 'No stack in this group.'}
                        </pre>
                      </div>
                    </div>
                  )}

                  {caseTab === 'vitals' && showVitals && (
                    <div className="space-y-4 font-mono text-xs">
                      <span className="font-mono text-xs text-muted-foreground uppercase font-bold block">
                        Server Telemetry Snapshot at Crash Timestamp
                      </span>
                      <div className="grid grid-cols-2 sm:grid-cols-4 gap-3">
                        {vitals.map((v) => (
                          <div
                            key={v.label}
                            className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 space-y-1"
                          >
                            <span className="text-[0.68rem] text-muted-foreground block uppercase">{v.label}</span>
                            <span className="font-bold text-foreground text-sm tabular-nums">{v.value}</span>
                          </div>
                        ))}
                      </div>
                    </div>
                  )}

                  {caseTab === 'details' && (
                    <div className="space-y-3 font-mono text-xs">
                      <span className="font-mono text-xs text-muted-foreground uppercase font-bold block">
                        Forensic Metadata & Disk Verification
                      </span>

                      <div className="space-y-2">
                        {selected.group.fingerprint && (
                          <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 space-y-1">
                            <span className="text-muted-foreground text-[0.68rem] block uppercase font-bold">Fingerprint:</span>
                            <span className="text-foreground font-semibold text-xs select-all block">
                              {selected.group.fingerprint}
                            </span>
                          </div>
                        )}

                        {selected.group.members.length > 0 && (
                          <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 space-y-1">
                            <span className="text-muted-foreground text-[0.68rem] block uppercase font-bold">Crash Log Files:</span>
                            {selected.group.members.map((m) => (
                              <span key={m.file} className="text-foreground font-semibold text-xs select-all block">
                                {m.file}
                              </span>
                            ))}
                          </div>
                        )}

                        {str(selected.summary.failure_kind ?? selected.group.failure_kind) && (
                          <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 space-y-1">
                            <span className="text-muted-foreground text-[0.68rem] block uppercase font-bold">Failure Kind:</span>
                            <span className="text-foreground font-semibold text-xs block">
                              {str(selected.summary.failure_kind ?? selected.group.failure_kind)}
                            </span>
                          </div>
                        )}

                        {selected.group.last_at && (
                          <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 space-y-1">
                            <span className="text-muted-foreground text-[0.68rem] block uppercase font-bold">Last Occurrence:</span>
                            <span className="text-foreground font-semibold text-xs block">
                              {formatAge(selected.group.last_at)} ({selected.group.last_at})
                            </span>
                          </div>
                        )}
                      </div>
                    </div>
                  )}
                </div>
              </Plate>
            ) : (
              <Plate className="p-12 text-center space-y-2 bg-[color:var(--wt-bg1)] font-mono">
                <CheckCircle2 size={36} className="mx-auto text-emerald-400" />
                <h3 className="font-heading text-base font-bold text-foreground m-0">No Crash Case Selected</h3>
                <p className="text-xs text-muted-foreground max-w-[32ch] mx-auto m-0">
                  Select a crash group from the inbox on the left to review its forensic case file and remediation steps.
                </p>
              </Plate>
            )}
          </div>
        </div>
      )}
    </DeskPage>
  );
}
