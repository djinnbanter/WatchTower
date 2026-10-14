import { useState, useMemo, useEffect, useRef } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useVirtualizer } from '@tanstack/react-virtual';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { MetaButton } from '@/components/ui/desk';
import {
  Search,
  Copy,
  Download,
  Check,
  ChevronDown,
  ChevronUp,
  FileText,
  Pin,
  AlertTriangle,
  Terminal,
  Code,
  Columns3,
} from 'lucide-react';
import { cn, asArray, asRecord, str } from '@/lib/utils';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import {
  buildVirtualItems,
  filterEntries,
  findMatchIndexes,
  findProblemIndexes,
  newestFirst,
  parseMcLog,
} from '@/features/logs/parse-mc-log';
import type { LogFile, LogLevel as ParsedLevel, VirtualLogItem } from '@/features/logs/types';
import { ALL_LEVELS, PROBLEM_LEVELS } from '@/features/logs/types';

type ToolbarLevel = 'ALL' | 'PROBLEMS' | 'ERROR' | 'WARN' | 'INFO' | 'DEBUG' | 'CHAT';

interface ColumnConfig {
  line: boolean;
  time: boolean;
  level: boolean;
  thread: boolean;
  actions: boolean;
}

function tailToApi(desk: '100' | '500' | '1000' | 'ALL'): number {
  if (desk === '100') return 100;
  if (desk === '500') return 500;
  if (desk === '1000') return 1000;
  return 10_000;
}

function formatLogBytes(n: number): string {
  if (!Number.isFinite(n) || n < 0) return '—';
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(1)} MB`;
}

function pickDefaultFile(files: LogFile[], preferred: string | null): string | null {
  if (preferred && files.some((f) => f.name === preferred)) return preferred;
  const latest = files.find((f) => f.name === 'latest.log');
  if (latest) return latest.name;
  const sorted = files.slice().sort((a, b) => b.mtime - a.mtime);
  return sorted[0]?.name ?? null;
}

function levelsForToolbar(level: ToolbarLevel): Set<ParsedLevel> {
  if (level === 'ALL' || level === 'CHAT') return new Set(ALL_LEVELS);
  if (level === 'PROBLEMS') return new Set(PROBLEM_LEVELS);
  if (level === 'ERROR' || level === 'WARN' || level === 'INFO' || level === 'DEBUG') {
    return new Set([level]);
  }
  return new Set(PROBLEM_LEVELS);
}

function isChatEntry(message: string): boolean {
  return message.trimStart().startsWith('<');
}

function formatTime(ts: string | undefined): string {
  if (!ts) return '—';
  const m = /(\d{1,2}:\d{2}(?::\d{2})?)/.exec(ts);
  return m ? m[1] : ts.slice(0, 8);
}

export function Logs() {
  const [selectedFile, setSelectedFile] = useState<string | null>(null);
  const [level, setLevel] = useState<ToolbarLevel>('ALL');
  const [threadFilter, setThreadFilter] = useState('ALL');
  const [search, setSearch] = useState('');
  const [tailLimit, setTailLimit] = useState<'100' | '500' | '1000' | 'ALL'>('500');
  const [isFollowLive, setIsFollowLive] = useState(true);
  const [copied, setCopied] = useState(false);
  const [copiedStackId, setCopiedStackId] = useState<number | null>(null);
  const [expandedStackIds, setExpandedStackIds] = useState<number[]>([]);
  const [currentMatchIdx, setCurrentMatchIdx] = useState(0);

  const [columns, setColumns] = useState<ColumnConfig>({
    line: true,
    time: true,
    level: true,
    thread: true,
    actions: true,
  });
  const [showColumnChooser, setShowColumnChooser] = useState(false);
  const columnChooserRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const handleClickOutside = (e: MouseEvent) => {
      if (columnChooserRef.current && !columnChooserRef.current.contains(e.target as Node)) {
        setShowColumnChooser(false);
      }
    };
    document.addEventListener('mousedown', handleClickOutside);
    return () => document.removeEventListener('mousedown', handleClickOutside);
  }, []);

  const searchInputRef = useRef<HTMLInputElement>(null);
  const consoleContainerRef = useRef<HTMLDivElement>(null);

  const tail = tailToApi(tailLimit);

  const indexQ = useQuery({ queryKey: keys.logsIndex, queryFn: api.logsIndex, retry: false });
  const files = useMemo(
    () => asArray<LogFile>(asRecord(indexQ.data).files),
    [indexQ.data],
  );

  useEffect(() => {
    if (!files.length) return;
    const next = pickDefaultFile(files, selectedFile);
    if (next && next !== selectedFile) setSelectedFile(next);
  }, [files]); // eslint-disable-line react-hooks/exhaustive-deps

  const contentQ = useQuery({
    queryKey: keys.logsContent(selectedFile ?? '', tail),
    queryFn: () => api.logsContent(selectedFile!, tail),
    enabled: !!selectedFile,
    retry: false,
  });

  const content = str(asRecord(contentQ.data).content);
  const parsed = useMemo(() => parseMcLog(content), [content]);

  const visible = useMemo(() => {
    let entries = newestFirst(filterEntries(parsed.entries, levelsForToolbar(level), search));
    if (threadFilter !== 'ALL') {
      entries = entries.filter((e) => (e.thread || '') === threadFilter);
    }
    if (level === 'CHAT') {
      entries = entries.filter((e) => isChatEntry(e.message));
    }
    return entries;
  }, [parsed.entries, level, search, threadFilter]);

  const { items } = useMemo(() => buildVirtualItems(visible), [visible]);
  const matchIndexes = useMemo(() => findMatchIndexes(items, search), [items, search]);
  const problemIndexes = useMemo(() => findProblemIndexes(items), [items]);

  const allThreads = useMemo(() => {
    const set = new Set<string>();
    for (const entry of parsed.entries) {
      if (entry.thread) set.add(entry.thread);
    }
    return Array.from(set);
  }, [parsed.entries]);

  const counts = useMemo(() => {
    const c: Record<ToolbarLevel, number> = {
      ALL: parsed.entries.length,
      PROBLEMS: 0,
      ERROR: parsed.counts.ERROR + parsed.counts.FATAL,
      WARN: parsed.counts.WARN,
      INFO: parsed.counts.INFO,
      DEBUG: parsed.counts.DEBUG,
      CHAT: 0,
    };
    for (const entry of parsed.entries) {
      if (PROBLEM_LEVELS.includes(entry.level)) c.PROBLEMS++;
      if (isChatEntry(entry.message)) c.CHAT++;
    }
    return c;
  }, [parsed.entries, parsed.counts]);

  const virtualizer = useVirtualizer({
    count: items.length,
    getScrollElement: () => consoleContainerRef.current,
    estimateSize: (i) => {
      const item = items[i];
      if (!item) return 28;
      if (item.kind === 'entry' && item.entry.lines.length > 1 && expandedStackIds.includes(item.entry.id)) {
        return 160;
      }
      return 36;
    },
    overscan: 12,
  });

  useEffect(() => {
    if (matchIndexes.length > 0 && currentMatchIdx >= matchIndexes.length) {
      setCurrentMatchIdx(0);
    }
  }, [matchIndexes, currentMatchIdx]);

  useEffect(() => {
    virtualizer.measure();
  }, [expandedStackIds]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!isFollowLive || items.length === 0) return;
    const liveIndex = items.findIndex((i) => i.kind === 'entry');
    virtualizer.scrollToIndex(Math.max(0, liveIndex), { align: 'start' });
  }, [items.length, isFollowLive]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (matchIndexes.length > 0 && matchIndexes[currentMatchIdx] !== undefined) {
      virtualizer.scrollToIndex(matchIndexes[currentMatchIdx]!, { align: 'center' });
    }
  }, [currentMatchIdx, matchIndexes]); // eslint-disable-line react-hooks/exhaustive-deps

  const hasParsedEntries = parsed.entries.length > 0;
  const isFilterMiss = hasParsedEntries && visible.length === 0;

  const handleJumpNextProblem = () => {
    if (!problemIndexes.length) return;
    virtualizer.scrollToIndex(problemIndexes[0]!, { align: 'center' });
  };

  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      const isInput = ['input', 'textarea', 'select'].includes((e.target as HTMLElement)?.tagName?.toLowerCase());
      if (e.key === '/' && !isInput) {
        e.preventDefault();
        searchInputRef.current?.focus();
        searchInputRef.current?.select();
      } else if (!isInput && e.key === 'n') {
        if (matchIndexes.length > 0) {
          e.preventDefault();
          setCurrentMatchIdx((prev) => (prev + 1) % matchIndexes.length);
        }
      } else if (!isInput && e.key === 'p') {
        if (matchIndexes.length > 0) {
          e.preventDefault();
          setCurrentMatchIdx((prev) => (prev - 1 + matchIndexes.length) % matchIndexes.length);
        }
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [matchIndexes.length]);

  const toggleStack = (id: number) => {
    setExpandedStackIds((prev) =>
      prev.includes(id) ? prev.filter((i) => i !== id) : [...prev, id],
    );
  };

  const handleCopyLogs = () => {
    const text = visible.map((e) => e.lines.join('\n')).join('\n');
    void navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  };

  const handleCopySingleStack = (id: number, stackText: string) => {
    void navigator.clipboard.writeText(stackText);
    setCopiedStackId(id);
    setTimeout(() => setCopiedStackId(null), 2000);
  };

  const handleDownload = () => {
    const text = visible.map((e) => e.lines.join('\n')).join('\n');
    const blob = new Blob([text], { type: 'text/plain' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = selectedFile ?? 'log.txt';
    a.click();
    URL.revokeObjectURL(url);
  };

  const renderHighlightedMessage = (msg: string) => {
    if (!search.trim()) return msg;
    const parts = msg.split(new RegExp(`(${search.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')})`, 'gi'));
    return (
      <>
        {parts.map((part, i) =>
          part.toLowerCase() === search.toLowerCase() ? (
            <mark key={i} className="bg-primary/40 text-primary-foreground font-bold px-1 rounded-sm">
              {part}
            </mark>
          ) : (
            part
          ),
        )}
      </>
    );
  };

  const renderEntryRow = (item: VirtualLogItem & { kind: 'entry' }, viIndex: number) => {
    const entry = item.entry;
    const isError = entry.level === 'ERROR' || entry.level === 'FATAL';
    const isWarn = entry.level === 'WARN';
    const isChat = isChatEntry(entry.message);
    const isDebug = entry.level === 'DEBUG';
    const hasStack = entry.lines.length > 1;
    const stackText = entry.lines.slice(1).join('\n');
    const isExpanded = expandedStackIds.includes(entry.id);
    const isMatchFocus = matchIndexes[currentMatchIdx] === viIndex;
    const displayLevel = isChat ? 'CHAT' : entry.level;

    return (
      <div
        className={cn(
          'py-1.5 px-2.5 transition-all flex flex-col gap-1 border-l-3',
          isMatchFocus
            ? 'bg-primary/20 border-l-primary'
            : isError
              ? 'bg-gradient-to-r from-rose-500/15 via-rose-500/5 to-transparent border-l-rose-500 hover:from-rose-500/22'
              : isWarn
                ? 'bg-gradient-to-r from-amber-500/12 via-amber-500/4 to-transparent border-l-amber-500 hover:from-amber-500/20'
                : 'border-l-transparent hover:bg-[color:var(--wt-bg1)]',
        )}
      >
        <div className="flex items-start gap-3 leading-relaxed text-xs">
          {columns.line && (
            <span
              className={cn(
                'select-none text-[0.68rem] w-10 text-right shrink-0 font-mono pt-0.5',
                isError
                  ? 'text-rose-600 dark:text-rose-400 font-semibold'
                  : isWarn
                    ? 'text-amber-600 dark:text-amber-400 font-semibold'
                    : 'text-muted-foreground/70',
              )}
            >
              L{String(entry.id + 1).padStart(3, '0')}
            </span>
          )}

          {columns.time && (
            <span
              className={cn(
                'shrink-0 text-[0.7rem] tabular-nums w-16 font-mono pt-0.5',
                isError
                  ? 'text-rose-700 dark:text-rose-300'
                  : isWarn
                    ? 'text-amber-700 dark:text-amber-300'
                    : 'text-muted-foreground',
              )}
            >
              {formatTime(entry.ts)}
            </span>
          )}

          {columns.level && (
            <div className="w-14 shrink-0 flex justify-center pt-0.5">
              <span
                className={cn(
                  'w-full text-center text-[0.6rem] font-bold py-0.5 px-1 font-mono uppercase border rounded-none tracking-wider',
                  isError
                    ? 'border-rose-500/60 bg-rose-500/15 text-rose-700 dark:text-rose-300 shadow-sm'
                    : isWarn
                      ? 'border-amber-500/60 bg-amber-500/15 text-amber-700 dark:text-amber-300 shadow-sm'
                      : isChat
                        ? 'border-cyan-500/50 bg-cyan-500/10 text-cyan-700 dark:text-cyan-300'
                        : isDebug
                          ? 'border-purple-500/50 bg-purple-500/10 text-purple-700 dark:text-purple-300'
                          : 'border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] text-foreground',
                )}
              >
                {displayLevel}
              </span>
            </div>
          )}

          {columns.thread && (
            <span
              className={cn(
                'shrink-0 text-[0.68rem] w-36 text-right truncate font-mono pt-0.5',
                isError
                  ? 'text-rose-700/80 dark:text-rose-300/80'
                  : isWarn
                    ? 'text-amber-700/80 dark:text-amber-300/80'
                    : 'text-muted-foreground',
              )}
              title={entry.thread}
            >
              [{entry.thread || '—'}]
            </span>
          )}

          <span
            className={cn(
              'flex-1 min-w-0 break-all text-xs font-mono pt-0.5',
              isError
                ? 'text-rose-950 dark:text-rose-100 font-medium'
                : isWarn
                  ? 'text-amber-950 dark:text-amber-100 font-medium'
                  : isChat
                    ? 'text-cyan-700 dark:text-cyan-200'
                    : 'text-foreground',
            )}
          >
            {renderHighlightedMessage(entry.message)}
          </span>

          {columns.actions && (
            <div className="w-24 shrink-0 flex justify-end">
              {hasStack && (
                <button
                  type="button"
                  onClick={() => toggleStack(entry.id)}
                  className="px-2 py-0.5 border border-rose-500/50 bg-rose-500/15 hover:bg-rose-500/25 text-rose-700 dark:text-rose-200 text-[0.65rem] font-bold transition-colors cursor-pointer shrink-0 inline-flex items-center gap-1 active:scale-[0.98] shadow-sm"
                >
                  <Code size={11} />
                  <span>{isExpanded ? 'Hide Trace' : '+ View Trace'}</span>
                </button>
              )}
            </div>
          )}
        </div>

        {hasStack && isExpanded && (
          <div className="ml-10 sm:ml-44 mt-1 mb-2 p-3 bg-[color:var(--wt-bg1)] border border-rose-500/40 space-y-2">
            <div className="flex items-center justify-between border-b border-[color:var(--wt-line)] pb-1.5 text-[0.68rem]">
              <span className="text-rose-600 dark:text-rose-400 font-bold uppercase inline-flex items-center gap-1">
                <Terminal size={12} />
                Stack Trace
              </span>
              <MetaButton
                type="button"
                onClick={() => handleCopySingleStack(entry.id, stackText)}
                className="text-[0.65rem] py-0.5 px-2 active:scale-[0.98]"
              >
                {copiedStackId === entry.id ? (
                  <Check size={11} className="inline mr-1 text-emerald-400" />
                ) : (
                  <Copy size={11} className="inline mr-1" />
                )}
                {copiedStackId === entry.id ? 'Copied Stack' : 'Copy Stack'}
              </MetaButton>
            </div>

            <pre className="m-0 font-mono text-[0.72rem] leading-relaxed text-foreground/90 overflow-x-auto select-all whitespace-pre">
              {stackText}
            </pre>
          </div>
        )}
      </div>
    );
  };

  return (
    <DeskPage>
      <PageHeader
        group="Triage"
        title="Live Server Logs"
        sub="Continuous tail stream of latest.log, precision regex search, severity filters, and deobfuscated stack trace inspection."
      />

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className="p-3 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] flex flex-wrap items-center justify-between gap-3 font-mono text-xs">
          <div className="flex items-center gap-2">
            {indexQ.isError ? (
              <Plate className="px-3 py-2 font-mono text-xs text-foreground">Could not load logs</Plate>
            ) : (
              <div className="flex items-center gap-1.5 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] px-2 py-1">
                <FileText size={13} className="text-primary shrink-0" />
                <select
                  value={selectedFile ?? ''}
                  onChange={(e) => setSelectedFile(e.target.value)}
                  disabled={!files.length}
                  className="bg-transparent text-foreground font-mono text-xs focus:outline-none cursor-pointer pr-2"
                >
                  {files.map((f) => (
                    <option key={f.name} value={f.name} className="bg-[color:var(--wt-bg1)] text-foreground">
                      {f.name} ({formatLogBytes(f.size)})
                    </option>
                  ))}
                </select>
              </div>
            )}

            <div className="hidden sm:flex items-center gap-1.5 px-2 py-1 border border-emerald-500/40 bg-emerald-500/10 text-emerald-400 text-[0.68rem] font-bold">
              <span className="h-1.5 w-1.5 rounded-full bg-emerald-400 animate-pulse" />
              <span>Live Streaming</span>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <div className="flex items-center gap-1 text-muted-foreground text-xs">
              <span className="text-[0.68rem]">Tail:</span>
              <select
                value={tailLimit}
                onChange={(e) => setTailLimit(e.target.value as '100' | '500' | '1000' | 'ALL')}
                className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] px-1.5 py-0.5 text-foreground focus:outline-none text-xs"
              >
                <option value="100">100 lines</option>
                <option value="500">500 lines</option>
                <option value="1000">1,000 lines</option>
                <option value="ALL">All buffer</option>
              </select>
            </div>

            <button
              type="button"
              onClick={() => setIsFollowLive(!isFollowLive)}
              className={cn(
                'px-2.5 py-1 border text-xs font-bold transition-all cursor-pointer active:scale-[0.98] inline-flex items-center gap-1',
                isFollowLive
                  ? 'border-primary bg-primary text-primary-foreground'
                  : 'border-[color:var(--wt-line)] text-muted-foreground hover:text-foreground',
              )}
            >
              <Pin size={11} className={isFollowLive ? 'text-primary-foreground' : 'text-muted-foreground'} />
              <span>{isFollowLive ? 'Follow Live' : 'Pin Auto-scroll'}</span>
            </button>

            <div className="relative" ref={columnChooserRef}>
              <MetaButton
                type="button"
                onClick={() => setShowColumnChooser(!showColumnChooser)}
                className={cn(
                  'text-xs py-1 px-2.5 font-bold active:scale-[0.98]',
                  showColumnChooser ? 'bg-[color:var(--wt-bg2)] text-foreground border-primary' : '',
                )}
              >
                <Columns3 size={11} className="inline mr-1 text-primary" />
                Columns
                <ChevronDown size={10} className="inline ml-1 opacity-70" />
              </MetaButton>

              {showColumnChooser && (
                <div className="absolute right-0 top-full mt-1.5 w-48 bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] shadow-xl z-50 p-2.5 space-y-2 font-mono text-xs">
                  <div className="flex items-center justify-between border-b border-[color:var(--wt-line)] pb-1.5 text-[0.68rem] font-bold text-muted-foreground uppercase">
                    <span>Visible Columns</span>
                    <button
                      type="button"
                      onClick={() =>
                        setColumns({ line: true, time: true, level: true, thread: true, actions: true })
                      }
                      className="text-primary hover:underline text-[0.62rem] lowercase font-normal cursor-pointer"
                    >
                      reset
                    </button>
                  </div>

                  <div className="space-y-1.5 text-xs text-foreground">
                    {(
                      [
                        ['line', 'Line Number'],
                        ['time', 'Timestamp'],
                        ['level', 'Severity Tag'],
                        ['thread', 'Thread Name'],
                        ['actions', 'Actions / Trace'],
                      ] as const
                    ).map(([key, label]) => (
                      <label
                        key={key}
                        className="flex items-center gap-2 cursor-pointer hover:bg-[color:var(--wt-bg0)] p-1 transition-colors"
                      >
                        <input
                          type="checkbox"
                          checked={columns[key]}
                          onChange={(e) => setColumns((c) => ({ ...c, [key]: e.target.checked }))}
                          className="rounded border-[color:var(--wt-line)] text-primary focus:ring-0 cursor-pointer"
                        />
                        <span>{label}</span>
                      </label>
                    ))}
                  </div>
                </div>
              )}
            </div>

            <MetaButton
              type="button"
              onClick={handleCopyLogs}
              className="text-xs py-1 px-2.5 font-bold active:scale-[0.98]"
            >
              {copied ? <Check size={11} className="inline mr-1 text-emerald-400" /> : <Copy size={11} className="inline mr-1" />}
              {copied ? 'Copied Visible' : 'Copy Logs'}
            </MetaButton>

            <MetaButton
              type="button"
              onClick={handleDownload}
              className="text-xs py-1 px-2.5 font-bold active:scale-[0.98]"
            >
              <Download size={11} className="inline mr-1" />
              Download .log
            </MetaButton>
          </div>
        </div>

        <div className="p-3 bg-[color:var(--wt-bg3)] border-b border-[color:var(--wt-line)] flex flex-wrap items-center justify-between gap-3 font-mono text-xs">
          <div className="flex flex-wrap items-center gap-1">
            {(
              [
                { id: 'ALL', label: 'All' },
                { id: 'PROBLEMS', label: '⚠ Problems Only' },
                { id: 'ERROR', label: 'Errors' },
                { id: 'WARN', label: 'Warnings' },
                { id: 'INFO', label: 'Info' },
                { id: 'DEBUG', label: 'Debug' },
                { id: 'CHAT', label: 'Chat' },
              ] as const
            ).map((l) => (
              <button
                key={l.id}
                type="button"
                onClick={() => setLevel(l.id)}
                className={cn(
                  'px-2.5 py-0.5 border text-[0.68rem] uppercase font-bold transition-all cursor-pointer active:scale-[0.98]',
                  level === l.id
                    ? l.id === 'ERROR' || l.id === 'PROBLEMS'
                      ? 'border-rose-500/60 bg-rose-500/15 text-rose-400'
                      : l.id === 'WARN'
                        ? 'border-amber-500/60 bg-amber-500/15 text-amber-400'
                        : 'border-primary bg-primary/10 text-primary'
                    : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg0)]',
                )}
              >
                {l.label} ({counts[l.id]})
              </button>
            ))}
          </div>

          <div className="flex flex-wrap items-center gap-2 min-w-0">
            <div className="flex items-center gap-1 text-muted-foreground text-xs">
              <span className="text-[0.68rem]">Thread:</span>
              <select
                value={threadFilter}
                onChange={(e) => setThreadFilter(e.target.value)}
                className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-1.5 py-0.5 text-foreground focus:outline-none text-xs"
              >
                <option value="ALL">All Threads</option>
                {allThreads.map((t) => (
                  <option key={t} value={t}>
                    {t}
                  </option>
                ))}
              </select>
            </div>

            <div className="relative min-w-[14rem]">
              <Search size={13} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
              <input
                ref={searchInputRef}
                type="text"
                placeholder="Search or regex (press '/' to focus)..."
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                className="w-full bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] pl-8 pr-3 py-1 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:outline-none focus:border-primary"
              />
            </div>

            {search.trim() && matchIndexes.length > 0 && (
              <div className="flex items-center gap-1 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-2 py-0.5 text-[0.68rem] text-muted-foreground">
                <span className="font-bold text-foreground">
                  {currentMatchIdx + 1} / {matchIndexes.length}
                </span>
                <button
                  type="button"
                  onClick={() => setCurrentMatchIdx((prev) => (prev - 1 + matchIndexes.length) % matchIndexes.length)}
                  className="p-0.5 hover:text-foreground cursor-pointer"
                  title="Previous match (p)"
                >
                  <ChevronUp size={12} />
                </button>
                <button
                  type="button"
                  onClick={() => setCurrentMatchIdx((prev) => (prev + 1) % matchIndexes.length)}
                  className="p-0.5 hover:text-foreground cursor-pointer"
                  title="Next match (n)"
                >
                  <ChevronDown size={12} />
                </button>
              </div>
            )}

            {counts.PROBLEMS > 0 && (
              <MetaButton
                type="button"
                onClick={handleJumpNextProblem}
                className="text-[0.68rem] py-0.5 px-2 text-amber-400 border-amber-500/40 hover:bg-amber-500/10 active:scale-[0.98]"
                title="Jump directly to first problem"
              >
                <AlertTriangle size={11} className="inline mr-1 text-amber-400" />
                Jump to Problem ({counts.PROBLEMS})
              </MetaButton>
            )}
          </div>
        </div>

        <div className="bg-[color:var(--wt-bg0)] text-foreground font-mono text-xs select-text">
          <div className="px-4 py-2 bg-[color:var(--wt-bg3)] border-b border-[color:var(--wt-line)] flex items-center justify-between text-[0.68rem] text-muted-foreground">
            <span>
              LOG CONSOLE · {selectedFile ?? '—'} · Showing{' '}
              <span className="font-bold text-foreground">{visible.length}</span> lines
            </span>
            <span className="text-muted-foreground">
              Shortcuts: <kbd className="border border-[color:var(--wt-line)] px-1 py-0.2 bg-[color:var(--wt-bg0)] text-foreground">/</kbd> search ·{' '}
              <kbd className="border border-[color:var(--wt-line)] px-1 py-0.2 bg-[color:var(--wt-bg0)] text-foreground">n</kbd>/
              <kbd className="border border-[color:var(--wt-line)] px-1 py-0.2 bg-[color:var(--wt-bg0)] text-foreground">p</kbd> step
            </span>
          </div>

          <div className="px-3 py-1.5 bg-[color:var(--wt-bg3)] border-b border-[color:var(--wt-line)] flex items-center gap-3 text-[0.65rem] text-muted-foreground font-mono uppercase tracking-wider font-bold">
            {columns.line && <span className="w-10 text-right shrink-0">Line</span>}
            {columns.time && <span className="w-16 shrink-0">Time</span>}
            {columns.level && <span className="w-14 text-center shrink-0">Level</span>}
            {columns.thread && <span className="w-36 text-right shrink-0">Thread</span>}
            <span className="flex-1">Message</span>
            {columns.actions && <span className="w-24 text-right shrink-0">Actions</span>}
          </div>

          {contentQ.isError ? (
            <Plate className="p-6 font-mono text-sm text-foreground">Could not load log</Plate>
          ) : (
            <div
              ref={consoleContainerRef}
              className="max-h-[640px]"
              style={{ overflow: 'auto', overscrollBehavior: 'contain' }}
            >
              {isFilterMiss ? (
                <div className="p-12 text-center space-y-2 text-muted-foreground">
                  <Search size={28} className="mx-auto text-muted-foreground opacity-50" />
                  <p className="font-heading text-sm font-bold text-foreground m-0">No Matching Log Lines</p>
                  <p className="text-xs max-w-[32ch] mx-auto m-0">
                    No log entries matched your filter or search query. Try clearing the search or switching severity.
                  </p>
                </div>
              ) : visible.length > 0 ? (
                <div className="relative p-2" style={{ height: virtualizer.getTotalSize() }}>
                  {virtualizer.getVirtualItems().map((vi) => {
                    const item = items[vi.index];
                    if (!item || item.kind !== 'entry') return null;
                    return (
                      <div
                        key={item.entry.id}
                        style={{
                          position: 'absolute',
                          top: 0,
                          left: 0,
                          width: '100%',
                          transform: `translateY(${vi.start}px)`,
                        }}
                      >
                        {renderEntryRow(item, vi.index)}
                      </div>
                    );
                  })}
                </div>
              ) : null}
            </div>
          )}
        </div>
      </Plate>
    </DeskPage>
  );
}
