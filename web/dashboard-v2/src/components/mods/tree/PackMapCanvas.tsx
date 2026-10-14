import {
  useEffect,
  useRef,
  useState,
  type Dispatch,
  type PointerEvent as ReactPointerEvent,
  type SetStateAction,
} from 'react';
import { ModTile } from '@/components/mods/tree/ModTile';
import { applyWheelZoom, type PackTreeCamera, type Point } from '@/features/mods/pack-tree/camera';
import { edgePath, type MapTile, type PackMapLayout } from '@/features/mods/pack-tree/neighbourhood-layout';
import type { PackGraphNode } from '@/features/mods/pack-tree/types';
import type { ZoomTier } from '@/features/mods/pack-tree/zoom-tier';
import { cn } from '@/lib/utils';

export type DrawEdge = {
  key: string;
  from: string;
  to: string;
  mandatory: boolean;
  tone: 'idle' | 'dim' | 'needs' | 'neededBy';
};

const PAN_THRESHOLD_PX = 5;
const GROUP_LABEL_PX = 15;
const GROUP_LABEL_MAX = 72;
const EDGE_STYLE = {
  idle: { stroke: 'color-mix(in srgb, var(--wt-line) 55%, transparent)', width: 1 },
  dim: { stroke: 'color-mix(in srgb, var(--wt-line) 18%, transparent)', width: 1 },
  needs: { stroke: 'var(--wt-ok, #34d399)', width: 2.2 },
  neededBy: { stroke: 'var(--wt-danger, #f87171)', width: 2.2 },
} as const;

export function PackMapCanvas({
  dims,
  onViewSize,
  cam,
  onCamChange,
  layout,
  tileById,
  nodeById,
  positionOf,
  tier,
  selectedId,
  activeIds,
  edges,
  addonCountByHead,
  librariesFor,
  onSelectNode,
}: {
  dims: { width: number; height: number };
  onViewSize: (dims: { width: number; height: number }) => void;
  cam: PackTreeCamera;
  onCamChange: Dispatch<SetStateAction<PackTreeCamera>>;
  layout: PackMapLayout;
  tileById: Map<string, MapTile>;
  nodeById: Map<string, PackGraphNode>;
  positionOf: (id: string) => Point | null;
  tier: ZoomTier;
  selectedId: string | null;
  activeIds: Set<string> | null;
  edges: DrawEdge[];
  addonCountByHead: Map<string, number>;
  librariesFor: (id: string) => PackGraphNode[];
  onSelectNode: (id: string | null) => void;
}) {
  const stageRef = useRef<HTMLDivElement>(null);
  const [panning, setPanning] = useState(false);
  const [hoveredId, setHoveredId] = useState<string | null>(null);
  const drag = useRef<{
    pointerId: number;
    lastX: number;
    lastY: number;
    startX: number;
    startY: number;
    moved: boolean;
    nodeId: string | null;
  } | null>(null);

  useEffect(() => {
    onViewSize(dims);
  }, [dims, onViewSize]);

  useEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const handler = (e: WheelEvent) => {
      e.preventDefault();
      const rect = el.getBoundingClientRect();
      onCamChange((c) => applyWheelZoom(c, { clientX: e.clientX, clientY: e.clientY, rect, deltaY: e.deltaY }));
    };
    el.addEventListener('wheel', handler, { passive: false });
    return () => el.removeEventListener('wheel', handler);
  }, [onCamChange]);

  useEffect(() => {
    function onMove(e: PointerEvent) {
      const d = drag.current;
      if (!d || e.pointerId !== d.pointerId) return;
      if (!d.moved && Math.hypot(e.clientX - d.startX, e.clientY - d.startY) < PAN_THRESHOLD_PX) return;
      const dx = e.clientX - d.lastX;
      const dy = e.clientY - d.lastY;
      d.lastX = e.clientX;
      d.lastY = e.clientY;
      d.moved = true;
      setPanning(true);
      onCamChange((c) => ({ ...c, x: c.x + dx, y: c.y + dy }));
    }
    function onUp(e: PointerEvent) {
      const d = drag.current;
      if (!d || e.pointerId !== d.pointerId) return;
      drag.current = null;
      setPanning(false);
      const el = stageRef.current;
      if (el?.hasPointerCapture(e.pointerId)) el.releasePointerCapture(e.pointerId);
      if (!d.moved) onSelectNode(d.nodeId);
    }
    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', onUp);
    window.addEventListener('pointercancel', onUp);
    return () => {
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', onUp);
      window.removeEventListener('pointercancel', onUp);
    };
  }, [onCamChange, onSelectNode]);

  function onPointerDown(e: ReactPointerEvent<HTMLDivElement>) {
    if (e.button !== 0) return;
    e.preventDefault();
    const target = e.target instanceof Element ? e.target.closest('[data-mod-id]') : null;
    drag.current = {
      pointerId: e.pointerId,
      lastX: e.clientX,
      lastY: e.clientY,
      startX: e.clientX,
      startY: e.clientY,
      moved: false,
      nodeId: target?.getAttribute('data-mod-id') ?? null,
    };
    e.currentTarget.setPointerCapture(e.pointerId);
  }

  const groupFont = Math.min(GROUP_LABEL_MAX, GROUP_LABEL_PX / cam.k);
  const ordered = activeIds
    ? [...layout.tiles].sort((a, b) => Number(activeIds.has(a.id)) - Number(activeIds.has(b.id)))
    : layout.tiles;

  return (
    <div
      ref={stageRef}
      role="region"
      aria-label="Mod pack map"
      tabIndex={0}
      className={cn('h-full w-full touch-none select-none outline-none', panning ? 'cursor-grabbing' : 'cursor-grab')}
      onPointerDown={onPointerDown}
    >
      <svg width="100%" height="100%" aria-hidden="true" className="pointer-events-none block h-full w-full">
        <rect width="100%" height="100%" fill="var(--wt-bg0)" />
        <g transform={`translate(${cam.x} ${cam.y}) scale(${cam.k})`}>
          {layout.groups.map((g) => (
            <g key={g.id}>
              <circle
                cx={g.cx}
                cy={g.cy}
                r={g.r}
                fill="color-mix(in srgb, var(--wt-bg1) 40%, transparent)"
                stroke="var(--wt-line)"
                strokeDasharray={g.kind === 'family' ? undefined : '6 6'}
                vectorEffect="non-scaling-stroke"
              />
              <text
                x={g.cx}
                y={g.cy - g.r + groupFont * 1.4}
                textAnchor="middle"
                className="fill-foreground"
                style={{ fontSize: groupFont, fontFamily: 'var(--font-mono, ui-monospace)', fontWeight: 700 }}
              >
                {g.label}
                <tspan className="fill-[color:var(--wt-text-low)]" style={{ fontWeight: 500 }}>
                  {` \u00B7 ${g.count}`}
                </tspan>
              </text>
            </g>
          ))}

          {edges.map((e) => {
            const a = tileById.get(e.from);
            const b = tileById.get(e.to);
            const pa = positionOf(e.from);
            const pb = positionOf(e.to);
            if (!a || !b || !pa || !pb) return null;
            const d = edgePath({ ...pa, w: a.w, h: a.h }, { ...pb, w: b.w, h: b.h });
            if (!d) return null;
            const s = EDGE_STYLE[e.tone];
            return (
              <path
                key={e.key}
                d={d}
                fill="none"
                stroke={s.stroke}
                strokeWidth={s.width}
                vectorEffect="non-scaling-stroke"
                strokeDasharray={e.mandatory ? undefined : '4 3'}
              />
            );
          })}

          {ordered.map((t) => {
            const node = nodeById.get(t.id);
            const p = positionOf(t.id);
            if (!node || !p) return null;
            return (
              <ModTile
                key={t.id}
                tile={t}
                node={node}
                x={p.x}
                y={p.y}
                tier={tier}
                selected={selectedId === t.id}
                active={hoveredId === t.id || (activeIds?.has(t.id) ?? false)}
                dimmed={!!activeIds && !activeIds.has(t.id)}
                addonCount={addonCountByHead.get(t.id) ?? 0}
                libraries={librariesFor(t.id)}
                onHover={(id) => setHoveredId((cur) => (id != null ? id : cur === t.id ? null : cur))}
              />
            );
          })}
        </g>
      </svg>
    </div>
  );
}
