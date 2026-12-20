import { useCallback, useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { useQuery } from '@tanstack/react-query';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireLogsContent, WireLogsList } from '../../api/wire.gen';
import { hrefFor, logsParams } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { formatBytes } from '../../kit/format';
import { Panel } from '../../kit/Panel';
import { Toggle } from '../../kit/Toggle';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { useToast } from '../../kit/Toast';
import { copyText } from '../../lib/copyText';
import { parseMcLog } from './parseLog';
import {
  buildDisplayItems,
  foldCountLabel,
  entriesLabel,
  foldStack,
  isChattyInfo,
  levelTag,
  shortLoggerName,
  stackLineKind,
  stepErrorIndex,
  type DisplayItem,
} from './fold';
import {
  RAW_LOG_VIEWER_TEXT,
  SEARCH_PLACEHOLDER,
  buildLogsView,
  emptyLogText,
  formatLinesForExport,
  pickDefaultLogFile,
  readAtLabel,
  shouldFetchRawLog,
  stepMatchIndex,
  type LogLevelFilter,
  type LogOrder,
  type LogsColumn,
} from './view';
import './logs.css';

/** 0 means the whole file (the server caps it). */
const TAIL_OPTIONS = [0, 100, 500, 1000, 10000] as const;

const NO_ITEMS: DisplayItem[] = [];
type TailOption = (typeof TAIL_OPTIONS)[number];

function clockNow(): string {
  const d = new Date();
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  const ss = String(d.getSeconds()).padStart(2, '0');
  return `${hh}:${mm}:${ss}`;
}

function isTypingTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  const tag = target.tagName;
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
  return target.isContentEditable;
}

/** Within a couple of lines of the end the log is being followed. */
function isNearEnd(el: HTMLElement, order: LogOrder): boolean {
  return order === 'oldest' ? el.scrollHeight - el.scrollTop - el.clientHeight < 48 : el.scrollTop < 48;
}

export default function LogsPage() {
  const search = useSearch();
  const { file: urlFile } = logsParams(search);
  const { session } = useSession();
  const toast = useToast();

  const [selectedFile, setSelectedFile] = useState<string | null>(null);
  const [tail, setTail] = useState<TailOption>(0);
  const [order, setOrder] = useState<LogOrder>('oldest');
  const [level, setLevel] = useState<LogLevelFilter>('all');
  const [thread, setThread] = useState('all');
  const [query, setQuery] = useState('');
  const [regex, setRegex] = useState(false);
  const [matchIndex, setMatchIndex] = useState(0);
  const [follow, setFollow] = useState(true);
  const [pausedAt, setPausedAt] = useState<string | null>(null);
  const [openStacks, setOpenStacks] = useState<Record<number, boolean>>({});
  const [openGroups, setOpenGroups] = useState<Record<string, boolean>>({});
  const [wrap, setWrap] = useState(true);
  const [problemCursor, setProblemCursor] = useState<number | null>(null);
  const [focusId, setFocusId] = useState<number | null>(null);
  const [cols, setCols] = useState<Record<LogsColumn, boolean>>({
    time: true,
    level: true,
    thread: true,
  });
  const [tabVisible, setTabVisible] = useState(() =>
    typeof document === 'undefined' ? true : document.visibilityState === 'visible',
  );

  const searchInputRef = useRef<HTMLInputElement>(null);
  const colsDetailsRef = useRef<HTMLDetailsElement>(null);
  const rowRefs = useRef<Map<number, HTMLLIElement>>(new Map());
  const prevUrlFileRef = useRef<string | undefined>(urlFile);
  const scrollRef = useRef<HTMLDivElement | null>(null);
  /** True while the reader sits at the end of the log; scrolling up lets go. */
  const pinnedRef = useRef(true);

  useEffect(() => {
    document.title = 'Logs, WatchTower';
  }, []);

  const listQ = useQuery({
    queryKey: KEYS.logsList,
    queryFn: () => getJson<WireLogsList>('/api/logs/list'),
    refetchInterval: POLL.slow,
  });

  const files = useMemo(() => listQ.data?.files ?? [], [listQ.data]);

  useEffect(() => {
    if (!files.length) return;
    const urlChanged = prevUrlFileRef.current !== urlFile;
    prevUrlFileRef.current = urlFile;
    const currentValid = selectedFile !== null && files.some((f) => f.name === selectedFile);
    if (!currentValid || urlChanged) {
      const next = pickDefaultLogFile(files, urlFile ?? selectedFile);
      if (next && next !== selectedFile) {
        setSelectedFile(next);
        setOpenStacks({});
        setFocusId(null);
        setMatchIndex(0);
      }
    }
  }, [files, urlFile, selectedFile]);

  const roleAllowsRaw = session?.role === 'owner' || session?.role === 'admin';
  const canReadRaw = shouldFetchRawLog(session?.role, selectedFile);
  const selectedMeta = files.find((f) => f.name === selectedFile);
  const canFollowFile = selectedFile === 'latest.log' && !selectedMeta?.gz;
  const isFollowingLive = follow && canFollowFile && tabVisible && canReadRaw;

  const contentQ = useQuery({
    queryKey: KEYS.logsContent(selectedFile ?? '', tail),
    queryFn: () =>
      getJson<WireLogsContent>('/api/logs/content', {
        file: selectedFile!,
        tail: String(tail),
      }),
    enabled: canReadRaw,
    refetchInterval: isFollowingLive ? POLL.live : false,
  });

  const { refetch: refetchContent } = contentQ;
  useEffect(() => {
    function onVisibility() {
      const visible = document.visibilityState === 'visible';
      setTabVisible(visible);
      if (visible && follow && canFollowFile && canReadRaw) {
        void refetchContent();
      }
    }
    document.addEventListener('visibilitychange', onVisibility);
    return () => document.removeEventListener('visibilitychange', onVisibility);
  }, [follow, canFollowFile, canReadRaw, refetchContent]);

  useEffect(() => {
    function onOutsideClick(e: MouseEvent) {
      const el = colsDetailsRef.current;
      if (el?.open && e.target instanceof Node && !el.contains(e.target)) {
        el.open = false;
      }
    }
    document.addEventListener('mousedown', onOutsideClick);
    return () => document.removeEventListener('mousedown', onOutsideClick);
  }, []);

  const parsed = useMemo(() => parseMcLog(contentQ.data?.content ?? ''), [contentQ.data?.content]);

  const linesRead = contentQ.data?.lines ?? parsed.lineCount;

  const view = useMemo(
    () =>
      buildLogsView({
        entries: parsed.entries,
        level,
        thread,
        query,
        regex,
        order,
        file: selectedFile,
        truncated: contentQ.data?.truncated,
        notice: contentQ.data?.notice,
        matchIndex,
      }),
    [
      parsed.entries,
      level,
      thread,
      query,
      regex,
      order,
      selectedFile,
      contentQ.data?.truncated,
      contentQ.data?.notice,
      matchIndex,
    ],
  );

  // Folding hides lines, so it waits while a search is active: matches point at single lines.
  const items = useMemo(
    () => (view.rows.length ? buildDisplayItems(view.rows, { fold: !query.trim(), order }) : NO_ITEMS),
    [view.rows, query, order],
  );
  const problemKeys = useMemo(
    () => items.flatMap((it) => (it.kind === 'row' && it.row.isProblem ? [it.key] : [])),
    [items],
  );
  const idByKey = useMemo(() => {
    const m = new Map<string, number>();
    for (const it of items) if (it.kind === 'row') m.set(it.key, it.row.id);
    return m;
  }, [items]);
  useEffect(() => {
    setProblemCursor(null);
  }, [selectedFile, tail, level, thread, query, order]);

  const scrollRowIntoView = useCallback((id: number | null) => {
    if (id === null) return;
    window.setTimeout(() => {
      rowRefs.current.get(id)?.scrollIntoView({ block: 'nearest' });
    }, 0);
  }, []);

  const stepMatch = useCallback(
    (delta: number) => {
      if (view.matchIds.length === 0) return;
      const nextIdx = stepMatchIndex(view.activeMatchIndex, delta, view.matchIds.length);
      setMatchIndex(nextIdx);
      setFocusId(null);
      scrollRowIntoView(view.matchIds[nextIdx] ?? null);
    },
    [view.matchIds, view.activeMatchIndex, scrollRowIntoView],
  );

  useEffect(() => {
    function onKey(e: KeyboardEvent) {
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      if (e.key === 'Escape' && colsDetailsRef.current?.open) {
        colsDetailsRef.current.open = false;
        return;
      }
      if (isTypingTarget(e.target)) return;
      if (e.key === '/') {
        e.preventDefault();
        searchInputRef.current?.focus();
        searchInputRef.current?.select();
      } else if (e.key === 'n') {
        if (view.matchIds.length > 0) {
          e.preventDefault();
          stepMatch(1);
        }
      } else if (e.key === 'p') {
        if (view.matchIds.length > 0) {
          e.preventDefault();
          stepMatch(-1);
        }
      }
    }
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [view.matchIds.length, stepMatch]);

  // Open at the newest lines, and stay there while following unless the reader scrolled up.
  useEffect(() => {
    pinnedRef.current = true;
  }, [selectedFile, tail, order]);
  useEffect(() => {
    const el = scrollRef.current;
    if (!el || !pinnedRef.current) return;
    el.scrollTop = order === 'oldest' ? el.scrollHeight : 0;
  }, [view.rows.length, contentQ.dataUpdatedAt, selectedFile, tail, order]);

  function handleFileChange(nextFile: string) {
    setSelectedFile(nextFile);
    setThread('all');
    setOpenStacks({});
    setFocusId(null);
    setMatchIndex(0);
    setFollow(true);
    setPausedAt(null);
    navigate(hrefFor('logs', { file: nextFile }), { replace: true });
  }

  function handleToggleLive() {
    if (!canFollowFile) return;
    if (follow) {
      setFollow(false);
      setPausedAt(clockNow());
    } else {
      setFollow(true);
      setPausedAt(null);
      void contentQ.refetch();
    }
  }

  /** One button for every problem: first press goes to the first error or warning, then the next. Shift goes back. */
  function handleNextProblem(delta: 1 | -1) {
    let keys = problemKeys;
    let lookup = idByKey;
    if (keys.length === 0) {
      // The current filters hide every problem. Show them all and start from the first one.
      if (view.firstProblemId === null) return;
      setLevel('all');
      setThread('all');
      setQuery('');
      const id = view.firstProblemId;
      setProblemCursor(0);
      setFocusId(id);
      window.setTimeout(() => rowRefs.current.get(id)?.scrollIntoView({ block: 'center' }), 50);
      return;
    }
    const idx = stepErrorIndex(problemCursor, delta, keys.length);
    setProblemCursor(idx);
    const id = lookup.get(keys[idx]!);
    if (id === undefined) return;
    setFocusId(id);
    window.setTimeout(() => {
      rowRefs.current.get(id)?.scrollIntoView({ block: 'center' });
    }, 0);
  }

  function handleJumpEnd() {
    const el = scrollRef.current;
    if (!el) return;
    pinnedRef.current = true;
    el.scrollTop = order === 'oldest' ? el.scrollHeight : 0;
  }

  function closeMenuThen(action: () => void) {
    if (colsDetailsRef.current) colsDetailsRef.current.open = false;
    action();
  }

  async function copyLogger(name: string) {
    const outcome = await copyText(name);
    if (outcome === 'copied') {
      toast.show({ id: 'logs-logger-copied', text: `Copied ${name}` });
    }
  }

  async function handleCopyLogs() {
    if (!canReadRaw || view.rows.length === 0) return;
    const text = formatLinesForExport(view.rows);
    const outcome = await copyText(text);
    if (outcome === 'copied') {
      toast.show({
        id: 'logs-copied',
        text: `Copied ${view.rows.length} log ${view.rows.length === 1 ? 'line' : 'lines'}.`,
      });
    }
  }

  function handleDownloadLogs() {
    if (!canReadRaw || view.rows.length === 0) return;
    const text = formatLinesForExport(view.rows);
    const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    const name = selectedFile ?? 'latest.log';
    a.href = url;
    a.download = name.endsWith('.gz') ? name.slice(0, -3) : name;
    a.click();
    URL.revokeObjectURL(url);
  }

  function clearFilters() {
    setLevel('all');
    setThread('all');
    setQuery('');
    setMatchIndex(0);
    setFocusId(null);
  }

  const gridColumns = [
    cols.time ? '76px' : '',
    cols.level ? '68px' : '',
    cols.thread ? '170px' : '',
    wrap ? 'minmax(0, 1fr)' : 'max-content',
  ]
    .filter(Boolean)
    .join(' ');

  const indentPx =
    24 + (cols.time ? 90 : 0) + (cols.level ? 82 : 0) + (cols.thread ? 184 : 0);

  return (
    <div className="page">
      <header className="t-head">
        <h1 className="t-title">Logs</h1>
      </header>

      {listQ.isError && !listQ.data ? <ErrorPanel page="logs" error={listQ.error} onRetry={() => void listQ.refetch()} /> : null}

      {listQ.isPending && !listQ.data ? <PageSkeleton page="logs" what="log files" /> : null}

      {roleAllowsRaw && contentQ.data ? (
        <div className="lg-answer-block">
          <p className="t-lead" data-answer="1">{/[.!?]$/.test(view.headline) ? view.headline : `${view.headline}.`}</p>
          <p className="lg-answer-sub">{view.subline}</p>
        </div>
      ) : null}

      {listQ.data ? (
        <Panel
          title="Log lines"
          note={order === 'oldest' ? 'oldest at the top' : 'newest at the top'}
          flush
        >
          <div className="lg-bar lg-bar-main" role="region" aria-label="Log file and view controls">
            <label>
              <span className="sr-only">Log file</span>
              <select
                className="lg-select lg-select-mono"
                value={selectedFile ?? ''}
                disabled={files.length === 0}
                onChange={(e) => handleFileChange(e.target.value)}
              >
                {files.map((f) => (
                  <option key={f.name} value={f.name}>
                    {f.name} ({formatBytes(f.size)})
                  </option>
                ))}
              </select>
            </label>

            {roleAllowsRaw ? (
              <>
                <div role="group" aria-label="Show level" className="lg-chips">
                  {view.levelChips.map((chip) => (
                    <button
                      key={chip.id}
                      type="button"
                      className="lg-chip"
                      aria-pressed={chip.pressed}
                      onClick={() => {
                        setLevel(chip.id);
                        setMatchIndex(0);
                        setFocusId(null);
                      }}
                    >
                      <span>{chip.label}</span>
                      <span className="lg-chip-n">{chip.count}</span>
                    </button>
                  ))}
                </div>

                <div className="lg-find">
                  <label className="lg-search-wrap">
                    <span className="sr-only">Search the log</span>
                    <svg
                      className="lg-search-icon"
                      aria-hidden="true"
                      width="16"
                      height="16"
                      viewBox="0 0 16 16"
                      fill="none"
                      stroke="currentColor"
                      strokeWidth="2"
                      strokeLinecap="square"
                    >
                      <path d="M7 2a5 5 0 1 1 0 10A5 5 0 0 1 7 2z M11 11l3.5 3.5" />
                    </svg>
                    <input
                      ref={searchInputRef}
                      type="search"
                      className="lg-search-input"
                      value={query}
                      onChange={(e) => {
                        setQuery(e.target.value);
                        setMatchIndex(0);
                        setFocusId(null);
                      }}
                      placeholder={SEARCH_PLACEHOLDER}
                    />
                  </label>
                  <span
                    aria-live="polite"
                    className={`lg-match-count${
                      query.trim() && !view.badPattern && view.matchIds.length === 0 ? ' lg-match-miss' : ''
                    }`}
                  >
                    {view.matchText}
                  </span>
                  <Button
                    kind="ghost"
                    small
                    aria-label="Previous match"
                    title="Previous match (p)"
                    disabled={view.matchIds.length === 0}
                    onClick={() => stepMatch(-1)}
                  >
                    {'\u25B2'}
                  </Button>
                  <Button
                    kind="ghost"
                    small
                    aria-label="Next match"
                    title="Next match (n)"
                    disabled={view.matchIds.length === 0}
                    onClick={() => stepMatch(1)}
                  >
                    {'\u25BC'}
                  </Button>
                </div>

                <Button
                  kind={view.hasProblems ? 'primary' : 'ghost'}
                  small
                  disabled={!view.hasProblems}
                  title="Go to the next error or warning. Shift and click goes back."
                  onClick={(e) => handleNextProblem(e.shiftKey ? -1 : 1)}
                >
                  Next problem
                </Button>

                <div className="lg-live">
                  <Toggle
                    checked={canFollowFile && follow}
                    disabled={!canFollowFile}
                    onChange={() => handleToggleLive()}
                  >
                    <span
                      aria-hidden="true"
                      className={`lg-live-dot${isFollowingLive ? ' lg-live-dot-on' : ''}`}
                    />
                    Live
                  </Toggle>
                  {!canFollowFile ? (
                    <span className="lg-live-note">Only latest.log can be followed</span>
                  ) : null}
                </div>

                <details ref={colsDetailsRef} className="lg-cols-pop">
                  <summary className="k-btn k-btn-ghost k-btn-small lg-cols-summary">Options</summary>
                  <div className="lg-cols-menu">
                    <label className="lg-menu-field">
                      <span>Thread</span>
                      <select
                        className="lg-select"
                        value={thread}
                        onChange={(e) => {
                          setThread(e.target.value);
                          setMatchIndex(0);
                          setFocusId(null);
                        }}
                      >
                        {view.threadOpts.map((opt) => (
                          <option key={opt.value} value={opt.value}>
                            {opt.label}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label className="lg-menu-field">
                      <span>Read</span>
                      <select
                        className="lg-select"
                        value={tail}
                        onChange={(e) => {
                          setTail(Number(e.target.value) as TailOption);
                          setMatchIndex(0);
                        }}
                      >
                        {TAIL_OPTIONS.map((n) => (
                          <option key={n} value={n}>
                            {n === 0 ? 'Whole file' : `Last ${n.toLocaleString('en-US')} lines`}
                          </option>
                        ))}
                      </select>
                    </label>
                    <p className="lg-menu-head">Columns</p>
                    {(
                      [
                        ['time', 'Time'],
                        ['level', 'Level'],
                        ['thread', 'Thread'],
                      ] as const
                    ).map(([key, label]) => (
                      <label key={key} className="lg-check">
                        <input
                          type="checkbox"
                          checked={cols[key]}
                          onChange={(e) => setCols((prev) => ({ ...prev, [key]: e.target.checked }))}
                        />
                        <span>{label}</span>
                      </label>
                    ))}
                    <label className="lg-check">
                      <input type="checkbox" checked={wrap} onChange={(e) => setWrap(e.target.checked)} />
                      <span>Wrap lines</span>
                    </label>
                    <label className="lg-check">
                      <input
                        type="checkbox"
                        checked={order === 'newest'}
                        onChange={(e) => setOrder(e.target.checked ? 'newest' : 'oldest')}
                      />
                      <span>Newest first</span>
                    </label>
                    <label className="lg-check">
                      <input
                        type="checkbox"
                        checked={regex}
                        onChange={(e) => {
                          setRegex(e.target.checked);
                          setMatchIndex(0);
                          setFocusId(null);
                        }}
                      />
                      <span>Search with a pattern</span>
                    </label>
                    <div className="lg-menu-actions">
                      <Button kind="ghost" small disabled={view.rows.length === 0} onClick={() => closeMenuThen(() => void handleCopyLogs())}>
                        Copy
                      </Button>
                      <Button kind="ghost" small disabled={view.rows.length === 0} onClick={() => closeMenuThen(handleDownloadLogs)}>
                        Download
                      </Button>
                      <Button kind="ghost" small disabled={view.rows.length === 0} onClick={() => closeMenuThen(handleJumpEnd)}>
                        Jump to the end
                      </Button>
                    </div>
                  </div>
                </details>
              </>
            ) : null}
          </div>

          {session && !roleAllowsRaw ? (
            <EmptyState title={RAW_LOG_VIEWER_TEXT}>
              Ask an owner or admin if you need to inspect raw server log lines.
            </EmptyState>
          ) : null}

          {roleAllowsRaw ? (
            <>
              {view.badPattern ? (
                <p role="alert" className="lg-alert">
                  That pattern is not valid. Turn off Search with a pattern in Options to search for the text as typed.
                </p>
              ) : null}

              {view.truncationText ? (
                <p role="status" className="lg-notice">
                  {view.truncationText}
                </p>
              ) : null}

              <p className="lg-meta-line">
                logs/{selectedFile ?? 'latest.log'} &middot;{' '}
                {view.hasFilters
                  ? `Showing ${view.shownCount} of ${entriesLabel(view.totalCount, linesRead)}`
                  : entriesLabel(view.totalCount, linesRead)}
              </p>

              {canReadRaw && contentQ.isPending && !contentQ.data ? (
                <LoadingState what={selectedFile ?? 'log'} />
              ) : contentQ.isError ? (
                <ErrorState
                  error={contentQ.error}
                  action={(
                    <Button kind="ghost" small onClick={() => void contentQ.refetch()}>
                      Try again
                    </Button>
                  )}
                />
              ) : view.rows.length > 0 ? (
                <div
                  className={`lg-scroll${wrap ? '' : ' lg-nowrap'}`}
                  ref={scrollRef}
                  onScroll={(e) => {
                    pinnedRef.current = isNearEnd(e.currentTarget, order);
                  }}
                >
                  <div className="lg-head" style={{ '--lg-cols': gridColumns } as CSSProperties} aria-hidden="true">
                    {cols.time ? <span>Time</span> : null}
                    {cols.level ? <span>Level</span> : null}
                    {cols.thread ? <span>Thread</span> : null}
                    <span>Message</span>
                  </div>
                  <ol
                    className="lg-list"
                    style={{ '--lg-cols': gridColumns } as CSSProperties}
                    aria-label={
                      order === 'oldest'
                        ? 'Log lines, oldest at the top'
                        : 'Log lines, newest at the top'
                    }
                  >
                    {items.map((item) => {
                      if (item.kind === 'divider') {
                        return (
                          <li
                            key={item.key}
                            className={`lg-divider lg-divider-${item.tone}`}
                            role="separator"
                          >
                            <span>{item.label}</span>
                          </li>
                        );
                      }
                      const { row, count } = item;
                      const isActive = row.isActiveMatch || focusId === row.id;
                      const quiet = isChattyInfo(row);
                      const tag = levelTag(row.level) || (row.level === 'INFO' ? 'info' : '');
                      const lvlCls = row.isError
                        ? 'lg-col-lvl lg-lvl-error'
                        : row.level === 'WARN'
                          ? 'lg-col-lvl lg-lvl-warn'
                          : 'lg-col-lvl';
                      const msgCls = row.isChat
                        ? 'lg-msg lg-msg-chat'
                        : row.level === 'DEBUG' || quiet
                          ? 'lg-msg lg-msg-quiet'
                          : 'lg-msg';
                      const itemCls = [
                        row.alt ? 'lg-row--alt' : '',
                        isActive ? 'lg-item-active' : '',
                        row.isError ? 'lg-item-error' : row.level === 'WARN' ? 'lg-item-warn' : '',
                        quiet ? 'lg-item-quiet' : '',
                      ]
                        .filter(Boolean)
                        .join(' ');
                      const shortName = shortLoggerName(row.logger);
                      const isOpen = Boolean(openStacks[row.id]);
                      const stackLines = row.hasStack ? row.lines.slice(1) : [];
                      const fold = row.hasStack ? foldStack(stackLines) : null;
                      const groupOpen = Boolean(openGroups[item.key]);

                      return (
                        <li
                          key={item.key}
                          ref={(el) => {
                            if (el) rowRefs.current.set(row.id, el);
                            else rowRefs.current.delete(row.id);
                          }}
                          className={itemCls || undefined}
                        >
                          <div tabIndex={-1} className="lg-row">
                            {cols.time ? <span className="lg-col-time">{row.timeShort}</span> : null}
                            {cols.level ? <span className={lvlCls}>{tag}</span> : null}
                            {cols.thread ? (
                              <span className="lg-col-thread" title={row.thread}>
                                {row.thread}
                              </span>
                            ) : null}
                            <span className={msgCls}>
                              {shortName ? (
                                <button
                                  type="button"
                                  className="lg-logger"
                                  title={`${row.logger}. Click to copy the full name.`}
                                  aria-label={`Copy logger name ${row.logger}`}
                                  onClick={() => void copyLogger(row.logger ?? '')}
                                >
                                  {shortName}
                                </button>
                              ) : null}
                              <span>{row.pre}</span>
                              {row.hit ? (
                                <mark
                                  className={row.isActiveMatch ? 'lg-hit lg-hit-active' : 'lg-hit'}
                                >
                                  {row.hit}
                                </mark>
                              ) : null}
                              <span>{row.post}</span>
                              {count > 1 ? (
                                <button
                                  type="button"
                                  className="lg-count"
                                  aria-expanded={groupOpen}
                                  onClick={() =>
                                    setOpenGroups((prev) => ({ ...prev, [item.key]: !prev[item.key] }))
                                  }
                                >
                                  {foldCountLabel(count)}
                                </button>
                              ) : null}
                            </span>
                          </div>
                          {count > 1 && groupOpen ? (
                            <p className="lg-times" style={{ '--lg-indent': `${indentPx}px` } as CSSProperties}>
                              Seen {count} times: {item.times.join(', ')}
                            </p>
                          ) : null}
                          {fold ? (
                            <div className="lg-stack" style={{ '--lg-indent': `${indentPx}px` } as CSSProperties}>
                              {isOpen || !fold.foldable
                                ? stackLines.map((line, i) => (
                                    <div key={i} className={`lg-st lg-st-${stackLineKind(line, i)}`}>
                                      {line}
                                    </div>
                                  ))
                                : fold.shown.map((s) => (
                                    <div key={s.index} className={`lg-st lg-st-${s.kind}`}>
                                      {s.text}
                                      {s.kind === 'mod' && fold.mod ? (
                                        <span className="lg-st-tag">{fold.mod}</span>
                                      ) : null}
                                    </div>
                                  ))}
                              {fold.foldable ? (
                                <button
                                  type="button"
                                  className="lg-quiet-btn lg-st-toggle"
                                  aria-expanded={isOpen}
                                  onClick={() =>
                                    setOpenStacks((prev) => ({ ...prev, [row.id]: !prev[row.id] }))
                                  }
                                >
                                  {isOpen ? 'Show fewer lines' : fold.showAllLabel}
                                </button>
                              ) : null}
                            </div>
                          ) : null}
                        </li>
                      );
                    })}
                  </ol>
                </div>
              ) : (
                <p className="lg-empty">
                  <span>
                    {emptyLogText({
                      hasFilters: view.hasFilters,
                      noFiles: files.length === 0,
                      file: selectedFile,
                      readAt: contentQ.dataUpdatedAt ? readAtLabel(contentQ.dataUpdatedAt) : null,
                    })}
                  </span>
                  {view.hasFilters ? (
                    <button
                      type="button"
                      className="lg-quiet-btn"
                      onClick={clearFilters}
                    >
                      Clear filters
                    </button>
                  ) : null}
                </p>
              )}
              {canFollowFile && !follow ? (
                <div role="status" aria-live="polite" className="lg-paused">
                  <span>
                    Paused at {pausedAt ?? clockNow()}. Live updates are paused until you resume.
                  </span>
                  <button
                    type="button"
                    className="lg-quiet-btn"
                    onClick={handleToggleLive}
                  >
                    Resume and refresh
                  </button>
                </div>
              ) : null}
            </>
          ) : null}
        </Panel>
      ) : null}

      {listQ.data ? (
        <p className="lg-footer-note">
          Errors show their first line and the first mod frame. Open the rest with Show all. WatchTower reads the log and never changes it.
        </p>
      ) : null}
    </div>
  );
}
