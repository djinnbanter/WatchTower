import { useEffect, useState } from 'react';
import { modIconSources, modLetter } from '@/features/mods/mod-icon';
import type { MapTile } from '@/features/mods/pack-tree/neighbourhood-layout';
import type { PackGraphNode } from '@/features/mods/pack-tree/types';
import { showLibraryBadges, tileLabel, type ZoomTier } from '@/features/mods/pack-tree/zoom-tier';

const PAD = 8;
const BADGE = 14;
const MAX_BADGES = 3;
const MONO = 'var(--font-mono, ui-monospace)';

function TileIcon({ node, x, y, size }: { node: PackGraphNode; x: number; y: number; size: number }) {
  const sources = modIconSources(node);
  const sourceKey = sources.join('|');
  const [failed, setFailed] = useState(0);
  useEffect(() => setFailed(0), [sourceKey]);
  const src = node.ghost ? undefined : sources[failed];
  if (src) {
    return (
      <image
        href={src}
        x={x}
        y={y}
        width={size}
        height={size}
        preserveAspectRatio="xMidYMid meet"
        onError={() => setFailed((n) => n + 1)}
      />
    );
  }
  return (
    <g>
      <rect x={x} y={y} width={size} height={size} fill="var(--wt-bg0)" stroke="var(--wt-line)" vectorEffect="non-scaling-stroke" />
      <text
        x={x + size / 2}
        y={y + size / 2}
        dominantBaseline="central"
        textAnchor="middle"
        className={node.ghost ? 'fill-[color:var(--wt-warn)]' : 'fill-primary'}
        style={{ fontSize: size * 0.5, fontFamily: MONO, fontWeight: 700 }}
      >
        {node.ghost ? '!' : modLetter(node.display_name)}
      </text>
    </g>
  );
}

export function ModTile({
  tile,
  node,
  x,
  y,
  tier,
  selected,
  active,
  dimmed,
  addonCount,
  libraries,
  onHover,
}: {
  tile: MapTile;
  node: PackGraphNode;
  x: number;
  y: number;
  tier: ZoomTier;
  selected: boolean;
  active: boolean;
  dimmed: boolean;
  addonCount: number;
  libraries: PackGraphNode[];
  onHover: (id: string | null) => void;
}) {
  const icon = tile.head ? 36 : 24;
  const textX = PAD + icon + 8;
  const label = tileLabel(node.display_name, tier, selected || active);
  const showSub = tile.head && tier !== 'far';
  const badges = showLibraryBadges(tier) ? libraries.slice(0, MAX_BADGES) : [];
  const extra = showLibraryBadges(tier) ? libraries.length - badges.length : 0;
  const badgeRight = tile.w - PAD - (extra > 0 ? 18 : 0);

  return (
    <g
      data-mod-id={tile.id}
      className="pointer-events-auto cursor-pointer"
      transform={`translate(${x - tile.w / 2} ${y - tile.h / 2})`}
      opacity={dimmed ? 0.35 : node.disabled ? 0.55 : 1}
      onPointerEnter={() => onHover(tile.id)}
      onPointerLeave={() => onHover(null)}
    >
      <rect
        width={tile.w}
        height={tile.h}
        fill="var(--wt-bg1)"
        stroke={
          selected
            ? 'var(--wt-accent)'
            : active
              ? 'color-mix(in srgb, var(--wt-accent) 50%, var(--wt-line))'
              : 'var(--wt-line)'
        }
        strokeWidth={selected ? 2 : 1}
        strokeDasharray={node.ghost ? '4 3' : undefined}
        vectorEffect="non-scaling-stroke"
      />
      <TileIcon node={node} x={PAD} y={(tile.h - icon) / 2} size={icon} />
      {label ? (
        <text
          x={textX}
          y={showSub ? tile.h / 2 - 7 : tile.h / 2}
          dominantBaseline="central"
          className={selected || active ? 'fill-foreground' : 'fill-[color:var(--wt-text-low)]'}
          style={{ fontSize: tile.head ? 13 : 11, fontFamily: MONO, fontWeight: tile.head || selected ? 700 : 500 }}
        >
          {label}
        </text>
      ) : null}
      {showSub ? (
        <text
          x={textX}
          y={tile.h / 2 + 10}
          dominantBaseline="central"
          className="fill-[color:var(--wt-text-low)]"
          style={{ fontSize: 10, fontFamily: MONO }}
        >
          {addonCount === 1 ? '1 addon' : `${addonCount} addons`}
        </text>
      ) : null}
      {badges.map((lib, i) => (
        <TileIcon key={lib.id} node={lib} x={badgeRight - (badges.length - i) * (BADGE + 2)} y={-BADGE / 2} size={BADGE} />
      ))}
      {extra > 0 ? (
        <text
          x={tile.w - PAD}
          y={0}
          textAnchor="end"
          dominantBaseline="central"
          className="fill-[color:var(--wt-text-low)]"
          style={{ fontSize: 9, fontFamily: MONO }}
        >
          +{extra}
        </text>
      ) : null}
    </g>
  );
}
