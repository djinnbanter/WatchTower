import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Search } from 'lucide-react';
import { Plate } from '@/components/Plate';
import { PackDock, type DockTab } from '@/components/mods/tree/PackDock';
import { PackInspector } from '@/components/mods/tree/PackInspector';
import { PackMapCanvas, type DrawEdge } from '@/components/mods/tree/PackMapCanvas';
import { MetaButton } from '@/components/ui/desk';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { Switch } from '@/components/ui/switch';
import { modBannerUrl } from '@/features/mods/mod-icon';
import {
  boundsForPoints,
  centerOnPoint,
  clampZoom,
  fitBounds,
  fitCamera,
  type PackTreeCamera,
  type Point,
} from '@/features/mods/pack-tree/camera';
import { buildPackGraph, visibleGraph } from '@/features/mods/pack-tree/graph';
import { layoutPackMap, TILE } from '@/features/mods/pack-tree/neighbourhood-layout';
import { markTransitiveShortcuts } from '@/features/mods/pack-tree/prune';
import { pullInPositions } from '@/features/mods/pack-tree/pull-in';
import { classifyPack, roleLine, standaloneSections } from '@/features/mods/pack-tree/roles';
import { neighborIds } from '@/features/mods/pack-tree/select';
import type { PackGraphNode } from '@/features/mods/pack-tree/types';
import { zoomTier } from '@/features/mods/pack-tree/zoom-tier';
import { cn } from '@/lib/utils';

const FOCUS_ZOOM_MAX = 1.4;
const PULL_BASE_RADIUS = TILE.w + 24;
const PULL_RING_GAP = 72;

function ParentSize({
  className,
  children,
}: {
  className?: string;
  children: (dims: { width: number; height: number }) => ReactNode;
}) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [dims, setDims] = useState({ width: 0, height: 0 });

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      for (const entry of entries) {
        const { width, height } = entry.contentRect;
        setDims({ width: Math.round(width), height: Math.round(height) });
      }
    });
    ro.observe(el);
    setDims({ width: el.clientWidth, height: el.clientHeight });
    return () => ro.disconnect();
  }, []);

  return (
    <div ref={containerRef} className={className} style={{ width: '100%', height: '100%' }}>
      {dims.width > 0 && dims.height > 0 ? children(dims) : null}
    </div>
  );
}

export function DeskModsTree({
  factsMods,
  onOpenProject,
}: {
  factsMods: Record<string, unknown>[];
  onOpenProject: (id: string) => void;
}) {
  const [includeOptional, setIncludeOptional] = useState(false);
  const [pruneTransitive, setPruneTransitive] = useState(true);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [query, setQuery] = useState('');
  const [cam, setCam] = useState<PackTreeCamera>({ x: 0, y: 0, k: 1 });
  const [viewSize, setViewSize] = useState({ width: 0, height: 0 });
  const [dockOpen, setDockOpen] = useState(true);
  const [dockTab, setDockTab] = useState<DockTab>('libraries');
  const fittedOnce = useRef(false);

  const graph = useMemo(() => buildPackGraph(factsMods), [factsMods]);
  const vis = useMemo(() => visibleGraph(graph, { hideLoader: true, includeOptional }), [graph, includeOptional]);
  const required = useMemo(() => visibleGraph(graph, { hideLoader: true, includeOptional: false }), [graph]);
  const classification = useMemo(() => classifyPack(required), [required]);
  const layout = useMemo(() => layoutPackMap(classification), [classification]);

  const nodeById = useMemo(() => new Map(vis.nodes.map((n) => [n.id, n])), [vis.nodes]);
  const tileById = useMemo(() => new Map(layout.tiles.map((t) => [t.id, t])), [layout.tiles]);
  const homeById = useMemo(
    () => new Map<string, Point>(layout.tiles.map((t) => [t.id, { x: t.x, y: t.y }])),
    [layout.tiles],
  );
  const allIds = useMemo(() => new Set(vis.nodes.map((n) => n.id)), [vis.nodes]);
  const marked = useMemo(() => markTransitiveShortcuts(vis.edges, allIds), [vis.edges, allIds]);
  const neighbors = useMemo(() => (selectedId ? neighborIds(vis, selectedId) : null), [vis, selectedId]);
  const selectedIsLibrary = selectedId != null && classification.roleById.get(selectedId) === 'library';

  const pulled = useMemo(
    () =>
      selectedId && neighbors
        ? pullInPositions({
            homeById,
            groupIdById: classification.groupIdById,
            selectedId,
            neighborIds: neighbors.nodes,
            selectedIsLibrary,
            baseRadius: PULL_BASE_RADIUS,
            ringGap: PULL_RING_GAP,
          })
        : new Map<string, Point>(),
    [selectedId, neighbors, homeById, classification.groupIdById, selectedIsLibrary],
  );
  const positionOf = useCallback((id: string) => pulled.get(id) ?? homeById.get(id) ?? null, [pulled, homeById]);

  const addonCountByHead = useMemo(
    () =>
      new Map(
        classification.groups.flatMap((g) => (g.headId ? [[g.headId, g.memberIds.length - 1] as const] : [])),
      ),
    [classification.groups],
  );
  const librariesFor = useCallback(
    (id: string) =>
      (classification.librariesUsedById.get(id) ?? [])
        .map((l) => nodeById.get(l))
        .filter((n): n is PackGraphNode => Boolean(n)),
    [classification.librariesUsedById, nodeById],
  );

  const drawEdges = useMemo(() => {
    const out: DrawEdge[] = [];
    for (const e of marked) {
      if (!tileById.has(e.from) || !tileById.has(e.to)) continue;
      const key = `${e.from}\0${e.to}\0${e.mandatory}`;
      if (selectedId && (e.from === selectedId || e.to === selectedId)) {
        out.push({ key, from: e.from, to: e.to, mandatory: e.mandatory, tone: e.from === selectedId ? 'needs' : 'neededBy' });
        continue;
      }
      if (classification.groupIdById.get(e.from) !== classification.groupIdById.get(e.to)) continue;
      if (pruneTransitive && e.transitiveShortcut) continue;
      out.push({ key, from: e.from, to: e.to, mandatory: e.mandatory, tone: selectedId ? 'dim' : 'idle' });
    }
    return out;
  }, [marked, tileById, selectedId, classification.groupIdById, pruneTransitive]);

  const libraryNodes = useMemo(
    () => classification.libraryIds.map((id) => nodeById.get(id)).filter((n): n is PackGraphNode => Boolean(n)),
    [classification.libraryIds, nodeById],
  );
  const sections = useMemo(
    () => standaloneSections(classification.standaloneIds, nodeById),
    [classification.standaloneIds, nodeById],
  );
  const scanHint = useMemo(() => !vis.nodes.some((n) => n.modrinth_categories?.length), [vis.nodes]);
  const tier = zoomTier(cam.k);

  useEffect(() => {
    if (selectedId && !nodeById.has(selectedId)) setSelectedId(null);
  }, [selectedId, nodeById]);

  const lastFitSel = useRef<string | null>(null);
  useEffect(() => {
    if (viewSize.width <= 0 || viewSize.height <= 0) return;
    if (!selectedId || !neighbors) {
      lastFitSel.current = null;
      return;
    }
    if (lastFitSel.current === selectedId) return;
    lastFitSel.current = selectedId;
    const pts = [...neighbors.nodes].map(positionOf).filter((p): p is Point => Boolean(p));
    if (!pts.length) return;
    const b = boundsForPoints(pts, TILE.w / 2 + 24);
    const fit = fitBounds(b, viewSize, 120);
    setCam(
      fit.k <= FOCUS_ZOOM_MAX
        ? fit
        : centerOnPoint({ x: 0, y: 0, k: FOCUS_ZOOM_MAX }, { x: b.x + b.width / 2, y: b.y + b.height / 2 }, viewSize),
    );
  }, [selectedId, neighbors, positionOf, viewSize]);

  useEffect(() => {
    if (viewSize.width <= 0 || viewSize.height <= 0) return;
    if (layout.width <= 0 || layout.height <= 0) return;
    if (fittedOnce.current) return;
    fittedOnce.current = true;
    setCam(fitCamera(layout, viewSize, 72));
  }, [layout, viewSize]);

  useEffect(() => {
    fittedOnce.current = false;
  }, [vis.nodes.length]);

  useEffect(() => {
    function onKey(e: KeyboardEvent) {
      if (e.key === 'Escape' && selectedId) setSelectedId(null);
    }
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [selectedId]);

  const focusNode = useCallback(
    (id: string | null) => {
      setSelectedId(id);
      if (!id) return;
      const role = classification.roleById.get(id);
      if (role === 'library' || role === 'standalone') {
        setDockTab(role === 'library' ? 'libraries' : 'standalone');
        setDockOpen(true);
      }
    },
    [classification.roleById],
  );

  const searchHits = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return [];
    return vis.nodes
      .filter((n) => n.display_name.toLowerCase().includes(q) || n.id.toLowerCase().includes(q))
      .slice(0, 12);
  }, [query, vis.nodes]);

  if (factsMods.length === 0) {
    return (
      <div className="flex h-full min-h-0 flex-1 items-center justify-center bg-[color:var(--wt-bg0)] p-6">
        <Plate className="max-w-md p-4">
          <p className="m-0 font-mono text-xs text-[color:var(--wt-text-low)]">
            The pack map appears after Scanning builds the mod list.
          </p>
        </Plate>
      </div>
    );
  }

  const selectedNode = selectedId ? (nodeById.get(selectedId) ?? null) : null;
  const needsEdges = selectedId
    ? vis.edges.filter((e) => e.from === selectedId).sort((a, b) => Number(b.mandatory) - Number(a.mandatory))
    : [];
  const neededByEdges = selectedId ? vis.edges.filter((e) => e.to === selectedId) : [];

  return (
    <div className="relative h-full min-h-0 w-full flex-1 overflow-hidden bg-[color:var(--wt-bg0)]">
      <div className="absolute inset-0">
        <ParentSize className="h-full w-full">
          {(dims) => (
            <PackMapCanvas
              dims={dims}
              onViewSize={setViewSize}
              cam={cam}
              onCamChange={setCam}
              layout={layout}
              tileById={tileById}
              nodeById={nodeById}
              positionOf={positionOf}
              tier={tier}
              selectedId={selectedId}
              activeIds={neighbors?.nodes ?? null}
              edges={drawEdges}
              addonCountByHead={addonCountByHead}
              librariesFor={librariesFor}
              onSelectNode={focusNode}
            />
          )}
        </ParentSize>
      </div>

      <div className="pointer-events-none absolute inset-0 z-20">
        <div className="pointer-events-auto absolute left-3 right-3 top-3 md:right-auto md:w-[min(42rem,calc(100%-1.5rem))]">
          <div className="flex flex-wrap items-center gap-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]/95 p-2 shadow-sm backdrop-blur-sm">
            <div className="relative min-w-[10rem] flex-1">
              <Search
                size={13}
                className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground"
              />
              <Label className="sr-only" htmlFor="mods-tree-search">
                Search mods
              </Label>
              <Input
                id="mods-tree-search"
                type="search"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Search mods…"
                className="h-8 rounded-none border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] pl-8.5 font-mono text-xs"
                autoComplete="off"
              />
              {searchHits.length > 0 ? (
                <div
                  className="absolute z-30 mt-1 max-h-48 w-full overflow-y-auto border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] shadow-sm"
                  onPointerDown={(e) => e.stopPropagation()}
                >
                  {searchHits.map((n) => (
                    <button
                      key={n.id}
                      type="button"
                      className="flex w-full flex-col items-start gap-0.5 px-3 py-2 text-left font-mono text-xs hover:bg-[color:var(--wt-bg0)]"
                      onMouseDown={(e) => e.preventDefault()}
                      onClick={() => {
                        focusNode(n.id);
                        setQuery('');
                      }}
                    >
                      <span className="font-bold text-foreground">{n.display_name}</span>
                      <span className="text-[color:var(--wt-text-low)]">{n.id}</span>
                    </button>
                  ))}
                </div>
              ) : null}
            </div>

            <MetaButton
              type="button"
              className="px-3 py-1 text-xs font-bold"
              onClick={() => {
                if (viewSize.width > 0) setCam(fitCamera(layout, viewSize, 72));
              }}
            >
              Fit
            </MetaButton>
            <MetaButton
              type="button"
              className="px-3 py-1 text-xs font-bold"
              aria-label="Zoom out"
              onClick={() => setCam((c) => ({ ...c, k: clampZoom(c.k / 1.2) }))}
            >
              −
            </MetaButton>
            <MetaButton
              type="button"
              className="px-3 py-1 text-xs font-bold"
              aria-label="Zoom in"
              onClick={() => setCam((c) => ({ ...c, k: clampZoom(c.k * 1.2) }))}
            >
              +
            </MetaButton>

            <div className="flex items-center gap-2 font-mono text-xs text-[color:var(--wt-text-low)]">
              <Switch id="mods-tree-optional-deps" size="sm" checked={includeOptional} onCheckedChange={setIncludeOptional} />
              <Label htmlFor="mods-tree-optional-deps" className="cursor-pointer">
                Optional
              </Label>
            </div>
            <div className="flex items-center gap-2 font-mono text-xs text-[color:var(--wt-text-low)]">
              <Switch id="mods-tree-prune" size="sm" checked={pruneTransitive} onCheckedChange={setPruneTransitive} />
              <Label htmlFor="mods-tree-prune" className="cursor-pointer">
                Prune
              </Label>
            </div>
          </div>
        </div>

        <div
          className={cn(
            'pointer-events-auto absolute bottom-3 right-3 max-h-[min(70vh,36rem)] w-[min(20rem,calc(100%-1.5rem))] overflow-y-auto border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]/95 p-4 shadow-sm backdrop-blur-sm md:top-16 md:max-h-none',
            selectedNode ? 'block' : 'hidden md:block',
          )}
        >
          <PackInspector
            node={selectedNode}
            roleLine={selectedId ? roleLine(selectedId, classification, nodeById) : ''}
            bannerUrl={selectedNode ? modBannerUrl(selectedNode) : undefined}
            needs={needsEdges}
            neededBy={neededByEdges}
            nodeById={nodeById}
            onPick={focusNode}
            onOpenProject={onOpenProject}
          />
        </div>

        <div className={cn('absolute bottom-3 left-3 right-3 md:right-[21.5rem]', selectedNode ? 'hidden md:block' : 'block')}>
          <PackDock
            open={dockOpen}
            onOpenChange={setDockOpen}
            tab={dockTab}
            onTabChange={setDockTab}
            libraries={libraryNodes}
            usedByCount={classification.usedByCount}
            sections={sections}
            nodeById={nodeById}
            selectedId={selectedId}
            highlightIds={neighbors?.nodes ?? null}
            scanHint={scanHint}
            onPick={focusNode}
          />
        </div>
      </div>
    </div>
  );
}
