import { DeskModIcon } from '@/components/mods/DeskModIcon';
import { Badge } from '@/components/ui/badge';
import { MetaButton } from '@/components/ui/desk';
import type { PackGraphEdge, PackGraphNode } from '@/features/mods/pack-tree/types';
import { bucketLabel, BUCKET_TONE } from '@/features/mods/side';
import { wtSeverityBadge } from '@/lib/desk-chrome';
import { cn } from '@/lib/utils';

function showWorldRiskBadge(wr?: Record<string, unknown>): boolean {
  if (!wr || Object.keys(wr).length === 0) return false;
  return wr.level != null || wr.high != null;
}

function DepButton({
  edge,
  node,
  label,
  onPick,
}: {
  edge: PackGraphEdge;
  node: PackGraphNode | undefined;
  label: string;
  onPick: () => void;
}) {
  return (
    <MetaButton type="button" className="gap-1.5 px-2 py-1 text-[0.68rem] font-bold" onClick={onPick}>
      <DeskModIcon mod={node ?? null} name={label} size={14} className="text-[0.5rem]" />
      {label}
      {!edge.mandatory ? <span className="ml-1 text-[color:var(--wt-text-low)]">(opt)</span> : null}
    </MetaButton>
  );
}

export function PackInspector({
  node,
  roleLine,
  bannerUrl,
  needs,
  neededBy,
  nodeById,
  onPick,
  onOpenProject,
}: {
  node: PackGraphNode | null;
  roleLine: string;
  bannerUrl?: string;
  needs: PackGraphEdge[];
  neededBy: PackGraphEdge[];
  nodeById: Map<string, PackGraphNode>;
  onPick: (id: string) => void;
  onOpenProject: (id: string) => void;
}) {
  if (!node) {
    return (
      <div className="space-y-2 font-mono text-xs text-[color:var(--wt-text-low)]">
        <p className="m-0">Each circle is a family: a main mod in the middle, the addons built on it around it.</p>
        <p className="m-0">Click a tile to see what it needs (green) and what needs it (red).</p>
        <p className="m-0">Shared libraries and standalone mods are in the dock at the bottom.</p>
      </div>
    );
  }
  const label = (id: string) => nodeById.get(id)?.display_name ?? id;

  return (
    <div className="space-y-4">
      <div className="flex items-start gap-3">
        <DeskModIcon mod={node} name={node.display_name} size={40} className="text-base" />
        <div className="min-w-0 space-y-1">
          <h3 className="m-0 font-mono text-sm font-bold text-foreground">{node.display_name}</h3>
          <p className="m-0 font-mono text-xs text-[color:var(--wt-accent)]">{roleLine}</p>
          <p className="m-0 font-mono text-xs text-[color:var(--wt-text-low)]">
            {node.id}
            {node.version ? ` · ${node.version}` : ''}
          </p>
        </div>
      </div>

      {bannerUrl ? (
        <img
          src={bannerUrl}
          alt=""
          className="block max-h-20 w-full border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] object-contain"
          loading="lazy"
          onError={(e) => {
            e.currentTarget.style.display = 'none';
          }}
        />
      ) : null}

      {node.side_score ? (
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">Side</span>
          <Badge
            variant="outline"
            className={cn(
              'rounded-none text-[0.58rem] font-bold uppercase',
              wtSeverityBadge(
                (BUCKET_TONE[node.side_score] ?? 'neutral') as 'ok' | 'warn' | 'info' | 'danger' | 'neutral',
              ),
            )}
          >
            {bucketLabel(node.side_score)}
          </Badge>
        </div>
      ) : null}

      {node.ghost ? (
        <p className="m-0 font-mono text-xs text-[color:var(--wt-warn)]">
          At least one installed mod requires this, but it is not in mods/.
        </p>
      ) : null}

      {node.disabled ? (
        <Badge variant="outline" className="rounded-none text-[0.58rem] font-bold uppercase">
          Disabled
        </Badge>
      ) : null}

      {showWorldRiskBadge(node.world_risk) ? (
        <Badge variant="outline" className={cn('rounded-none text-[0.58rem] font-bold uppercase', wtSeverityBadge('warn'))}>
          World risk
        </Badge>
      ) : null}

      <div className="space-y-2">
        <p className="m-0 font-mono text-[0.62rem] font-bold uppercase text-[color:var(--wt-ok)]">Needs</p>
        {needs.length === 0 ? (
          <p className="m-0 font-mono text-xs text-muted-foreground">No other mods.</p>
        ) : (
          <div className="flex flex-wrap gap-1.5">
            {needs.map((e) => (
              <DepButton
                key={`${e.to}\0${e.mandatory}`}
                edge={e}
                node={nodeById.get(e.to)}
                label={label(e.to)}
                onPick={() => onPick(e.to)}
              />
            ))}
          </div>
        )}
      </div>

      <div className="space-y-2">
        <p className="m-0 font-mono text-[0.62rem] font-bold uppercase text-[color:var(--wt-danger)]">Needed by</p>
        {neededBy.length === 0 ? (
          <p className="m-0 font-mono text-xs text-muted-foreground">No mods depend on this one.</p>
        ) : (
          <div className="flex max-h-[40vh] flex-wrap gap-1.5 overflow-y-auto">
            {neededBy.map((e) => (
              <DepButton
                key={`${e.from}\0${e.mandatory}`}
                edge={e}
                node={nodeById.get(e.from)}
                label={label(e.from)}
                onPick={() => onPick(e.from)}
              />
            ))}
          </div>
        )}
      </div>

      {!node.ghost ? (
        <MetaButton type="button" className="w-full px-3 py-1.5 text-xs font-bold" onClick={() => onOpenProject(node.id)}>
          Open project
        </MetaButton>
      ) : null}
    </div>
  );
}
