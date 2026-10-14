import { startTransition, useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useVirtualizer } from '@tanstack/react-virtual';
import { Search } from 'lucide-react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { MetaButton } from '@/components/ui/desk';
import { cn } from '@/lib/utils';
import { DeskSparkFrame } from './DeskSparkFrame';
import { treeThreads } from '@/features/spark/call-tree';
import { SPARK_TREE_MAX_NODES } from '@/features/spark/desk-route';
import { record, type UnknownRecord } from '@/features/spark/model';
import {
  buildFlatRoots,
  buildModSections,
  filterModSections,
  type FlatSort,
  type ModSection,
  type TreeNode,
} from '@/features/spark/tree-views';

type ViewMode = 'all' | 'flat' | 'mods';

type FlatItem = {
  node: TreeNode;
  depth: number;
  parentKey: string | null;
};

type VisibleRow =
  | { kind: 'section'; section: ModSection }
  | { kind: 'row'; item: FlatItem };

function heatBarClass(pct: number): string {
  if (pct >= 50) return 'bg-[color:var(--wt-danger)]/70';
  if (pct >= 20) return 'bg-[color:var(--wt-warn)]/60';
  if (pct >= 5) return 'bg-[color:var(--wt-ok)]/50';
  return 'bg-border';
}

function forWindow(node: TreeNode, index: number | null, denominator: number): TreeNode {
  if (index == null) return node;
  const inclusive = node.inclusiveByWindow[index] ?? 0;
  const self = node.selfByWindow[index] ?? 0;
  return {
    ...node,
    pct: denominator > 0 ? (inclusive / denominator) * 100 : 0,
    ownPct: denominator > 0 ? (self / denominator) * 100 : 0,
    children: node.children.map((child) => forWindow(child, index, denominator)),
  };
}

function filterTree(nodes: TreeNode[], query: string): TreeNode[] {
  if (!query) return nodes;
  return nodes.flatMap((node) => {
    const children = filterTree(node.children, query);
    if (node.label.toLowerCase().includes(query) || node.source.toLowerCase().includes(query) || children.length) {
      return [{ ...node, children }];
    }
    return [];
  });
}

function collectDefaultOpenKeys(nodes: TreeNode[]): Set<string> {
  const open = new Set<string>();
  const walk = (list: TreeNode[], depth: number) => {
    for (const node of list) {
      if (node.children.length && depth < 2) {
        open.add(node.key);
        walk(node.children, depth + 1);
      }
    }
  };
  walk(nodes, 0);
  return open;
}

function collectSearchOpenKeys(nodes: TreeNode[], query: string): Set<string> {
  const open = new Set<string>();
  const q = query.toLowerCase();
  const walk = (list: TreeNode[], ancestors: string[]): boolean => {
    let found = false;
    for (const node of list) {
      const self =
        node.label.toLowerCase().includes(q) || node.source.toLowerCase().includes(q);
      const childFound = walk(node.children, [...ancestors, node.key]);
      if (self || childFound) {
        found = true;
        for (const key of ancestors) open.add(key);
        if (childFound) open.add(node.key);
      }
    }
    return found;
  };
  walk(nodes, []);
  return open;
}

function flattenVisible(nodes: TreeNode[], open: Set<string>, depth = 0, parentKey: string | null = null): FlatItem[] {
  const out: FlatItem[] = [];
  for (const node of nodes) {
    out.push({ node, depth, parentKey });
    if (node.children.length && open.has(node.key)) {
      out.push(...flattenVisible(node.children, open, depth + 1, node.key));
    }
  }
  return out;
}

function SegmentToggle({
  label,
  active,
  onClick,
  disabled,
}: {
  label: string;
  active: boolean;
  onClick: () => void;
  disabled?: boolean;
}) {
  return (
    <MetaButton
      type="button"
      onClick={onClick}
      disabled={disabled}
      className={cn(
        'py-1 px-2.5 text-xs transition-colors',
        active
          ? 'border-foreground bg-[color:var(--wt-bg0)] font-semibold'
          : 'text-muted-foreground hover:text-foreground',
      )}
    >
      {label}
    </MetaButton>
  );
}

function TreeRow({
  item,
  open,
  selected,
  onToggle,
  onSelect,
}: {
  item: FlatItem;
  open: boolean;
  selected: boolean;
  onToggle: () => void;
  onSelect: () => void;
}) {
  const { node, depth } = item;
  const hasChildren = node.children.length > 0;
  const barWidth = Math.max(node.pct > 0 ? 1.5 : 0, Math.min(100, node.pct));

  return (
    <div
      className={cn(
        'relative flex h-7 items-center gap-2 border-b border-border/60 px-2 font-mono text-xs',
        selected && 'border-l-2 border-foreground bg-[color:var(--wt-bg0)]',
      )}
      style={{ paddingLeft: `${depth * 12 + 8}px` } as CSSProperties}
      title={`${node.label} · ${node.pct.toFixed(2)}% total · ${node.ownPct.toFixed(2)}% step`}
    >
      <button
        type="button"
        className={cn(
          'flex h-4 w-4 shrink-0 items-center justify-center border border-border text-[10px] text-muted-foreground',
          !hasChildren && 'invisible',
        )}
        aria-label={hasChildren ? (open ? 'Collapse' : 'Expand') : undefined}
        disabled={!hasChildren}
        onClick={(event) => {
          event.stopPropagation();
          onToggle();
        }}
      >
        {hasChildren ? (open ? '−' : '+') : ''}
      </button>
      {node.source && node.source !== 'unknown' ? (
        <span className="shrink-0 text-[10px] text-muted-foreground">{node.source}</span>
      ) : null}
      <span
        className="min-w-0 flex-1 cursor-pointer truncate text-foreground"
        onClick={onSelect}
        onKeyDown={(event) => {
          if (event.key === 'Enter' || event.key === ' ') {
            event.preventDefault();
            onSelect();
          }
        }}
        role="button"
        tabIndex={0}
      >
        {node.label}
      </span>
      <span className="shrink-0 tabular-nums text-muted-foreground">{node.pct.toFixed(2)}%</span>
      <div className="pointer-events-none absolute bottom-0 left-0 h-px w-full bg-border/40" aria-hidden="true">
        <span className={cn('block h-full', heatBarClass(node.pct))} style={{ width: `${barWidth}%` }} />
      </div>
    </div>
  );
}

function ModSectionRow({
  section,
  open,
  entryCount,
  maxModPct,
  focused,
  onToggle,
}: {
  section: ModSection;
  open: boolean;
  entryCount: number;
  maxModPct: number;
  focused: boolean;
  onToggle: () => void;
}) {
  const barWidth = maxModPct > 0
    ? Math.max(section.pct > 0 ? 1.5 : 0, (section.pct / maxModPct) * 100)
    : 0;

  return (
    <button
      type="button"
      data-mod-id={section.id}
      className={cn(
        'relative flex h-7 w-full items-center gap-2 border-b border-border bg-[color:var(--wt-bg0)] px-2 text-left font-mono text-xs',
        focused && 'ring-1 ring-inset ring-primary/40',
      )}
      aria-expanded={open}
      onClick={onToggle}
      title={`${section.id}: ${entryCount} entry frame${entryCount === 1 ? '' : 's'}`}
    >
      <span className="flex h-4 w-4 shrink-0 items-center justify-center border border-border text-[10px] text-muted-foreground">
        {open ? '−' : '+'}
      </span>
      <strong className="truncate text-foreground">{section.id}</strong>
      <span className="text-muted-foreground">{entryCount}</span>
      <span className="ml-auto tabular-nums text-muted-foreground">{section.pct.toFixed(2)}%</span>
      <div className="pointer-events-none absolute bottom-0 left-0 h-px w-full bg-border/40" aria-hidden="true">
        <span className={cn('block h-full', heatBarClass(section.pct))} style={{ width: `${barWidth}%` }} />
      </div>
    </button>
  );
}

export function DeskCallTree({
  profile,
  profilePath,
  initialSource,
}: {
  profile: UnknownRecord;
  profilePath: string;
  initialSource?: string;
}) {
  const [search, setSearch] = useState(initialSource ?? '');
  const [viewMode, setViewMode] = useState<ViewMode>('all');
  const [flatSort, setFlatSort] = useState<FlatSort>('total');
  const [focusModId, setFocusModId] = useState('');
  const [selectedKey, setSelectedKey] = useState('');
  const scrollRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (initialSource && viewMode !== 'mods') setSearch(initialSource);
  }, [initialSource, viewMode]);

  const treeQ = useQuery({
    queryKey: keys.sparkTree(profilePath, SPARK_TREE_MAX_NODES),
    queryFn: () => api.sparkTree(profilePath, { max_nodes: SPARK_TREE_MAX_NODES }),
    enabled: Boolean(profilePath),
    retry: false,
  });

  const profileForTree = useMemo(() => {
    const remoteTree = record(record(treeQ.data).tree);
    if (!Object.keys(remoteTree).length) return profile;
    return { ...profile, call_tree: remoteTree };
  }, [profile, treeQ.data]);

  const parsed = useMemo(() => treeThreads(profileForTree), [profileForTree]);
  const defaultThread = parsed.threads.find((thread) => thread.selected)?.key ?? parsed.threads[0]?.key ?? '';
  const [threadId, setThreadId] = useState(defaultThread);
  const [windowIndex, setWindowIndex] = useState<number | null>(null);
  const [openKeys, setOpenKeys] = useState<Set<string>>(() => new Set());
  const [openModIds, setOpenModIds] = useState<Set<string>>(() => new Set());

  useEffect(() => {
    setThreadId((prev) => (parsed.threads.some((thread) => thread.key === prev) ? prev : defaultThread));
  }, [defaultThread, parsed.threads]);

  const selectedThread = parsed.threads.find((thread) => thread.key === threadId) ?? parsed.threads[0];

  const baseRoots = useMemo(() => {
    if (!selectedThread) return [] as TreeNode[];
    const denominator = windowIndex == null
      ? 1
      : selectedThread.inclusiveByWindow[windowIndex] ?? 0;
    return selectedThread.children.map((node) => forWindow(node, windowIndex, denominator));
  }, [selectedThread, windowIndex]);

  const query = search.trim().toLowerCase();

  const allModSections = useMemo(() => {
    if (viewMode !== 'mods') return [] as ModSection[];
    return buildModSections(baseRoots);
  }, [baseRoots, viewMode]);

  const modSections = useMemo(() => {
    if (viewMode !== 'mods') return [] as ModSection[];
    return filterModSections(allModSections, query);
  }, [allModSections, query, viewMode]);

  const selectViewMode = (mode: ViewMode) => {
    if (mode === viewMode) return;
    startTransition(() => {
      if (mode === 'mods') {
        const pinned = search.trim() || initialSource || '';
        setFocusModId(pinned);
        setSearch('');
      }
      setViewMode(mode);
    });
  };

  useEffect(() => {
    if (viewMode !== 'mods' || !focusModId) return undefined;
    const id = focusModId.toLowerCase();
    const match = modSections.find((section) => section.id.toLowerCase() === id);
    if (match) {
      setOpenModIds((prev) => {
        if (prev.has(match.id)) return prev;
        const next = new Set(prev);
        next.add(match.id);
        return next;
      });
    }
    const frame = requestAnimationFrame(() => {
      const el = scrollRef.current?.querySelector<HTMLElement>(`[data-mod-id="${CSS.escape(focusModId)}"]`)
        ?? scrollRef.current?.querySelector<HTMLElement>(`[data-mod-id="${CSS.escape(id)}"]`);
      el?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    });
    return () => cancelAnimationFrame(frame);
  }, [focusModId, modSections, viewMode]);

  const roots = useMemo(() => {
    if (viewMode === 'flat') {
      const flat = buildFlatRoots(baseRoots, flatSort, 250);
      return filterTree(flat, query);
    }
    if (viewMode === 'mods') {
      return modSections.flatMap((section) => section.entries);
    }
    return filterTree(baseRoots, query);
  }, [baseRoots, flatSort, modSections, query, viewMode]);

  const expandScopeKey = `${viewMode}:${flatSort}:${threadId}:${windowIndex ?? 'all'}:${query}:${roots.map((node) => node.key).slice(0, 40).join('|')}`;
  useEffect(() => {
    if (viewMode === 'flat') {
      setOpenKeys(new Set());
      return;
    }
    if (viewMode === 'mods') {
      const nextMods = new Set<string>();
      if (query) {
        for (const section of modSections) nextMods.add(section.id);
      }
      if (focusModId) {
        const match = modSections.find((section) => section.id.toLowerCase() === focusModId.toLowerCase());
        if (match) nextMods.add(match.id);
      }
      setOpenModIds(nextMods);
      setOpenKeys(query ? collectSearchOpenKeys(roots, query) : new Set());
      return;
    }
    setOpenKeys(query ? collectSearchOpenKeys(roots, query) : collectDefaultOpenKeys(roots));
    // eslint-disable-next-line react-hooks/exhaustive-deps -- expandScopeKey captures roots
  }, [expandScopeKey]);

  const maxModPct = useMemo(
    () => modSections.reduce((max, section) => Math.max(max, section.pct), 0),
    [modSections],
  );

  const visibleRows = useMemo((): VisibleRow[] => {
    if (viewMode === 'mods') {
      const rows: VisibleRow[] = [];
      for (const section of modSections) {
        rows.push({ kind: 'section', section });
        if (!openModIds.has(section.id)) continue;
        rows.push(...flattenVisible(section.entries, openKeys, 0, null).map((item) => ({ kind: 'row' as const, item })));
      }
      return rows;
    }
    return flattenVisible(roots, openKeys).map((item) => ({ kind: 'row' as const, item }));
  }, [modSections, openKeys, openModIds, roots, viewMode]);

  const visibleRowKeys = useMemo(() => {
    const keys = new Set<string>();
    for (const row of visibleRows) {
      if (row.kind === 'row') keys.add(row.item.node.key);
    }
    return keys;
  }, [visibleRows]);

  useEffect(() => {
    if (selectedKey && !visibleRowKeys.has(selectedKey)) {
      setSelectedKey('');
    }
  }, [selectedKey, visibleRowKeys]);

  const selectedNode = useMemo(() => {
    if (!selectedKey) return null;
    for (const row of visibleRows) {
      if (row.kind === 'row' && row.item.node.key === selectedKey) {
        return row.item.node;
      }
    }
    return null;
  }, [selectedKey, visibleRows]);

  const toggleKey = (key: string) => {
    setOpenKeys((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const toggleMod = (modId: string) => {
    setOpenModIds((prev) => {
      const next = new Set(prev);
      if (next.has(modId)) next.delete(modId);
      else next.add(modId);
      return next;
    });
  };

  const virtualizer = useVirtualizer({
    count: visibleRows.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => 28,
    overscan: 12,
  });

  const treeLoading = treeQ.isLoading || (treeQ.isFetching && !treeQ.data);

  const summaryLine = treeLoading ? (
    <p className="m-0" role="status">Loading call tree…</p>
  ) : viewMode === 'flat' ? (
    <p className="m-0">
      Top 250 methods by {flatSort === 'self' ? 'self' : 'total'} time. Expand a row for callees.
    </p>
  ) : viewMode === 'mods' ? (
    <p className="m-0">
      {allModSections.length} mods — entry frames where each mod first appears on the stack.
    </p>
  ) : search.trim() ? (
    <p className="m-0">Showing matching paths — ancestors stay open.</p>
  ) : null;

  const controls = (
    <div className="flex flex-wrap items-end gap-3">
      <div className="flex flex-col gap-1">
        <span className="font-mono text-[10px] uppercase tracking-wider text-muted-foreground">View</span>
        <div className="flex flex-wrap gap-1">
          <SegmentToggle label="All" active={viewMode === 'all'} onClick={() => selectViewMode('all')} disabled={treeLoading} />
          <SegmentToggle label="Flat" active={viewMode === 'flat'} onClick={() => selectViewMode('flat')} disabled={treeLoading} />
          <SegmentToggle label="Mods" active={viewMode === 'mods'} onClick={() => selectViewMode('mods')} disabled={treeLoading} />
        </div>
      </div>

      {viewMode === 'flat' ? (
        <div className="flex flex-col gap-1">
          <span className="font-mono text-[10px] uppercase tracking-wider text-muted-foreground">Sort</span>
          <div className="flex flex-wrap gap-1">
            <SegmentToggle label="Total time" active={flatSort === 'total'} onClick={() => setFlatSort('total')} />
            <SegmentToggle label="Self time" active={flatSort === 'self'} onClick={() => setFlatSort('self')} />
          </div>
        </div>
      ) : null}

      {parsed.threads.length > 1 ? (
        <label className="flex flex-col gap-1">
          <span className="font-mono text-[10px] uppercase tracking-wider text-muted-foreground">Thread</span>
          <select
            className="border border-border bg-[color:var(--wt-bg0)] px-2 py-1 font-mono text-xs text-foreground"
            value={selectedThread?.key ?? ''}
            disabled={treeLoading}
            onChange={(event) => setThreadId(event.target.value)}
          >
            {parsed.threads.map((thread) => (
              <option key={thread.key} value={thread.key}>{thread.name}</option>
            ))}
          </select>
        </label>
      ) : null}

      {parsed.windows.length ? (
        <label className="flex flex-col gap-1">
          <span className="font-mono text-[10px] uppercase tracking-wider text-muted-foreground">Window</span>
          <select
            className="border border-border bg-[color:var(--wt-bg0)] px-2 py-1 font-mono text-xs text-foreground"
            value={windowIndex == null ? '' : String(windowIndex)}
            disabled={treeLoading}
            onChange={(event) => {
              setWindowIndex(event.target.value === '' ? null : Number(event.target.value));
            }}
          >
            <option value="">Full capture</option>
            {parsed.windows.map((window, index) => (
              <option key={`${window}:${index}`} value={index}>
                Window {index + 1}
              </option>
            ))}
          </select>
        </label>
      ) : null}

      <label className="flex min-w-[12rem] flex-1 flex-col gap-1">
        <span className="font-mono text-[10px] uppercase tracking-wider text-muted-foreground">Search</span>
        <div className="flex items-center gap-2 border border-border bg-[color:var(--wt-bg0)] px-2 py-1">
          <Search size={14} className="shrink-0 text-muted-foreground" />
          <input
            className="min-w-0 flex-1 bg-transparent font-mono text-xs text-foreground outline-none placeholder:text-muted-foreground"
            value={search}
            onChange={(event) => setSearch(event.target.value)}
            placeholder="Search method or mod…"
          />
        </div>
      </label>
    </div>
  );

  if (treeQ.isError) {
    return (
      <DeskSparkFrame
        eyebrow="What the server was doing"
        title="Could not load call tree"
        summary={<p className="m-0 font-mono text-xs text-muted-foreground">{String(treeQ.error)}</p>}
        main={
          <p className="m-0 font-mono text-xs text-muted-foreground">
            Retry by reloading the profile or opening a different capture.
          </p>
        }
      />
    );
  }

  if (!parsed.threads.length && !treeLoading) {
    return (
      <DeskSparkFrame
        eyebrow="What the server was doing"
        title="No call tree"
        summary={<p className="m-0">This capture didn’t include a call tree.</p>}
        main={
          <p className="m-0 font-mono text-xs text-muted-foreground">No stack samples in this profile.</p>
        }
      />
    );
  }

  return (
    <DeskSparkFrame
      eyebrow="What the server was doing"
      title="What the server was doing"
      summary={summaryLine}
      action={controls}
      main={
        <>
          {treeLoading ? (
            <p className="m-0 p-8 text-center font-mono text-xs text-muted-foreground" role="status">
              Loading call tree…
            </p>
          ) : visibleRows.length ? (
            <div ref={scrollRef} className="min-h-0 max-h-[min(70vh,720px)] flex-1 overflow-y-auto">
              <div style={{ height: `${virtualizer.getTotalSize()}px`, width: '100%', position: 'relative' }}>
                {virtualizer.getVirtualItems().map((vRow) => {
                  const row = visibleRows[vRow.index];
                  if (!row) return null;
                  if (row.kind === 'section') {
                    const focused = Boolean(
                      focusModId && row.section.id.toLowerCase() === focusModId.toLowerCase(),
                    );
                    return (
                      <div
                        key={`section:${row.section.id}`}
                        data-index={vRow.index}
                        ref={virtualizer.measureElement}
                        style={{
                          position: 'absolute',
                          top: 0,
                          left: 0,
                          width: '100%',
                          transform: `translateY(${vRow.start}px)`,
                        }}
                      >
                        <ModSectionRow
                          section={row.section}
                          open={openModIds.has(row.section.id)}
                          entryCount={row.section.entries.length}
                          maxModPct={maxModPct}
                          focused={focused}
                          onToggle={() => toggleMod(row.section.id)}
                        />
                      </div>
                    );
                  }
                  return (
                    <div
                      key={row.item.node.key}
                      data-index={vRow.index}
                      ref={virtualizer.measureElement}
                      style={{
                        position: 'absolute',
                        top: 0,
                        left: 0,
                        width: '100%',
                        transform: `translateY(${vRow.start}px)`,
                      }}
                    >
                      <TreeRow
                        item={row.item}
                        open={openKeys.has(row.item.node.key)}
                        selected={selectedKey === row.item.node.key}
                        onToggle={() => toggleKey(row.item.node.key)}
                        onSelect={() => setSelectedKey(row.item.node.key)}
                      />
                    </div>
                  );
                })}
              </div>
            </div>
          ) : (
            <p className="m-0 p-8 text-center font-mono text-xs text-muted-foreground">
              {search.trim() ? `No call paths match “${search.trim()}”.` : 'No call paths in this capture.'}
            </p>
          )}
          {parsed.truncated || treeQ.data?.truncated ? (
            <p className="m-0 mt-2 font-mono text-[10px] text-muted-foreground">
              Tree was trimmed for this view. Total % can overlap across paths; step % is in the row tooltip.
            </p>
          ) : null}
        </>
      }
      aside={
        selectedNode ? (
          <>
            <p className="m-0 font-mono text-[10px] uppercase text-muted-foreground">{selectedNode.source || 'unknown'}</p>
            <h3 className="m-0 mt-1 break-all font-heading text-sm font-bold">{selectedNode.label}</h3>
            <p className="m-0 mt-3 font-mono text-xs">Total {selectedNode.pct.toFixed(2)}%</p>
            <p className="m-0 mt-1 font-mono text-xs">Self {selectedNode.ownPct.toFixed(2)}%</p>
            <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">{selectedNode.children.length} child frames</p>
          </>
        ) : (
          <p className="m-0 font-mono text-xs text-muted-foreground">Select a frame.</p>
        )
      }
    />
  );
}
